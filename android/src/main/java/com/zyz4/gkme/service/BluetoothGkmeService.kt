package com.zyz4.gkme.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.ParcelUuid
import com.zyz4.gkme.log.GkLog
import com.zyz4.gkme.proto.ClientToServer
import com.zyz4.gkme.proto.GamepadInput
import com.zyz4.gkme.proto.ServerToClient
import java.io.InputStream
import java.io.OutputStream
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * 蓝牙 GKME 传输：手机作为 BLE 外设（GATT server），被控端作为 BLE central 连接。
 *
 * - 广播 GKME 服务 UUID（可连接），扫描响应携带手机蓝牙名称，因此无需经典蓝牙
 *   可被发现，也不受 300 秒可被发现窗口限制，更无需预先配对。
 * - 数据链路是 GATT：被控端写 RX 特征下发 ServerToClient，手机通过 TX 特征
 *   Notify 上报 GamepadInput / ClientToServer。
 * - 仍然沿用 [FramedStreamConnection] 的流分帧：`[4 字节大端长度][1 字节类型][protobuf]`，
 *   把 GATT 分包重新组装为字节流，所以上层协议代码无需改动。
 *
 * BLE 吞吐低于经典蓝牙，音频/麦克风和超高频轮询属于尽力而为（受限模式）。
 */
@SuppressLint("MissingPermission")
class BluetoothGkmeService(private val context: Context) {

    companion object {
        const val SERVICE_NAME = "GKME"
        val SERVICE_UUID: UUID = UUID.fromString("7c4f2d6e-9a1b-4e3f-8c5d-2b6a8e0f4c71")
        /** Phone -> controlled device (GATT Notify). */
        val TX_UUID: UUID = UUID.fromString("7c4f2d6e-9a1b-4e3f-8c5d-2b6a8e0f4c72")
        /** Controlled device -> phone (GATT Write / Write Without Response). */
        val RX_UUID: UUID = UUID.fromString("7c4f2d6e-9a1b-4e3f-8c5d-2b6a8e0f4c73")
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val TAG = "GkmeBluetooth"
        private const val MAX_QUEUED_BYTES = 16 * 1024
        /**
         * Microphone frames are best-effort over BLE: once the TX queue already
         * holds this much unsent data, skip new mic windows so gamepad/touch
         * frames are not queued behind a growing audio backlog.
         */
        private const val MIC_BACKLOG_DROP_BYTES = 1024
        /**
         * How long the TX writer waits for more queued bytes before sending a
         * partially filled notification. One notification per gamepad/mic
         * message wastes a whole connection event per tiny frame and builds a
         * multi-second backlog; batching frames into MTU-sized notifications
         * keeps the link drained at the cost of a few milliseconds of latency.
         */
        private const val TX_COALESCE_WINDOW_MS = 15L
        private const val TX_NOTIFY_TIMEOUT_MS = 250L
        /** GATT attribute values are capped at 512 bytes even when ATT MTU is 517. */
        private const val MAX_NOTIFY_PAYLOAD = 512
    }

    private val bluetoothManager: BluetoothManager by lazy {
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    }
    private val bluetoothAdapter: BluetoothAdapter? get() = bluetoothManager.adapter

    private val lock = Any()
    private val txSemaphoreLock = Any()
    private val txSent = Semaphore(0)
    @Volatile private var lastNotifyErrorLogAt = 0L

    @Volatile private var stopped = false
    @Volatile private var txSubscribed = false
    @Volatile private var chunkSize = 20

    private var gattServer: BluetoothGattServer? = null
    private var txCharacteristic: BluetoothGattCharacteristic? = null
    private var rxCharacteristic: BluetoothGattCharacteristic? = null
    private var activeDevice: BluetoothDevice? = null
    private var gattInput: GattInputStream? = null
    @Volatile private var gattOutput: GattOutputStream? = null

    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertiseCallback: AdvertiseCallback? = null

    private var onMessage: ((ServerToClient) -> Unit)? = null
    private var onPeerClosed: (() -> Unit)? = null
    private var onPeerOpened: (() -> Unit)? = null
    private var onError: ((String) -> Unit)? = null

    private val framed = FramedStreamConnection(
        tag = TAG,
        onMessage = { msg -> onMessage?.invoke(msg) },
        onPeerClosed = { handleFramedPeerClosed() },
    )

