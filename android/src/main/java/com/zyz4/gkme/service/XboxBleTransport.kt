// BLE HID service and report map adapted from josiasmartins/zephyr-pad v1.1.0.
// See android/src/main/resources/META-INF/zephyr-pad/LICENSE.txt for the MIT notice.
package com.zyz4.gkme.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import com.zyz4.gkme.R
import com.zyz4.gkme.log.GkLog
import com.zyz4.gkme.model.AppSettings
import com.zyz4.gkme.proto.GamepadInput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/** One Windows host subscribes to report 1 (input) and writes report 3 (rumble). */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
internal class XboxBleTransport(
    private val context: Context,
    private val batteryPercent: StateFlow<Int>,
) : BluetoothHidService {
    override val transportType = BluetoothTransportType.BLE
    override val connectionPhase = MutableStateFlow(ConnectionPhase.IDLE)
    override val lastError = MutableStateFlow<String?>(null)

    private val manager = context.getSystemService(BluetoothManager::class.java)
    @Volatile private var session: Session? = null

    override fun start(settings: AppSettings, onOutputReport: (ByteArray) -> Unit) {
        if (session != null) return
        lastError.value = null
        connectionPhase.value = ConnectionPhase.REGISTERING_PROFILE
        val next = Session(onOutputReport)
        session = next
        try {
            next.open()
        } catch (e: SecurityException) {
            next.fail(e.message.orEmpty())
        }
    }

    override fun stop() {
        session?.close()
        session = null
        connectionPhase.value = ConnectionPhase.IDLE
    }

    override fun restart(settings: AppSettings, onOutputReport: (ByteArray) -> Unit) {
        stop()
        start(settings, onOutputReport)
    }

    override fun sendReport(report: ByteArray) { session?.send(report) }
    override fun sendMouseReport(button: Byte, dx: Short, dy: Short, wheel: Short, hWheel: Short) = Unit
    override fun sendKeyboardReport(modifier: Byte, keys: ByteArray) = Unit

    private inner class Session(val output: (ByteArray) -> Unit) : BluetoothGattServerCallback() {
        private var server: BluetoothGattServer? = null
        private var advertiser: BluetoothLeAdvertiser? = null
        private val services = ArrayDeque<BluetoothGattService>()
        private lateinit var inputChar: BluetoothGattCharacteristic
        private lateinit var outputChar: BluetoothGattCharacteristic
        private var host: BluetoothDevice? = null
        private var inFlight = false
        private var queued: ByteArray? = null
        private var lastReport = GamepadStateMapper.mapXbox(GamepadInput.getDefaultInstance())
        private val handler = Handler(Looper.getMainLooper())
        private val stopRumble = Runnable { output(ByteArray(8)) }

        @Synchronized
        fun fail(reason: String) {
            if (session !== this) return
            GkLog.w("XboxBLE", reason)
            close()
            lastError.value = context.getString(R.string.i18n_xbox_ble_failed)
            connectionPhase.value = ConnectionPhase.ERROR
        }

        @Synchronized
        fun open() {
            advertiser = manager.adapter?.bluetoothLeAdvertiser ?: return fail("No LE advertiser")
            server = manager.openGattServer(context, this) ?: return fail("No GATT server")
            // Device Information: PnP ID = USB-IF source, VID 0x045E, PID 0x0B13 (Xbox Wireless Controller)
            val dis = BluetoothGattService(u(0x180A), BluetoothGattService.SERVICE_TYPE_PRIMARY)
            dis.addCharacteristic(ch(u(0x2A50), BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ, byteArrayOf(0x02, 0x5E, 0x04, 0x13, 0x0B, 0x00, 0x05)))
            dis.addCharacteristic(ch(u(0x2A29), BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ, "GKME".toByteArray()))

            val bat = BluetoothGattService(u(0x180F), BluetoothGattService.SERVICE_TYPE_PRIMARY)
            bat.addCharacteristic(ch(BATTERY_LEVEL, BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ, byteArrayOf(batteryPercent.value.toByte())))

            val hid = BluetoothGattService(u(0x1812), BluetoothGattService.SERVICE_TYPE_PRIMARY)
            hid.addCharacteristic(ch(u(0x2A4A), BluetoothGattCharacteristic.PROPERTY_READ, perms,
                byteArrayOf(0x11, 0x01, 0x00, 0x03))) // HID 1.11, normally connectable + remote wake
            hid.addCharacteristic(ch(u(0x2A4B), BluetoothGattCharacteristic.PROPERTY_READ, perms,
                REPORT_MAP))
            hid.addCharacteristic(ch(u(0x2A4C), BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED, byteArrayOf(0)))
            hid.addCharacteristic(ch(u(0x2A4E),
                BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                permsRw, byteArrayOf(1)))
            val input = ch(u(0x2A4D),
                BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                perms, ByteArray(16))
            input.addDescriptor(BluetoothGattDescriptor(CCC,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED))
            input.addDescriptor(ref(1, 1)) // report id 1, input
            inputChar = input
            hid.addCharacteristic(input)
            val rumble = ch(u(0x2A4D),
                BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE or
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE, permsRw, ByteArray(8))
            rumble.addDescriptor(ref(3, 2)) // report id 3, output (rumble)
            outputChar = rumble
            hid.addCharacteristic(rumble)
            services.addAll(listOf(dis, bat, hid))
            registerNext()
        }

        private fun registerNext() {
            val service = services.removeFirstOrNull() ?: return advertise()
            if (server?.addService(service) != true) fail("Cannot register ${service.uuid}")
        }

        @Synchronized
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (server == null) return
            if (status != BluetoothGatt.GATT_SUCCESS) return fail("Service ${service.uuid}: $status")
            registerNext()
        }

        private val advertising = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                synchronized(this@Session) {
                    if (server != null && host == null) connectionPhase.value = ConnectionPhase.LISTENING
                }
            }

            override fun onStartFailure(errorCode: Int) {
                synchronized(this@Session) {
                    if (server != null) fail("Advertising: $errorCode")
                }
            }
        }

        private fun advertise() {
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true).build()
            val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(u(0x1812))).build()
            val scan = AdvertiseData.Builder().setIncludeDeviceName(true).build()
            advertiser?.startAdvertising(settings, data, scan, advertising)
        }

        @Synchronized
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (server == null) return
            if (newState == BluetoothProfile.STATE_DISCONNECTED && device == host) {
                resetHost()
                connectionPhase.value = ConnectionPhase.DISCONNECTED
                advertise()
            }
        }

        @Synchronized
        override fun onCharacteristicReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic
        ) {
            if (server == null) return
            val value = when {
                characteristic === inputChar -> lastReport
                characteristic.uuid == BATTERY_LEVEL -> byteArrayOf(batteryPercent.value.toByte())
                else -> characteristic.value
            }
            reply(device, requestId, offset, value)
        }

        @Synchronized
        override fun onDescriptorReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor
        ) {
            val value = if (descriptor.uuid == CCC) {
                if (device == host) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            } else descriptor.value
            reply(device, requestId, offset, value)
        }

        private fun reply(device: BluetoothDevice, requestId: Int, offset: Int, value: ByteArray) {
            if (offset > value.size) {
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
            } else {
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value.copyOfRange(offset, value.size))
            }
        }

        @Synchronized
        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray
        ) {
            val gatt = server ?: return
            val enable = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            val status = when {
                preparedWrite || descriptor.uuid != CCC -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                offset != 0 -> BluetoothGatt.GATT_INVALID_OFFSET
                host != null && host != device -> BluetoothGatt.GATT_FAILURE
                !enable && !value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) ->
                    BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                else -> BluetoothGatt.GATT_SUCCESS
            }
            if (responseNeeded) gatt.sendResponse(device, requestId, status, offset, value)
            if (status != BluetoothGatt.GATT_SUCCESS) return
            if (enable && host == null) {
                host = device
                advertiser?.stopAdvertising(advertising)
                connectionPhase.value = ConnectionPhase.CONNECTED
                send(lastReport)
            } else if (!enable && device == host) {
                resetHost()
                connectionPhase.value = ConnectionPhase.LISTENING
                advertise()
            }
        }

        @Synchronized
        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray
        ) {
            val gatt = server ?: return
            val status = when {
                preparedWrite -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                offset != 0 -> BluetoothGatt.GATT_INVALID_OFFSET
                host != null && host != device -> BluetoothGatt.GATT_FAILURE
                else -> BluetoothGatt.GATT_SUCCESS
            }
            if (responseNeeded) gatt.sendResponse(device, requestId, status, offset, value)
            if (status != BluetoothGatt.GATT_SUCCESS || characteristic !== outputChar || device != host) return
            val report = XboxRumble.payload(value) ?: return
            handler.removeCallbacks(stopRumble)
            output(report)
            if ((1..4).any { report[it].toInt() != 0 }) {
                val duration = report[5].toInt() and 0xff
                handler.postDelayed(stopRumble, if (duration == 0) 100L else duration * 10L)
            }
        }

        // Android accepts one notification at a time. Replace stale samples with the latest frame.
        @Synchronized
        fun send(report: ByteArray) {
            val device = host ?: return
            val gatt = server ?: return
            lastReport = report
            if (inFlight) {
                queued = report
                return
            }
            inFlight = if (Build.VERSION.SDK_INT >= 33) {
                gatt.notifyCharacteristicChanged(device, inputChar, false, report) == BluetoothStatusCodes.SUCCESS
            } else {
                inputChar.value = report
                gatt.notifyCharacteristicChanged(device, inputChar, false)
            }
        }

        @Synchronized
        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            if (device != host) return
            inFlight = false
            val next = queued ?: return
            queued = null
            send(next)
        }

        private fun resetHost() {
            host = null
            queued = null
            inFlight = false
            lastReport = GamepadStateMapper.mapXbox(GamepadInput.getDefaultInstance())
            handler.removeCallbacks(stopRumble)
            stopRumble.run()
        }

        @Synchronized
        fun close() {
            val gatt = server
            server = null
            runCatching { advertiser?.stopAdvertising(advertising) }
            host?.let { runCatching { gatt?.cancelConnection(it) } }
            runCatching { gatt?.close() }
            resetHost()
        }
    }

    private companion object {
        fun u(n: Int) = UUID.fromString("0000${n.toString(16)}-0000-1000-8000-00805f9b34fb")
        val CCC = u(0x2902)
        val BATTERY_LEVEL = u(0x2A19)
        const val perms = BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED
        const val permsRw = perms or BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED

        private fun ch(uuid: UUID, props: Int, permissions: Int, value: ByteArray): BluetoothGattCharacteristic {
            val c = BluetoothGattCharacteristic(uuid, props, permissions)
            c.value = value
            return c
        }

        private fun ref(id: Int, type: Int): BluetoothGattDescriptor {
            val d = BluetoothGattDescriptor(u(0x2908), BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED)
            d.value = byteArrayOf(id.toByte(), type.toByte())
            return d
        }

        fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
        val REPORT_MAP = bytes(
            0x05, 0x01, 0x09, 0x05, 0xA1, 0x01, 0x85, 0x01,
            // left stick
            0x09, 0x01, 0xA1, 0x00, 0x09, 0x30, 0x09, 0x31, 0x15, 0x00, 0x27, 0xFF, 0xFF, 0x00, 0x00,
            0x95, 0x02, 0x75, 0x10, 0x81, 0x02, 0xC0,
            // right stick
            0x09, 0x01, 0xA1, 0x00, 0x09, 0x32, 0x09, 0x35, 0x15, 0x00, 0x27, 0xFF, 0xFF, 0x00, 0x00,
            0x95, 0x02, 0x75, 0x10, 0x81, 0x02, 0xC0,
            // left trigger (Brake), 10 bit + 6 padding
            0x05, 0x02, 0x09, 0xC5, 0x15, 0x00, 0x26, 0xFF, 0x03, 0x95, 0x01, 0x75, 0x0A, 0x81, 0x02,
            0x15, 0x00, 0x25, 0x00, 0x75, 0x06, 0x95, 0x01, 0x81, 0x03,
            // right trigger (Accelerator)
            0x05, 0x02, 0x09, 0xC4, 0x15, 0x00, 0x26, 0xFF, 0x03, 0x95, 0x01, 0x75, 0x0A, 0x81, 0x02,
            0x15, 0x00, 0x25, 0x00, 0x75, 0x06, 0x95, 0x01, 0x81, 0x03,
            // hat
            0x05, 0x01, 0x09, 0x39, 0x15, 0x01, 0x25, 0x08, 0x35, 0x00, 0x46, 0x3B, 0x01, 0x66, 0x14, 0x00,
            0x75, 0x04, 0x95, 0x01, 0x81, 0x42,
            0x75, 0x04, 0x95, 0x01, 0x15, 0x00, 0x25, 0x00, 0x35, 0x00, 0x45, 0x00, 0x65, 0x00, 0x81, 0x03,
            // 15 buttons + 1 padding
            0x05, 0x09, 0x19, 0x01, 0x29, 0x0F, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x0F, 0x81, 0x02,
            0x75, 0x01, 0x95, 0x01, 0x15, 0x00, 0x25, 0x00, 0x81, 0x03,
            // Xbox button (consumer AC Back) + 7 padding
            0x05, 0x0C, 0x0A, 0x24, 0x02, 0x15, 0x00, 0x25, 0x01, 0x95, 0x01, 0x75, 0x01, 0x81, 0x02,
            0x15, 0x00, 0x25, 0x00, 0x75, 0x07, 0x95, 0x01, 0x81, 0x03,
            // rumble output report (ID 3)
            0x05, 0x0F, 0x09, 0x21, 0x85, 0x03, 0xA1, 0x02,
            0x09, 0x97, 0x15, 0x00, 0x25, 0x01, 0x75, 0x04, 0x95, 0x01, 0x91, 0x02,
            0x15, 0x00, 0x25, 0x00, 0x75, 0x04, 0x95, 0x01, 0x91, 0x03,
            0x09, 0x70, 0x15, 0x00, 0x25, 0x64, 0x75, 0x08, 0x95, 0x04, 0x91, 0x02,
            0x09, 0x50, 0x66, 0x01, 0x10, 0x55, 0x0E, 0x15, 0x00, 0x26, 0xFF, 0x00, 0x75, 0x08, 0x95, 0x01, 0x91, 0x02,
            0x09, 0xA7, 0x15, 0x00, 0x26, 0xFF, 0x00, 0x75, 0x08, 0x95, 0x01, 0x91, 0x02,
            0x65, 0x00, 0x55, 0x00,
            0x09, 0x7C, 0x15, 0x00, 0x26, 0xFF, 0x00, 0x75, 0x08, 0x95, 0x01, 0x91, 0x02,
            0xC0,
            0xC0,
        )
    }
}
