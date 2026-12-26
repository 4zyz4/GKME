package com.zyz4.gkme.input.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.os.Process
import android.os.SystemClock
import com.zyz4.gkme.log.GkLog as Log
import com.zyz4.gkme.input.AdaptiveTriggerEffect
import com.zyz4.gkme.input.apex.Apex6Protocol
import com.zyz4.gkme.input.apex.Apex6VoiceEngine
import java.util.concurrent.locks.LockSupport

/**
 * Flydigi APEX 6 / APEX 6 Pro over the USB driver.
 *
 * The pad exposes one HID interface that carries both input (0xEF) and the vendor
 * commands. Taking it through [UsbDriverService] keeps SDL's HIDAPI driver away and
 * makes the four voice coils reachable at the same time, at the cost of parsing the
 * input report here. The layout is the one SDL's Flydigi driver reads; the protocol
 * facts come from ApexSenseBridge (MIT) and openflydigi (MIT/CC0).
 */
class Apex6Controller(
    private val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    deviceId: Int,
    listener: UsbDriverListener,
) : AbstractController(deviceId, listener, device.vendorId, device.productId) {

    companion object {
        private const val TAG = "Apex6Controller"
        private const val HEARTBEAT_MS = 15_000L
        private const val READ_TIMEOUT_MS = 500
        private const val WRITE_TIMEOUT_MS = 100
        private const val FRAME_MS = 8L
        private const val ENABLE_DELAY_MS = 94L

        fun canClaimDevice(device: UsbDevice): Boolean =
            Apex6Protocol.isProduct(device.vendorId, device.productId) &&
                device.interfaceCount >= 1
    }

    private val engine = Apex6VoiceEngine()
    private val claimedInterfaces = ArrayList<UsbInterface>()
    private val hapticLock = java.lang.Object()
    private val writeLock = Any()
    private val effectLeft = ByteArray(11)
    private val effectRight = ByteArray(11)

    private var inEndpoint: UsbEndpoint? = null
    private var outEndpoint: UsbEndpoint? = null
    private var inputThread: Thread? = null
    private var hapticThread: Thread? = null

    @Volatile
    private var running = false

    @Volatile
    private var hapticRunning = false

    @Volatile
    private var info: Apex6Protocol.DeviceInfo? = null

    init {
        type = GkmeBridge.LI_CTYPE_XBOX
        capabilities = (
            GkmeBridge.LI_CCAP_ANALOG_TRIGGERS.toInt() or
                GkmeBridge.LI_CCAP_RUMBLE.toInt() or
                GkmeBridge.LI_CCAP_GYRO.toInt() or
                GkmeBridge.LI_CCAP_ACCEL.toInt() or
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
        claimedInterfaces.add(intf)

        inEndpoint = endpoints.first
        outEndpoint = endpoints.second

        running = true
        inputThread = Thread({ inputLoop() }, "GkmeApex6Input").apply {
            isDaemon = true
            start()
        }
        sendAcquire()
        sendCheckArch()
        sendInfo()
        sendStatus()
        startHapticThread()
        return true
    }

    override fun stop() {
        if (!running && claimedInterfaces.isEmpty()) return
        running = false
        stopHapticThread()
        runCatching { sendCommand(Apex6Protocol.buildMotorDisable()[0]) }
        runCatching { sendCommand(Apex6Protocol.buildMotorDisable()[1]) }
        inputThread?.let { runCatching { it.join(600) } }
        inputThread = null
        releaseInterfaces()
        runCatching { connection.close() }
        notifyDeviceRemoved()
    }

    override fun hasPaddleSupport(): Boolean = true

    override fun hasAdaptiveTriggerSupport(): Boolean = info?.hasTriggerHaptics ?: true

    override fun hasAdvancedAudioHapticsSupport(): Boolean = info?.hasGripHaptics ?: true

    override fun isAdvancedAudioHapticsActive(): Boolean =
        hapticThread?.isAlive == true

    override fun startAdvancedAudioHaptics(): Boolean {
        if (!hasAdvancedAudioHapticsSupport()) return false
        startHapticThread()
        return hapticThread?.isAlive == true
    }

    override fun stopAdvancedAudioHaptics() {
        stopHapticThread()
    }

    override fun submitNativeAudioHapticsFrame(frame: ByteArray): Boolean {
        if (frame.isEmpty()) return false
        engine.submitPcm4ch48k(frame)
        if (hapticThread?.isAlive != true) startHapticThread()
        wakeHaptics()
        return true
    }

    override fun rumble(lowFreqMotor: Short, highFreqMotor: Short) {
        engine.setRumble(amplitude(lowFreqMotor), amplitude(highFreqMotor))
        if (hapticThread?.isAlive != true) startHapticThread()
        wakeHaptics()
    }

    override fun rumbleTriggers(leftTrigger: Short, rightTrigger: Short) {
        val left = amplitude(leftTrigger)
        val right = amplitude(rightTrigger)
        engine.setTriggerEffect(0, AdaptiveTriggerEffect.vibrationPacket(left))
        engine.setTriggerEffect(1, AdaptiveTriggerEffect.vibrationPacket(right))
        if (hapticThread?.isAlive != true) startHapticThread()
        wakeHaptics()
    }

    override fun setAdaptiveTriggerEffects(
        eventFlags: Byte, typeLeft: Byte, typeRight: Byte,
        left: ByteArray?, right: ByteArray?,
    ) {
        val flags = eventFlags.toInt() and 0xFF
        if (flags and 0x08 != 0) {
            effectLeft[0] = typeLeft
            (left ?: ByteArray(10)).copyInto(effectLeft, 1, 0, minOf(10, left?.size ?: 0))
            engine.setTriggerEffect(0, effectLeft.copyOf())
        }
        if (flags and 0x04 != 0) {
            effectRight[0] = typeRight
            (right ?: ByteArray(10)).copyInto(effectRight, 1, 0, minOf(10, right?.size ?: 0))
            engine.setTriggerEffect(1, effectRight.copyOf())
        }
        if (hapticThread?.isAlive != true) startHapticThread()
        wakeHaptics()
    }

    override fun sendCommand(data: ByteArray) {
        writeReport(data)
    }

    private fun findHidInterface(): UsbInterface? {
        var fallback: UsbInterface? = null
        for (index in 0 until device.interfaceCount) {
            val intf = device.getInterface(index)
            if (intf.endpointCount < 2) continue
            if (intf.interfaceClass == UsbConstants.USB_CLASS_HID) {
                if (hasUsagePage(intf, 0xFFA0)) return intf
                if (fallback == null) fallback = intf
            } else if (fallback == null) {
                fallback = intf
            }
        }
        return fallback
    }

    private fun hasUsagePage(intf: UsbInterface, usagePage: Int): Boolean {
        val descriptor = ByteArray(256)
        val length = try {
            connection.controlTransfer(
                0x81, 0x06, 0x2200, intf.id, descriptor, descriptor.size, READ_TIMEOUT_MS,
            )
        } catch (_: Exception) {
            -1
        }
        if (length < 3) return false
        val high = (usagePage ushr 8) and 0xFF
        val low = usagePage and 0xFF
        var index = 0
        while (index < length) {
            val item = descriptor[index].toInt() and 0xFF
            if (item == 0x05 && usagePage <= 0xFF && index + 1 < length) {
                if (descriptor[index + 1].toInt() and 0xFF == low) return true
            } else if (item == 0x06 && index + 2 < length) {
                if (descriptor[index + 1].toInt() and 0xFF == low &&
                    descriptor[index + 2].toInt() and 0xFF == high
                ) {
                    return true
                }
            }
            index++
        }
        return false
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

    private fun inputLoop() {
        val buffer = ByteArray(64)
        var lastHeartbeat = 0L
        while (running) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastHeartbeat >= HEARTBEAT_MS) {
                sendAcquire()
                sendInfo()
                sendStatus()
                lastHeartbeat = now
            }
            val read = try {
                connection.bulkTransfer(inEndpoint, buffer, buffer.size, READ_TIMEOUT_MS)
            } catch (_: Exception) {
                -1
            }
            if (read <= 0) continue
            handleReport(buffer, read)
        }
    }

    private fun handleReport(data: ByteArray, length: Int) {
        val base = when {
            length >= 32 && data[0].toInt() and 0xFF == 0x5A -> 0
            length >= 33 && data[0].toInt() == 0 &&
                data[1].toInt() and 0xFF == 0x5A -> 1
            else -> return
        }
        if (length - base < 31) return
        if (data[base + 1].toInt() and 0xFF != 0xA5) return
        when (data[base + 2].toInt() and 0xFF) {
            Apex6Protocol.CMD_INPUT -> publishInput(data)
            Apex6Protocol.CMD_GET_INFO -> {
                val end = minOf(length, base + Apex6Protocol.FRAME_SIZE)
                val parsed = Apex6Protocol.parseDeviceInfo(data.copyOfRange(base, end))
                info = parsed
                if (parsed != null && !parsed.hasGripHaptics && !parsed.hasTriggerHaptics) {
                    stopHapticThread()
                }
            }
        }
    }

    private fun publishInput(data: ByteArray) {
        val state = Apex6Protocol.parseInputReport(data) ?: return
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

        setButtonFlag(ControllerPacket.UP_FLAG, if (state.dpad and 0x01 != 0) 1 else 0)
        setButtonFlag(ControllerPacket.RIGHT_FLAG, if (state.dpad and 0x02 != 0) 1 else 0)
        setButtonFlag(ControllerPacket.DOWN_FLAG, if (state.dpad and 0x04 != 0) 1 else 0)
        setButtonFlag(ControllerPacket.LEFT_FLAG, if (state.dpad and 0x08 != 0) 1 else 0)

        setButtonFlag(ControllerPacket.PADDLE1_FLAG, if (state.m1) 1 else 0)
        setButtonFlag(ControllerPacket.PADDLE2_FLAG, if (state.m2) 1 else 0)
        setButtonFlag(ControllerPacket.PADDLE3_FLAG, if (state.m3) 1 else 0)
        setButtonFlag(ControllerPacket.PADDLE4_FLAG, if (state.m4) 1 else 0)

        reportInput()
        reportMotion()
    }

    private fun startHapticThread() {
        if (!hasAdvancedAudioHapticsSupport()) return
        if (hapticThread?.isAlive == true) return
        hapticRunning = true
        hapticThread = Thread({ hapticLoop() }, "GkmeApex6Haptic").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
            start()
        }
    }

    private fun stopHapticThread() {
        hapticRunning = false
        synchronized(hapticLock) { hapticLock.notifyAll() }
        hapticThread?.let { runCatching { it.join(600) } }
        hapticThread = null
        if (outEndpoint != null) {
            Apex6Protocol.buildMotorDisable().forEach { runCatching { writeReport(it) } }
        }
    }

    private fun hapticLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        var streaming = false
        try {
            var deadline = System.nanoTime()
            while (hapticRunning) {
                val active = engine.needsStream(System.currentTimeMillis())
                if (active && !streaming) {
                    val enable = Apex6Protocol.buildMotorEnable()
                    if (!writeReport(enable[0]) || !writeReport(enable[1])) break
                    LockSupport.parkNanos(ENABLE_DELAY_MS * 1_000_000L)
                    streaming = true
                    deadline = System.nanoTime()
                } else if (!active && streaming) {
                    Apex6Protocol.buildMotorDisable().forEach { writeReport(it) }
                    streaming = false
                }

                if (streaming) {
                    val report = Apex6Protocol.buildRealtimeMotor(
                        engine.nextBlock(),
                        route = Apex6Protocol.TriggerRoute.BOTH,
                        triggerOn = true,
                        leftGripOn = true,
                        rightGripOn = true,
                        interpolate = true,
                    )
                    if (!writeReport(report)) break
                } else {
                    synchronized(hapticLock) { hapticLock.wait(50) }
                    deadline = System.nanoTime()
                }

                deadline += FRAME_MS * 1_000_000L
                val wait = deadline - System.nanoTime()
                if (wait > 0) LockSupport.parkNanos(wait) else deadline = System.nanoTime()
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            Log.w(TAG, "haptic loop stopped", e)
        } finally {
            hapticRunning = false
            if (streaming) {
                Apex6Protocol.buildMotorDisable().forEach { runCatching { writeReport(it) } }
            }
        }
    }

    private fun wakeHaptics() {
        synchronized(hapticLock) { hapticLock.notifyAll() }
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

    private fun sendAcquire() {
        writeReport(Apex6Protocol.buildAcquire())
    }

    private fun sendInfo() {
        writeReport(Apex6Protocol.buildGetInfo())
    }

    private fun sendCheckArch() {
        writeReport(Apex6Protocol.buildCheckArchitecture())
    }

    private fun sendStatus() {
        writeReport(Apex6Protocol.buildStatus())
    }

    private fun releaseInterfaces() {
        for (intf in claimedInterfaces) {
            runCatching { connection.releaseInterface(intf) }
        }
        claimedInterfaces.clear()
    }

    /** 0..65535 motor value as the 0..255 byte the voice coils take. */
    private fun amplitude(value: Short): Int = (value.toInt() and 0xFFFF) / 257
}