    val lastReceiveTime: Long get() = framed.lastReceiveTime
    val peerConnected: Boolean get() = framed.peerConnected

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                GkLog.w(TAG, "BLE GATT service add failed: status=$status")
            } else {
                GkLog.i(TAG, "BLE GATT service registered: $SERVICE_UUID")
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothGatt.STATE_CONNECTED) {
                handleGattConnected(device)
            } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                handleGattDisconnected(device)
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            val payload = (mtu - 3).coerceAtLeast(20)
            synchronized(lock) {
                if (activeDevice == device) chunkSize = payload
            }
            GkLog.i(TAG, "BLE MTU=$mtu (notify payload chunk=$payload)")
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            sendGattResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, ByteArray(0))
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            if (characteristic.uuid != RX_UUID) {
                if (responseNeeded) {
                    sendGattResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, ByteArray(0))
                }
                return
            }
            if (preparedWrite) {
                if (responseNeeded) {
                    sendGattResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, ByteArray(0))
                }
                return
            }
            val data = value?.copyOf() ?: ByteArray(0)
            if (responseNeeded) {
                sendGattResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, ByteArray(0))
            }
            synchronized(lock) {
                if (activeDevice == device) gattInput?.offer(data)
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor,
        ) {
            if (descriptor.uuid == CCCD_UUID) {
                val enabled = txSubscribed
                val value = byteArrayOf(if (enabled) 0x01 else 0x00, 0x00)
                sendGattResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            } else {
                sendGattResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, ByteArray(0))
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            if (descriptor.uuid == CCCD_UUID) {
                val enabled = value != null && value.isNotEmpty() && (value[0].toInt() and 0x01) != 0
                synchronized(lock) {
                    if (activeDevice == device) txSubscribed = enabled
                }
                GkLog.i(TAG, "BLE TX notify subscription=$enabled")
                if (responseNeeded) {
                    sendGattResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, ByteArray(0))
                }
            } else if (responseNeeded) {
                sendGattResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, ByteArray(0))
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                GkLog.w(TAG, "BLE notify completed with status=$status")
            }
            txSent.release()
        }
    }

    /**
     * 打开 BLE GATT server、注册服务并开始可连接广播。返回 false 表示蓝牙或
     * BLE GATT/广播不可用，具体原因通过 [onError] 回调。
     */
    fun start(
        onMessage: (ServerToClient) -> Unit,
        onPeerClosed: () -> Unit,
        onPeerOpened: () -> Unit = {},
        onError: (String) -> Unit = {},
    ): Boolean {
        stop()
        stopped = false
        this.onMessage = onMessage
        this.onPeerClosed = onPeerClosed
        this.onPeerOpened = onPeerOpened
        this.onError = onError

        val adapter = bluetoothAdapter
        if (adapter == null) {
            onError("Bluetooth is not supported on this device")
            return false
        }
        if (!adapter.isEnabled) {
            onError("Bluetooth is turned off")
            return false
        }
        if (adapter.bluetoothLeAdvertiser == null) {
            onError("BLE advertising is not supported on this device")
            return false
        }
        try { adapter.cancelDiscovery() } catch (_: Exception) {}

        val server = try {
            bluetoothManager.openGattServer(context, gattCallback)
        } catch (e: Exception) {
            GkLog.e(TAG, "openGattServer failed", e)
            null
        }
        if (server == null) {
            onError("BLE GATT server is not available")
            return false
        }

        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val tx = BluetoothGattCharacteristic(
            TX_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        tx.addDescriptor(
            BluetoothGattDescriptor(
                CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            )
        )
        val rx = BluetoothGattCharacteristic(
            RX_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        service.addCharacteristic(tx)
        service.addCharacteristic(rx)

        val added = try {
            server.addService(service)
        } catch (e: Exception) {
            GkLog.e(TAG, "addService failed", e)
            false
        }
        if (!added) {
            try { server.close() } catch (_: Exception) {}
            onError("Failed to register BLE GATT service")
            return false
        }

        synchronized(lock) {
            gattServer = server
            txCharacteristic = tx
            rxCharacteristic = rx
            activeDevice = null
            txSubscribed = false
            chunkSize = 20
        }
        startAdvertising(adapter)
        return true
    }

    fun stop() {
        stopped = true
        stopAdvertising()

        val server: BluetoothGattServer?
        val device: BluetoothDevice?
        val input: GattInputStream?
        val output: GattOutputStream?
        synchronized(lock) {
            server = gattServer
            gattServer = null
            txCharacteristic = null
            rxCharacteristic = null
            device = activeDevice
            activeDevice = null
            txSubscribed = false
            input = gattInput
            gattInput = null
            output = gattOutput
            gattOutput = null
        }
        try { input?.close() } catch (_: Exception) {}
        try { output?.close() } catch (_: Exception) {}
        if (server != null) {
            if (device != null) {
                try { server.cancelConnection(device) } catch (_: Exception) {}
            }
            try { server.clearServices() } catch (_: Exception) {}
            try { server.close() } catch (_: Exception) {}
        }
        framed.detach()
        onMessage = null
        onPeerClosed = null
        onPeerOpened = null
        onError = null
    }

    private fun handleGattConnected(device: BluetoothDevice) {
        var attached = false
        var oldInput: GattInputStream? = null
        var oldOutput: GattOutputStream? = null
        var oldDevice: BluetoothDevice? = null
        synchronized(lock) {
            if (!stopped) {
                oldInput = gattInput
                oldOutput = gattOutput
                oldDevice = activeDevice?.takeIf { it != device }
                val input = GattInputStream()
                val output = GattOutputStream(device)
                gattInput = input
                gattOutput = output
                activeDevice = device
                txSubscribed = false
                chunkSize = 20
                framed.attach(input, output)
                attached = true
            }
        }
        if (!attached) {
            try { gattServer?.cancelConnection(device) } catch (_: Exception) {}
            return
        }
        try { oldInput?.close() } catch (_: Exception) {}
        try { oldOutput?.close() } catch (_: Exception) {}
        if (oldDevice != null) {
            try { gattServer?.cancelConnection(oldDevice!!) } catch (_: Exception) {}
        }
        stopAdvertising()
        val adapter = bluetoothAdapter
        try {
            if (adapter?.isLe2MPhySupported == true) {
                gattServer?.setPreferredPhy(
                    device,
                    BluetoothDevice.PHY_LE_2M_MASK,
                    BluetoothDevice.PHY_LE_2M_MASK,
                    BluetoothDevice.PHY_OPTION_NO_PREFERRED,
                )
            }
        } catch (_: Exception) {}
        GkLog.i(TAG, "BLE central connected: ${device.address}")
        try { onPeerOpened?.invoke() } catch (_: Exception) {}
    }

    private fun handleGattDisconnected(device: BluetoothDevice) {
        var wasActive = false
        var input: GattInputStream? = null
        var output: GattOutputStream? = null
        synchronized(lock) {
            if (activeDevice == device) {
                wasActive = true
                activeDevice = null
                txSubscribed = false
                input = gattInput
                output = gattOutput
                gattInput = null
                gattOutput = null
            }
        }
        try { input?.close() } catch (_: Exception) {}
        try { output?.close() } catch (_: Exception) {}
        if (wasActive) GkLog.i(TAG, "BLE central disconnected")
        if (!stopped) {
            bluetoothAdapter?.let { startAdvertising(it) }
        }
    }

    /** Called by FramedStreamConnection when the BLE byte stream reaches EOF. */
    private fun handleFramedPeerClosed() {
        val server = gattServer
        val device: BluetoothDevice?
        var input: GattInputStream? = null
        var output: GattOutputStream? = null
        synchronized(lock) {
            device = activeDevice
            activeDevice = null
            txSubscribed = false
            input = gattInput
            output = gattOutput
            gattInput = null
            gattOutput = null
        }
        try { input?.close() } catch (_: Exception) {}
        try { output?.close() } catch (_: Exception) {}
        if (device != null) {
            try { server?.cancelConnection(device) } catch (_: Exception) {}
        }
        // Advertising is restarted by handleGattDisconnected once the GATT
        // link has fully dropped (cancelling above triggers that callback).
        try { onPeerClosed?.invoke() } catch (_: Exception) {}
    }

    private fun startAdvertising(adapter: BluetoothAdapter) {
        try {
            if (stopped) return
            synchronized(lock) {
                // Only advertise while no central is connected.
                if (activeDevice != null) return
            }
            val adv = adapter.bluetoothLeAdvertiser
            if (adv == null) {
                GkLog.w(TAG, "BLE advertising is not supported")
                return
            }
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .setConnectable(true)
                .setTimeout(0)
                .build()
            // Legacy advertising: flags(3) + 128-bit UUID(18) = 21 bytes.
            val data = AdvertiseData.Builder()
                .addServiceUuid(ParcelUuid(SERVICE_UUID))
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .build()
            // Scan response carries the phone's Bluetooth name so the controlled
            // device can show a friendly card and match it to the BLE address.
            val scanResponse = AdvertiseData.Builder()
                .setIncludeDeviceName(true)
                .build()
            val callback = object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                    GkLog.i(TAG, "BLE connectable advertising started for $SERVICE_UUID")
                }

                override fun onStartFailure(errorCode: Int) {
                    GkLog.w(TAG, "BLE advertising failed: $errorCode")
                }
            }
            val oldAdv: BluetoothLeAdvertiser?
            val oldCallback: AdvertiseCallback?
            synchronized(lock) {
                oldAdv = advertiser
                oldCallback = advertiseCallback
                advertiser = adv
                advertiseCallback = callback
            }
            if (oldAdv != null && oldCallback != null && oldCallback !== callback) {
                try { oldAdv.stopAdvertising(oldCallback) } catch (_: Exception) {}
            }
            adv.startAdvertising(settings, data, scanResponse, callback)
        } catch (e: Exception) {
            GkLog.w(TAG, "BLE advertising unavailable", e)
        }
    }

    private fun stopAdvertising() {
        val adv: BluetoothLeAdvertiser?
        val callback: AdvertiseCallback?
        synchronized(lock) {
            adv = advertiser
            callback = advertiseCallback
            advertiser = null
            advertiseCallback = null
        }
        try {
            if (adv != null && callback != null) adv.stopAdvertising(callback)
        } catch (_: Exception) {}
    }

    private fun sendGattResponse(
        device: BluetoothDevice,
        requestId: Int,
        status: Int,
        offset: Int,
        value: ByteArray,
    ) {
        try {
            gattServer?.sendResponse(device, requestId, status, offset, value)
        } catch (_: Exception) {}
    }

    private fun notifyTxBlocking(device: BluetoothDevice, chunk: ByteArray): Boolean {
        synchronized(txSemaphoreLock) {
            while (txSent.tryAcquire()) {}
            val server = gattServer
            val characteristic = txCharacteristic
            if (server == null || characteristic == null || !txSubscribed || stopped) return false
            val now = android.os.SystemClock.uptimeMillis()
            @Suppress("DEPRECATION")
            val queued = try {
                characteristic.value = chunk
                server.notifyCharacteristicChanged(device, characteristic, false)
            } catch (e: Exception) {
                if (now - lastNotifyErrorLogAt > 2000) {
                    lastNotifyErrorLogAt = now
                    GkLog.w(TAG, "BLE notify failed: ${e.message}")
                }
                false
            }
            if (!queued) return false
            try {
                txSent.tryAcquire(TX_NOTIFY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            return true
        }
    }

    /** Blocking InputStream fed by GATT RX characteristic writes. */
    private class GattInputStream : InputStream() {
        private val lock = Object()
        private val chunks = ArrayDeque<ByteArray>()
        private var current: ByteArray? = null
        private var pos = 0
        private var closed = false

        fun offer(data: ByteArray) {
            if (data.isEmpty()) return
            synchronized(lock) {
                if (closed) return
                chunks.addLast(data)
                lock.notifyAll()
            }
        }

        override fun read(): Int {
            val one = ByteArray(1)
            val n = read(one, 0, 1)
            return if (n <= 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (off < 0 || len < 0 || off + len > b.size) throw IndexOutOfBoundsException()
            if (len == 0) return 0
            synchronized(lock) {
                while (true) {
                    val cur = current
                    if (cur != null && pos < cur.size) {
                        val n = minOf(len, cur.size - pos)
                        System.arraycopy(cur, pos, b, off, n)
                        pos += n
                        if (pos >= cur.size) {
                            current = null
                            pos = 0
                        }
                        return n
                    }
                    if (chunks.isNotEmpty()) {
                        current = chunks.removeFirst()
                        pos = 0
                        continue
                    }
                    if (closed) return -1
                    try {
                        lock.wait()
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return -1
                    }
                }
            }
        }

        override fun close() {
            synchronized(lock) {
                if (closed) return
                closed = true
                chunks.clear()
                current = null
                pos = 0
                lock.notifyAll()
            }
        }
    }

    /** OutputStream that chunks writes into GATT notifications through TX. */
    private inner class GattOutputStream(private val device: BluetoothDevice) : OutputStream() {
        private val qLock = Object()
        private val queue = ArrayDeque<ByteArray>()
        private var queuedBytes = 0
        @Volatile private var closed = false
        private val writer = Thread({ writeLoop() }, "GkmeBleTx").apply {
            isDaemon = true
            start()
        }

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            val copy = b.copyOfRange(off, off + len)
            synchronized(qLock) {
                while (!closed && queuedBytes >= MAX_QUEUED_BYTES) {
                    try {
                        qLock.wait(500)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return
                    }
                }
                if (closed) return
                queue.addLast(copy)
                queuedBytes += copy.size
                qLock.notifyAll()
            }
        }

        fun pendingBytes(): Int = synchronized(qLock) { queuedBytes }

        override fun flush() {}

        override fun close() {
            synchronized(qLock) {
                if (closed) return
                closed = true
                queue.clear()
                queuedBytes = 0
                qLock.notifyAll()
            }
        }

        /** Copies up to [maxBytes] from the queued frames without consuming them. Caller holds [qLock]. */
        private fun assembleChunk(maxBytes: Int): ByteArray {
            val n = minOf(maxBytes, queuedBytes)
            val out = ByteArray(n)
            var copied = 0
            for (part in queue) {
                if (copied >= n) break
                val take = minOf(part.size, n - copied)
                System.arraycopy(part, 0, out, copied, take)
                copied += take
            }
            return out
        }

        /** Removes [count] already-sent bytes from the head of the queue. Caller holds [qLock]. */
        private fun consumeBytes(count: Int) {
            var left = count
            while (left > 0 && queue.isNotEmpty()) {
                val head = queue.first()
                if (head.size <= left) {
                    queue.removeFirst()
                    left -= head.size
                } else {
                    queue.removeFirst()
                    queue.addFirst(head.copyOfRange(left, head.size))
                    left = 0
                }
            }
            queuedBytes = (queuedBytes - count).coerceAtLeast(0)
        }

        private fun writeLoop() {
            while (true) {
                val limit: Int
                val chunk: ByteArray
                synchronized(qLock) {
                    while (true) {
                        if (closed) return
                        if (txSubscribed && queue.isNotEmpty()) break
                        try {
                            qLock.wait(100)
                        } catch (_: InterruptedException) {
                            if (closed) return
                        }
                    }
                    limit = chunkSize.coerceIn(20, MAX_NOTIFY_PAYLOAD)
                    // Wait briefly for more frames so several small messages share
                    // one MTU-sized notification instead of one connection event each.
                    val deadline = android.os.SystemClock.uptimeMillis() + TX_COALESCE_WINDOW_MS
                    while (!closed && txSubscribed && queuedBytes < limit) {
                        val remaining = deadline - android.os.SystemClock.uptimeMillis()
                        if (remaining <= 0) break
                        try {
                            qLock.wait(remaining)
                        } catch (_: InterruptedException) {
                            if (closed) return
                        }
                    }
                    if (closed) return
                    if (!txSubscribed) continue
                    chunk = assembleChunk(limit)
                }
                if (chunk.isEmpty()) continue
                if (notifyTxBlocking(device, chunk)) {
                    synchronized(qLock) {
                        consumeBytes(chunk.size)
                        qLock.notifyAll()
                    }
                } else {
                    // Keep the bytes queued and retry; dropping a notification
                    // would desynchronise the framing byte stream.
                    try {
                        Thread.sleep(5)
                    } catch (_: InterruptedException) {
                        if (closed) return
                    }
                }
            }
        }
    }

    fun sendGamepadInput(input: GamepadInput) {
        framed.send(UsbService.TYPE_GAMEPAD_INPUT, input.toByteArray())
    }

    fun sendClientToServer(msg: ClientToServer) {
        if (msg.payloadCase == ClientToServer.PayloadCase.MICROPHONE_FRAME &&
            (gattOutput?.pendingBytes() ?: 0) > MIC_BACKLOG_DROP_BYTES
        ) {
            return
        }
        framed.send(UsbService.TYPE_CLIENT_TO_SERVER, msg.toByteArray())
    }
}
