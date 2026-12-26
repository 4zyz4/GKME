package com.zyz4.gkme.service

import com.zyz4.gkme.log.GkLog

import com.zyz4.gkme.proto.ClientToServer
import com.zyz4.gkme.proto.GamepadInput
import com.zyz4.gkme.proto.Hello
import com.zyz4.gkme.proto.ServerToClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.time.Duration.Companion.milliseconds

class UdpService {

    companion object {
        const val PORT = 37284
        const val TYPE_CLIENT_TO_SERVER: Byte = 0x00
        const val TYPE_SERVER_TO_CLIENT: Byte = 0x01
        const val TYPE_GAMEPAD_INPUT: Byte = 0x02

        // The kernel default is only a few hundred KB. When a USB/audio burst stalls
        // the receive thread even briefly, a small queue overflows and silently drops
        // packets. A larger SO_RCVBUF absorbs those bursts (requested value is capped
        // by the device's net.core.rmem_max).
        private const val UDP_SOCKET_BUFFER_SIZE = 4 * 1024 * 1024
    }

    private var sockets = mutableListOf<DatagramSocket>()
    private var broadcastJobs = mutableListOf<Job>()
    private var receiveJobs = mutableListOf<Job>()
    @Volatile private var generation = 0L
    @Volatile var pcAddress: InetSocketAddress? = null
        private set
    @Volatile var lastReceiveTime: Long = 0
    @Volatile private var connected = false

    private var onMessage: ((ServerToClient) -> Unit)? = null
    private var broadcastName: String? = null
    private var broadcastMac: String? = null

    val isActive: Boolean get() = sockets.isNotEmpty()

    fun setConnected(connected: Boolean) {
        this.connected = connected
        if (connected) {
            stopBroadcast()
        }
    }

    fun resumeBroadcast() {
        val name = broadcastName ?: return
        val mac = broadcastMac ?: return
        if (broadcastJobs.isNotEmpty()) return
        for (socket in sockets) {
            startBroadcastForSocket(socket, name, mac)
        }
    }

    private fun stopBroadcast() {
        broadcastJobs.forEach { it.cancel() }
        broadcastJobs.clear()
    }

    fun start(deviceName: String, macAddress: String, onMessage: (ServerToClient) -> Unit) {
        rebind(deviceName, macAddress, onMessage, keepPcAddress = false)
    }

    /**
     * Rebinds all UDP sockets to the current local IPs without dropping the
     * known PC address. A WiFi drop/reconnect can invalidate sockets that are
     * bound to a stale local IP — auto-reconnect calls this so the handshake
     * keeps flowing even after the phone changed networks/IP.
     */
    fun refresh() {
        rebind(broadcastName, broadcastMac, onMessage, keepPcAddress = true)
    }

    @Volatile var portInUse: Boolean = false

    private fun configureSocket(socket: DatagramSocket) {
        socket.broadcast = true
        try { socket.receiveBufferSize = UDP_SOCKET_BUFFER_SIZE } catch (_: Exception) {}
        try { socket.sendBufferSize = UDP_SOCKET_BUFFER_SIZE } catch (_: Exception) {}
    }

    private fun rebind(
        deviceName: String?,
        macAddress: String?,
        onMessage: ((ServerToClient) -> Unit)?,
        keepPcAddress: Boolean,
    ) {
        val savedPc = pcAddress
        stop()
        portInUse = false
        this.onMessage = onMessage
        this.broadcastName = deviceName
        this.broadcastMac = macAddress
        val allIps = com.zyz4.gkme.service.ConnectionManager.getAllLocalIpAddressesInternal()
        for (localIp in allIps) {
            try {
                val bindAddr = InetAddress.getByName(localIp)
                val socket = DatagramSocket(PORT, bindAddr).also { configureSocket(it) }
                sockets.add(socket)
                if (deviceName != null && macAddress != null) {
                    startBroadcastForSocket(socket, deviceName, macAddress)
                }
                startReceiveLoopForSocket(socket)
            } catch (e: java.net.BindException) {
                portInUse = true
                GkLog.e("UdpService", "Port $PORT is already in use, another instance may be running")
            } catch (_: Exception) {}
        }
        if (sockets.isEmpty()) {
            try {
                val socket = DatagramSocket(PORT).also { configureSocket(it) }
                sockets.add(socket)
                if (deviceName != null && macAddress != null) {
                    startBroadcastForSocket(socket, deviceName, macAddress)
                }
                startReceiveLoopForSocket(socket)
            } catch (e: java.net.BindException) {
                portInUse = true
                GkLog.e("UdpService", "Port $PORT is already in use, another instance may be running")
            } catch (_: Exception) {}
        }
        if (keepPcAddress) pcAddress = savedPc
    }

