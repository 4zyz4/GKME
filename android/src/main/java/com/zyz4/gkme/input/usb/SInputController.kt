package com.zyz4.gkme.input.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.os.SystemClock
import com.zyz4.gkme.log.GkLog as Log
/**
 * SInput (Hand Held Legend / HOJA) pads over the USB driver.
 *
 * Claiming the HID interface keeps SDL's HIDAPI driver away and lets GKME send the
 * protocol's type 1 haptics frame. The device answers input on report 0x01 and the
 * features query on 0x02; the layouts are SDL's `SDL_hidapi_sinput.c` (zlib).
 */
class SInputController(
    private val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    deviceId: Int,
    listener: UsbDriverListener,
) : AbstractController(deviceId, listener, device.vendorId, device.productId) {

    companion object {
        private const val TAG = "SInputController"
        private const val READ_TIMEOUT_MS = 500
        private const val WRITE_TIMEOUT_MS = 100
        private const val HAPTIC_REFRESH_MS = 50L

        fun canClaimDevice(device: UsbDevice): Boolean =
            SInputProtocol.isSInput(device.vendorId, device.productId) &&
                device.interfaceCount >= 1
    }

    private var inEndpoint: UsbEndpoint? = null
    private var outEndpoint: UsbEndpoint? = null
    private var claimedInterface: UsbInterface? = null
    private var inputThread: Thread? = null
    private val writeLock = Any()

    @Volatile
    private var running = false

    @Volatile
    private var features: SInputProtocol.Features = SInputProtocol.defaultFeatures()

    private var lastHapticAt = 0L
    private var lastHapticSignature = ""

    @Volatile
    private var lastTouch1Down = false

    @Volatile
    private var lastTouch2Down = false

    init {
        type = GkmeBridge.LI_CTYPE_XBOX
        capabilities = (
            GkmeBridge.LI_CCAP_ANALOG_TRIGGERS.toInt() or
                GkmeBridge.LI_CCAP_RUMBLE.toInt() or
                GkmeBridge.LI_CCAP_GYRO.toInt() or
                GkmeBridge.LI_CCAP_ACCEL.toInt() or
                GkmeBridge.LI_CCAP_RGB_LED.toInt() or
                GkmeBridge.LI_CCAP_TOUCHPAD.toInt()
            ).toShort()
        supportedButtonFlags =
            ControllerPacket.A_FLAG or ControllerPacket.B_FLAG or
                ControllerPacket.X_FLAG or ControllerPacket.Y_FLAG or
                ControllerPacket.UP_FLAG or ControllerPacket.DOWN_FLAG or
                ControllerPacket.LEFT_FLAG or ControllerPacket.RIGHT_FLAG or
                ControllerPacket.LB_FLAG or ControllerPacket.RB_FLAG or
                ControllerPacket.LS_CLK_FLAG or ControllerPacket.RS_CLK_FLAG or
                ControllerPacket.BACK_FLAG or ControllerPacket.PLAY_FLAG or
                ControllerPacket.SPECIAL_BUTTON_FLAG or
                ControllerPacket.PADDLE1_FLAG or ControllerPacket.PADDLE2_FLAG or
                ControllerPacket.PADDLE3_FLAG or ControllerPacket.PADDLE4_FLAG
        buttonFlags = supportedButtonFlags
    }

    override fun start(): Boolean {
        if (running) return true
        val intf = findHidInterface()
        val endpoints = intf?.let { findEndpoints(it) }
        if (intf == null || endpoints == null) {
            Log.w(TAG, "no HID IN/OUT endpoint pair")
            return false
        }
        if (!connection.claimInterface(intf, true)) {
            Log.w(TAG, "claim failed for interface ${intf.id}")
            return false
        }
        claimedInterface = intf
        inEndpoint = endpoints.first
        outEndpoint = endpoints.second

        running = true
        inputThread = Thread({ inputLoop() }, "GkmeSInputInput").apply {
            isDaemon = true
            start()
        }
        writeReport(SInputProtocol.buildFeatureRequest())
        return true
    }

    override fun stop() {
        running = false
        inputThread?.let { runCatching { it.join(600) } }
        inputThread = null
        if (lastTouch1Down || lastTouch2Down) {
            runCatching {
                reportTouchpadEvent(GkmeBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0f, 0f, 0f)
            }
        }
        lastTouch1Down = false
        lastTouch2Down = false
        runCatching { writeReport(SInputProtocol.encodeHaptics(0, 0, 0, 0, 0, 0, 0, 0)) }
        runCatching { writeReport(SInputProtocol.encodeRumble(0, 0)) }
        claimedInterface?.let { runCatching { connection.releaseInterface(it) } }
        claimedInterface = null
        runCatching { connection.close() }
        notifyDeviceRemoved()
    }

    override fun hasPaddleSupport(): Boolean = true

    override fun hasHdRumbleSupport(): Boolean = true

    override fun rumble(lowFreqMotor: Short, highFreqMotor: Short) {
        writeReport(
            SInputProtocol.encodeRumble(
                (lowFreqMotor.toInt() and 0xFFFF) / 257,
                (highFreqMotor.toInt() and 0xFFFF) / 257,
            ),
        )
    }

    override fun rumbleTriggers(leftTrigger: Short, rightTrigger: Short) {
        // SInput has no separate trigger actuators; the band frame carries the grips.
    }

    override fun setHdRumble(
        leftHighFreq: Float, leftHighAmp: Float, leftLowFreq: Float, leftLowAmp: Float,
        rightHighFreq: Float, rightHighAmp: Float, rightLowFreq: Float, rightLowAmp: Float,
    ) {
        val left1 = amp16(leftHighAmp)
        val left2 = amp16(leftLowAmp)
        val right1 = amp16(rightHighAmp)
        val right2 = amp16(rightLowAmp)
        val signature = "$left1/$left2/$right1/$right2"
        val now = SystemClock.elapsedRealtime()
        if (signature == lastHapticSignature && now - lastHapticAt < HAPTIC_REFRESH_MS) return
        lastHapticSignature = signature
        lastHapticAt = now
        writeReport(
            SInputProtocol.encodeHaptics(
                freq16(leftHighFreq), left1,
                freq16(leftLowFreq), left2,
                freq16(rightHighFreq), right1,
                freq16(rightLowFreq), right2,
            ),
        )
    }

    override fun setControllerLED(red: Byte, green: Byte, blue: Byte) {
        writeReport(SInputProtocol.encodeRgb(red.toInt(), green.toInt(), blue.toInt()))
    }

    override fun setPlayerIndicator(playerIndicator: Byte) {
        val player = if (playerIndicator.toInt() != 0) {
            (Integer.bitCount(playerIndicator.toInt() and 0xFF) - 1).coerceIn(0, 4) + 1
        } else {
            0
        }
        writeReport(SInputProtocol.encodePlayerLed(player))
    }

    override fun sendCommand(data: ByteArray) {
        writeReport(data)
    }

    private fun inputLoop() {
        val buffer = ByteArray(SInputProtocol.INPUT_REPORT_SIZE)
        while (running) {
            val read = try {
                connection.bulkTransfer(inEndpoint, buffer, buffer.size, READ_TIMEOUT_MS)
            } catch (_: Exception) {
                -1
            }
            if (read <= 0) continue
            when (buffer[0].toInt() and 0xFF) {
                SInputProtocol.REPORT_ID_JOYSTICK_INPUT -> publishInput(buffer)
                SInputProtocol.REPORT_ID_INPUT_CMD -> {
                    SInputProtocol.parseFeatures(buffer)?.let { features = it }
                }
            }
        }
    }

    private fun publishInput(report: ByteArray) {
        val state = SInputProtocol.parseInput(report, features) ?: return
        leftStickX = state.leftX
        leftStickY = state.leftY
        rightStickX = state.rightX
        rightStickY = state.rightY
        leftTrigger = state.leftTrigger
        rightTrigger = state.rightTrigger
        gyroX = state.gyroX
        gyroY = state.gyroY
        gyroZ = state.gyroZ
        accelX = state.accelX
        accelY = state.accelY
        accelZ = state.accelZ

        setButtonFlag(ControllerPacket.A_FLAG, if (state.a) 1 else 0)
        setButtonFlag(ControllerPacket.B_FLAG, if (state.b) 1 else 0)
        setButtonFlag(ControllerPacket.X_FLAG, if (state.x) 1 else 0)
        setButtonFlag(ControllerPacket.Y_FLAG, if (state.y) 1 else 0)
        setButtonFlag(ControllerPacket.BACK_FLAG, if (state.back) 1 else 0)
        setButtonFlag(ControllerPacket.PLAY_FLAG, if (state.start) 1 else 0)
        setButtonFlag(ControllerPacket.LB_FLAG, if (state.leftShoulder) 1 else 0)
        setButtonFlag(ControllerPacket.RB_FLAG, if (state.rightShoulder) 1 else 0)
        setButtonFlag(ControllerPacket.LS_CLK_FLAG, if (state.leftStick) 1 else 0)
        setButtonFlag(ControllerPacket.RS_CLK_FLAG, if (state.rightStick) 1 else 0)
        setButtonFlag(ControllerPacket.SPECIAL_BUTTON_FLAG, if (state.guide) 1 else 0)
        setButtonFlag(ControllerPacket.MISC_FLAG, if (state.capture) 1 else 0)

        setButtonFlag(ControllerPacket.UP_FLAG, if (state.dpad and 0x01 != 0) 1 else 0)
        setButtonFlag(ControllerPacket.RIGHT_FLAG, if (state.dpad and 0x02 != 0) 1 else 0)
        setButtonFlag(ControllerPacket.DOWN_FLAG, if (state.dpad and 0x04 != 0) 1 else 0)
        setButtonFlag(ControllerPacket.LEFT_FLAG, if (state.dpad and 0x08 != 0) 1 else 0)

        setButtonFlag(ControllerPacket.PADDLE1_FLAG, if (state.leftPaddle1) 1 else 0)
        setButtonFlag(ControllerPacket.PADDLE2_FLAG, if (state.rightPaddle1) 1 else 0)
        setButtonFlag(ControllerPacket.PADDLE3_FLAG, if (state.leftPaddle2) 1 else 0)
        setButtonFlag(ControllerPacket.PADDLE4_FLAG, if (state.rightPaddle2) 1 else 0)
        setButtonFlag(
            ControllerPacket.TOUCHPAD_FLAG,
            if (state.touchpad1Click || state.touchpad2Click) 1 else 0,
        )

        emitTouch(0, state.touch1, lastTouch1Down)
        emitTouch(1, state.touch2, lastTouch2Down)
        lastTouch1Down = state.touch1.active
        lastTouch2Down = state.touch2.active

        reportInput()
        reportMotion()
    }

    private fun emitTouch(pointerId: Int, touch: SInputProtocol.Touch, wasDown: Boolean) {
        when {
            touch.active && !wasDown -> reportTouchpadEvent(
                GkmeBridge.LI_TOUCH_EVENT_DOWN, pointerId,
                touch.x, touch.y, touch.pressure,
            )
            touch.active -> reportTouchpadEvent(
                GkmeBridge.LI_TOUCH_EVENT_MOVE, pointerId,
                touch.x, touch.y, touch.pressure,
            )
            wasDown -> reportTouchpadEvent(
                GkmeBridge.LI_TOUCH_EVENT_UP, pointerId,
                touch.x, touch.y, 0f,
            )
        }
    }

    private fun findHidInterface(): UsbInterface? {
        var fallback: UsbInterface? = null
        for (index in 0 until device.interfaceCount) {
            val intf = device.getInterface(index)
            if (intf.endpointCount < 2) continue
            if (intf.interfaceClass == UsbConstants.USB_CLASS_HID) return intf
            if (fallback == null) fallback = intf
        }
        return fallback
    }

    private fun findEndpoints(intf: UsbInterface): Pair<UsbEndpoint, UsbEndpoint>? {
        var input: UsbEndpoint? = null
        var output: UsbEndpoint? = null
        for (index in 0 until intf.endpointCount) {
            val endpoint = intf.getEndpoint(index)
            if (endpoint.direction == UsbConstants.USB_DIR_IN) {
                if (input == null) input = endpoint
            } else if (output == null) {
                output = endpoint
            }
        }
        return if (input != null && output != null) input to output else null
    }

    private fun writeReport(report: ByteArray): Boolean {
        val endpoint = outEndpoint ?: return false
        return try {
            synchronized(writeLock) {
                connection.bulkTransfer(endpoint, report, report.size, WRITE_TIMEOUT_MS) == report.size
            }
        } catch (e: Exception) {
            Log.w(TAG, "write failed", e)
            false
        }
    }

    private fun amp16(value: Float): Int {
        if (!(value > 0f)) return 0
        if (value >= 1f) return 65535
        return Math.round(value * 65535f)
    }

    private fun freq16(value: Float): Int {
        if (!(value > 0f)) return 0
        return Math.round(value).coerceIn(0, 65535)
    }
}
