package com.zyz4.gkme.input.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.os.Process
import android.os.SystemClock
import com.zyz4.gkme.log.GkLog as Log
import com.zyz4.gkme.input.apex.ButterworthDecimator
import java.util.concurrent.locks.LockSupport

/**
 * Steam Controller 2026 (Triton) over the USB driver.
 *
 * The pad speaks a Triton-specific 0x42 state report and 8 kHz PCM. This driver
 * keeps SDL away from the interface, turns lizard mode off with a feature report,
 * parses input itself and streams mu-law PCM (31 frames per 3.875 ms packet).
 *
 * The protocol layout is from SDL's `SDL_hidapi_steam_triton.c` and the Valve
 * controller headers (zlib); the implementation is original Kotlin.
 */
class SteamTritonController(
    private val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    deviceId: Int,
    listener: UsbDriverListener,
) : AbstractController(deviceId, listener, device.vendorId, device.productId) {

    companion object {
        private const val TAG = "SteamTriton"
        private const val READ_TIMEOUT_MS = 500
        private const val WRITE_TIMEOUT_MS = 100
        private const val FEATURE_INTERVAL_MS = 3_000L
        private const val PACKET_PERIOD_NS = 3_875_000L
        private const val QUIET_STOP_MS = 3_000L

        fun canClaimDevice(device: UsbDevice): Boolean =
            SteamTritonProtocol.isProduct(device.vendorId, device.productId) &&
                device.interfaceCount >= 1
    }

    private var inEndpoint: UsbEndpoint? = null
    private var outEndpoint: UsbEndpoint? = null
    private var hidInterface: UsbInterface? = null
    private var inputThread: Thread? = null
    private var streamThread: Thread? = null
    private val writeLock = Any()

    @Volatile
    private var running = false

    @Volatile
    private var streaming = false

    @Volatile
    private var lastPcmAt = 0L

    @Volatile
    private var lastTouchLeft = false

    @Volatile
    private var lastTouchRight = false

    private var lastLizardAt = 0L
    private var lizardFailureLogged = false

    private val leftDecimator = ButterworthDecimator(48_000, 8_000, 3_500)
    private val rightDecimator = ButterworthDecimator(48_000, 8_000, 3_500)
    private val pcmRing = ShortRing(4_096)

    init {
        type = GkmeBridge.LI_CTYPE_XBOX
        capabilities = (
            GkmeBridge.LI_CCAP_ANALOG_TRIGGERS.toInt() or
                GkmeBridge.LI_CCAP_RUMBLE.toInt() or
                GkmeBridge.LI_CCAP_GYRO.toInt() or
                GkmeBridge.LI_CCAP_ACCEL.toInt() or
                GkmeBridge.LI_CCAP_TOUCHPAD.toInt() or
                GkmeBridge.LI_CCAP_DUAL_TOUCHPAD.toInt() or
                GkmeBridge.LI_CCAP_HAPTIC_PCM.toInt()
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
                ControllerPacket.PADDLE3_FLAG or ControllerPacket.PADDLE4_FLAG or
                ControllerPacket.TOUCHPAD_FLAG
        buttonFlags = supportedButtonFlags
    }

    override fun start(): Boolean {
        if (running) return true
        val intf = findHidInterface()
        val endpoints = intf?.let { findEndpoints(it) }
        if (intf == null || endpoints == null) {
            Log.w(TAG, "no 64-byte HID IN/OUT pair")
            return false
        }
        if (!connection.claimInterface(intf, true)) {
            Log.w(TAG, "claim failed for interface ${intf.id}")
            return false
        }
        hidInterface = intf
        inEndpoint = endpoints.first
        outEndpoint = endpoints.second
        running = true
        inputThread = Thread({ inputLoop() }, "GkmeTritonInput").apply {
            isDaemon = true
            start()
        }
        sendLizardOff()
        return true
    }

    override fun stop() {
        running = false
        stopStream()
        inputThread?.let { runCatching { it.join(600) } }
        inputThread = null
        if (lastTouchLeft || lastTouchRight) {
            runCatching {
                reportTouchpadEvent(GkmeBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0f, 0f, 0f)
            }
        }
        lastTouchLeft = false
        lastTouchRight = false
        hidInterface?.let { runCatching { connection.releaseInterface(it) } }
        hidInterface = null
        runCatching { connection.close() }
        notifyDeviceRemoved()
    }

    override fun hasPaddleSupport(): Boolean = true

    override fun hasAdaptiveTriggerSupport(): Boolean = false

    override fun hasAdvancedAudioHapticsSupport(): Boolean = true

    override fun isAdvancedAudioHapticsActive(): Boolean = streamThread?.isAlive == true

    override fun startAdvancedAudioHaptics(): Boolean {
        startStream()
        return streamThread?.isAlive == true
    }

    override fun stopAdvancedAudioHaptics() {
        stopStream()
    }

    override fun submitNativeAudioHapticsFrame(frame: ByteArray): Boolean {
        if (frame.isEmpty() || frame.size % 8 != 0) return false
        val frames = frame.size / 8
        val left = ShortArray(frames)
        val right = ShortArray(frames)
        for (index in 0 until frames) {
            val at = index * 8
            left[index] = readShortLe(frame, at + 4)
            right[index] = readShortLe(frame, at + 6)
        }
        pcmRing.push(leftDecimator.process(left), rightDecimator.process(right))
        lastPcmAt = SystemClock.elapsedRealtime()
        if (streamThread?.isAlive != true) startStream()
        return true
    }

    override fun rumble(lowFreqMotor: Short, highFreqMotor: Short) {
        // PCM owns the actuators while it runs; the simple report is the fallback.
        if (streaming) return
        writeReport(
            pad64(
                SteamTritonProtocol.encodeRumble(
                    lowFreqMotor.toInt() and 0xFFFF,
                    highFreqMotor.toInt() and 0xFFFF,
                ),
            ),
        )
    }

    override fun rumbleTriggers(leftTrigger: Short, rightTrigger: Short) {
        // Triton has no separate trigger actuators; the grips carry the haptics.
    }

    override fun sendCommand(data: ByteArray) {
        writeReport(data)
    }

    private fun inputLoop() {
        val buffer = ByteArray(64)
        while (running) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastLizardAt >= FEATURE_INTERVAL_MS) {
                sendLizardOff()
                lastLizardAt = now
            }
            val read = try {
                connection.bulkTransfer(inEndpoint, buffer, buffer.size, READ_TIMEOUT_MS)
            } catch (_: Exception) {
                -1
            }
            if (read <= 0) continue
            if (buffer[0].toInt() and 0xFF == SteamTritonProtocol.REPORT_STATE) {
                publishInput(buffer)
            }
        }
    }

    private fun publishInput(report: ByteArray) {
        val state = SteamTritonProtocol.parseInput(report) ?: return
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
        setButtonFlag(ControllerPacket.MISC_FLAG, if (state.qam) 1 else 0)
        setButtonFlag(
            ControllerPacket.TOUCHPAD_FLAG,
            if (state.leftTouchpadClick || state.rightTouchpadClick) 1 else 0,
        )

        setButtonFlag(ControllerPacket.UP_FLAG, if (state.dpad and 0x01 != 0) 1 else 0)
        setButtonFlag(ControllerPacket.RIGHT_FLAG, if (state.dpad and 0x02 != 0) 1 else 0)
        setButtonFlag(ControllerPacket.DOWN_FLAG, if (state.dpad and 0x04 != 0) 1 else 0)
        setButtonFlag(ControllerPacket.LEFT_FLAG, if (state.dpad and 0x08 != 0) 1 else 0)

        setButtonFlag(ControllerPacket.PADDLE1_FLAG, if (state.leftPaddle1) 1 else 0)
        setButtonFlag(ControllerPacket.PADDLE2_FLAG, if (state.rightPaddle1) 1 else 0)
        setButtonFlag(ControllerPacket.PADDLE3_FLAG, if (state.leftPaddle2) 1 else 0)
        setButtonFlag(ControllerPacket.PADDLE4_FLAG, if (state.rightPaddle2) 1 else 0)

        emitTouch(0, state.leftTouch, lastTouchLeft)
        emitTouch(1, state.rightTouch, lastTouchRight)
        lastTouchLeft = state.leftTouch.active
        lastTouchRight = state.rightTouch.active

        reportInput()
        reportMotion()
    }

    private fun emitTouch(pointerId: Int, touch: SteamTritonProtocol.Touch, wasDown: Boolean) {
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

    private fun startStream() {
        if (!running || streamThread?.isAlive == true) return
        streamThread = Thread({ streamLoop() }, "GkmeTritonHaptic").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
            start()
        }
    }

    private fun stopStream() {
        if (streamThread == null) return
        val thread = streamThread
        streamThread = null
        thread?.let { runCatching { it.join(600) } }
        streaming = false
        runCatching { writeConfig(false) }
    }

    private fun streamLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        try {
            writeConfig(false)
            LockSupport.parkNanos(10_000_000L)
            writeConfig(true)
            streaming = true
            var deadline = System.nanoTime()
            val interleaved = ShortArray(SteamTritonProtocol.FRAMES_PER_PACKET * 2)
            while (running && streamThread === Thread.currentThread()) {
                val quiet = SystemClock.elapsedRealtime() - lastPcmAt > QUIET_STOP_MS
                if (quiet) {
                    writeConfig(false)
                    streaming = false
                    while (running && streamThread === Thread.currentThread() &&
                        SystemClock.elapsedRealtime() - lastPcmAt > QUIET_STOP_MS
                    ) {
                        LockSupport.parkNanos(10_000_000L)
                    }
                    if (!running || streamThread !== Thread.currentThread()) break
                    writeConfig(false)
                    LockSupport.parkNanos(10_000_000L)
                    writeConfig(true)
                    streaming = true
                    deadline = System.nanoTime()
                    continue
                }
                pcmRing.pop(interleaved)
                if (!writeReport(SteamTritonProtocol.encodePcmPacket(interleaved))) break
                deadline += PACKET_PERIOD_NS
                val wait = deadline - System.nanoTime()
                if (wait > 0) LockSupport.parkNanos(wait) else deadline = System.nanoTime()
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            Log.w(TAG, "stream stopped", e)
        } finally {
            streaming = false
        }
    }

    private fun findHidInterface(): UsbInterface? {
        var fallback: UsbInterface? = null
        for (index in 0 until device.interfaceCount) {
            val intf = device.getInterface(index)
            if (intf.endpointCount < 2) continue
            var has64 = false
            for (e in 0 until intf.endpointCount) {
                if (intf.getEndpoint(e).maxPacketSize >= 64) has64 = true
            }
            if (intf.interfaceClass == UsbConstants.USB_CLASS_HID && has64) return intf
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

    private fun sendLizardOff() {
        val intf = hidInterface ?: return
        try {
            val written = connection.controlTransfer(
                0x21, 0x09, 0x0301, intf.id,
                SteamTritonProtocol.buildLizardOff(), 63, 200,
            )
            if (written < 0 && !lizardFailureLogged) {
                Log.w(TAG, "SET_REPORT(lizard off) failed: $written")
                lizardFailureLogged = true
            }
        } catch (e: Exception) {
            if (!lizardFailureLogged) {
                Log.w(TAG, "SET_REPORT(lizard off) failed", e)
                lizardFailureLogged = true
            }
        }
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

    private fun writeConfig(enable: Boolean) {
        writeReport(pad64(SteamTritonProtocol.buildPcmConfig(enable)))
    }

    /** HID interfaces normally require a full 64-byte output report. */
    private fun pad64(report: ByteArray): ByteArray {
        if (report.size >= 64) return report
        return report.copyOf(64)
    }

    private fun readShortLe(bytes: ByteArray, offset: Int): Short =
        ((bytes[offset].toInt() and 0xFF) or (bytes[offset + 1].toInt() shl 8)).toShort()

    private class ShortRing(capacity: Int) {
        private val left = ShortArray(capacity)
        private val right = ShortArray(capacity)
        private var head = 0
        private var size = 0

        @Synchronized
        fun push(leftIn: ShortArray, rightIn: ShortArray) {
            val count = minOf(leftIn.size, rightIn.size)
            for (index in 0 until count) {
                if (size == left.size) {
                    head = (head + 1) % left.size
                    size--
                }
                val at = (head + size) % left.size
                left[at] = leftIn[index]
                right[at] = rightIn[index]
                size++
            }
        }

        @Synchronized
        fun pop(out: ShortArray) {
            for (index in 0 until out.size / 2) {
                if (size == 0) {
                    out[index * 2] = 0
                    out[index * 2 + 1] = 0
                } else {
                    out[index * 2] = left[head]
                    out[index * 2 + 1] = right[head]
                    head = (head + 1) % left.size
                    size--
                }
            }
        }
    }
}