    fun clearPcAddress() {
        pcAddress = null
    }

    fun stop() {
        generation++
        connected = false
        broadcastJobs.forEach { it.cancel() }
        broadcastJobs.clear()
        receiveJobs.forEach { it.cancel() }
        receiveJobs.clear()
        for (s in sockets) {
            try { s.close() } catch (_: Exception) {}
        }
        sockets.clear()
        pcAddress = null
        lastReceiveTime = 0
    }

    suspend fun sendGamepadInput(input: GamepadInput) {
        val target = pcAddress ?: return
        try {
            val payload = input.toByteArray()
            val data = ByteArray(1 + payload.size).also {
                it[0] = TYPE_GAMEPAD_INPUT
                payload.copyInto(it, 1)
            }
            // 调用方已在 Dispatchers.IO 上发送，这里不再二次切换调度器。
            val dp = DatagramPacket(data, data.size, target)
            for (socket in sockets) {
                try { socket.send(dp) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    suspend fun sendClientToServer(msg: ClientToServer) {
        val target = pcAddress ?: return
        try {
            val payload = msg.toByteArray()
            val data = ByteArray(1 + payload.size).also {
                it[0] = TYPE_CLIENT_TO_SERVER
                payload.copyInto(it, 1)
            }
            val dp = DatagramPacket(data, data.size, target)
            for (socket in sockets) {
                try { socket.send(dp) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    suspend fun sendKeyboardReport(
        modifier: Byte,
        keys: ByteArray,
    ) {
        val target = pcAddress ?: return
        try {
            val builder = GamepadInput.newBuilder()
            var anyPressed = false
            for (i in keys.indices) {
                val code = keys[i].toInt() and 0xFF
                if (code != 0) {
                    anyPressed = true
                    builder.addPressedScanCodes(code)
                }
            }
            if (!anyPressed && modifier.toInt() == 0) return
            builder.setKeyboardModifiers(modifier.toInt() and 0xFF)
            val payload = builder.build().toByteArray()
            val data = ByteArray(1 + payload.size).also {
                it[0] = TYPE_GAMEPAD_INPUT
                payload.copyInto(it, 1)
            }
            val dp = DatagramPacket(data, data.size, target)
            for (socket in sockets) {
                try { socket.send(dp) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    private fun startReceiveLoopForSocket(socket: DatagramSocket) {
        val socketGeneration = generation
        val callback = onMessage
        val job = CoroutineScope(Dispatchers.IO).launch {
            // The receive loop blocks on socket.receive(), so it only consumes CPU when
            // a packet arrives. Running it at audio priority keeps it from being starved
            // by the USB haptics/input threads, which is what caused the OTG packet loss.
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Exception) {}
            val buf = ByteArray(65535)
            while (isActive) {
                try {
                    val dp = DatagramPacket(buf, buf.size)
                    socket.receive(dp)
                    if (socketGeneration != generation) break
                    lastReceiveTime = System.currentTimeMillis()
                    val len = dp.length
                    if (len < 1) continue
                    val type = buf[0]
                    when (type) {
                        TYPE_SERVER_TO_CLIENT -> {
                            pcAddress = InetSocketAddress(dp.address, PORT)
                            // 直接在接收缓冲区上按偏移解析，省掉每包一次 copyOfRange。
                            val msg = ServerToClient.parseFrom(
                                java.nio.ByteBuffer.wrap(buf, 1, len - 1)
                            )
                            callback?.invoke(msg)
                        }
                    }
                } catch (_: Exception) {
                    if (!isActive) break
                }
            }
        }
        receiveJobs.add(job)
    }

    private fun startBroadcastForSocket(socket: DatagramSocket, deviceName: String, macAddress: String) {
        val job = CoroutineScope(Dispatchers.IO).launch {
            try {
                val msg = "GKME|$deviceName|$macAddress".toByteArray()
                val bcAddr = InetAddress.getByName("255.255.255.255")
                while (isActive) {
                    try {
                        val dp = DatagramPacket(msg, msg.size, bcAddr, PORT)
                        socket.send(dp)
                    } catch (_: Exception) {}
                    delay(1000.milliseconds)
                }
            } catch (_: Exception) {}
        }
        broadcastJobs.add(job)
    }
}
