package com.zyz4.gkme.input.apex

/**
 * Flydigi APEX 6 / APEX 6 Pro GPA6 vendor protocol.
 *
 * Facts (report ids, framing, command numbers and sample layout) are ported from
 * ApexSenseBridge (MIT) `src/flydigi/Apex6Protocol.*` and openflydigi (MIT/CC0)
 * `docs/protocol/gpa6.md`. This file is original Kotlin, no PadForge code is used.
 *
 * A report is [REPORT_SIZE] bytes: one report id (0) followed by a 32-byte frame
 * `5A A5 <command> <length> <payload...> <checksum>`. The checksum is an 8-bit sum
 * over the command, length and payload bytes (frame offsets 2..30).
 */
object Apex6Protocol {

    const val VENDOR_ID = 0x37D7
    const val PRODUCT_ID = 0x2502

    const val FRAME_SIZE = 32
    const val REPORT_SIZE = 33
    const val REPORT_ID = 0x00

    const val MAGIC0 = 0x5A
    const val MAGIC1 = 0xA5

    const val CMD_GET_INFO = 0x01
    const val CMD_CHECK_ARCH = 0x07
    const val CMD_STATUS = 0x10
    const val CMD_ACQUIRE = 0x1C
    const val CMD_MOTOR_ROUTE = 0x53
    const val CMD_REALTIME_MOTOR = 0x57
    const val CMD_INPUT = 0xEF

    /** One realtime report carries eight 1 ms samples for each of the three channels. */
    const val SAMPLES_PER_REPORT = 8

    const val FEATURE_GRIP_HAPTIC = 0x80
    const val FEATURE_TRIGGER_HAPTIC = 0x10

    const val DEVICE_TYPE_APEX6 = 0x95
    const val DEVICE_TYPE_APEX6_PRO = 0x96
    const val DEVICE_TYPE_PHANTOM_BLADE_ZERO = 0x98

    /** The realtime column is routed to one trigger, both, or neither. */
    enum class TriggerRoute(val code: Int) {
        LEFT(0),
        RIGHT(1),
        BOTH(2),
        MUTE(3),
    }

    /** One 1 ms sample of the realtime stream. Values are signed, -127..127. */
    data class MotorSubframe(
        val trigger: Int = 0,
        val leftGrip: Int = 0,
        val rightGrip: Int = 0,
    )

    data class DeviceInfo(
        val deviceType: Int,
        val connectionMode: Int,
        val features: Int,
        val batteryLevel: Int,
        val chargingStatus: Int,
        val firmwareMain: Int,
        val firmwareReceiver: Int,
        val firmwareSi: Int,
        val firmwareTrigger: Int,
        val firmwareScreen: Int,
        val firmwareAdc: Int,
        val firmwareSstar: Int,
    ) {
        val isApex6Pro: Boolean
            get() = isProDeviceType(deviceType)

        val hasGripHaptics: Boolean
            get() = (features and FEATURE_GRIP_HAPTIC) != 0

        val hasTriggerHaptics: Boolean
            get() = (features and FEATURE_TRIGGER_HAPTIC) != 0
    }

    fun isProduct(vendorId: Int, productId: Int): Boolean =
        vendorId == VENDOR_ID && productId == PRODUCT_ID

    fun isProDeviceType(deviceType: Int): Boolean =
        deviceType == DEVICE_TYPE_APEX6_PRO || deviceType == DEVICE_TYPE_PHANTOM_BLADE_ZERO

    /** 8-bit sum over frame bytes 2..30. [report] is a full [REPORT_SIZE] report. */
    fun checksum(report: ByteArray): Int {
        if (report.size < REPORT_SIZE) return 0
        var sum = 0
        for (index in 3 until REPORT_SIZE - 1) {
            sum = (sum + (report[index].toInt() and 0xFF)) and 0xFF
        }
        return sum
    }

    fun buildCommand(command: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val report = ByteArray(REPORT_SIZE)
        report[0] = REPORT_ID.toByte()
        report[1] = MAGIC0.toByte()
        report[2] = MAGIC1.toByte()
        report[3] = command.toByte()
        val count = minOf(payload.size, REPORT_SIZE - 6)
        report[4] = (count + 2).toByte()
        payload.copyInto(report, destinationOffset = 5, startIndex = 0, endIndex = count)
        report[REPORT_SIZE - 1] = checksum(report).toByte()
        return report
    }

    fun buildGetInfo(): ByteArray = buildCommand(CMD_GET_INFO)

    fun buildCheckArchitecture(): ByteArray = buildCommand(CMD_CHECK_ARCH)

    /** Asks the pad to let third-party applications read its input (SDL sends 'SDL'). */
    fun buildAcquire(): ByteArray {
        val payload = ByteArray(23)
        payload[0] = 0x01
        payload[1] = 'S'.code.toByte()
        payload[2] = 'D'.code.toByte()
        payload[3] = 'L'.code.toByte()
        return buildCommand(CMD_ACQUIRE, payload)
    }

    fun buildStatus(): ByteArray = buildCommand(CMD_STATUS)

    data class InputState(
        val leftX: Float,
        val leftY: Float,
        val rightX: Float,
        val rightY: Float,
        val leftTrigger: Float,
        val rightTrigger: Float,
        val dpad: Int,
        val a: Boolean,
        val b: Boolean,
        val x: Boolean,
        val y: Boolean,
        val back: Boolean,
        val start: Boolean,
        val leftShoulder: Boolean,
        val rightShoulder: Boolean,
        val leftStick: Boolean,
        val rightStick: Boolean,
        val guide: Boolean,
        val m1: Boolean,
        val m2: Boolean,
        val m3: Boolean,
        val m4: Boolean,
        val leftExtra: Boolean,
        val rightExtra: Boolean,
        val gyroX: Float,
        val gyroY: Float,
        val gyroZ: Float,
        val accelX: Float,
        val accelY: Float,
        val accelZ: Float,
    )

    /**
     * Decodes an Apex 6 operator report (command 0xEF). The layout is the one SDL's
     * Flydigi driver reads (`SDL_hidapi_flydigi.c`, HandleStatePacketV2): a 32-byte
     * frame starting at 0x5A, optionally behind a zero report id. Gyro is deg/s and
     * accel m/s², with the 4096 units-per-g scale SDL uses for the Apex family.
     */
    fun parseInputReport(report: ByteArray): InputState? {
        val base = reportBase(report) ?: return null
        if (report.size - base < 31) return null
        if (report[base + 2].toInt() and 0xFF != CMD_INPUT) return null

        fun u(offset: Int): Int = report[base + offset].toInt() and 0xFF
        fun s16(offset: Int): Int =
            (report[base + offset].toInt() and 0xFF) or
                (report[base + offset + 1].toInt() shl 8)

        val hat = u(11) and 0x0F
        val dpad = when (hat) {
            0x01 -> 0x01
            0x03 -> 0x03
            0x02 -> 0x02
            0x06 -> 0x06
            0x04 -> 0x04
            0x0C -> 0x0C
            0x08 -> 0x08
            0x09 -> 0x09
            else -> 0
        }

        val primary = u(11)
        val secondary = u(12)
        val third = u(13)
        val fourth = u(14)

        val gyroScale = 2000.0f / 32767.0f
        val accelScale = 9.80665f / 4096.0f
        return InputState(
            leftX = s16(3) / 32767.0f,
            leftY = -s16(5) / 32767.0f,
            rightX = s16(7) / 32767.0f,
            rightY = -s16(9) / 32767.0f,
            leftTrigger = u(15) / 255.0f,
            rightTrigger = u(16) / 255.0f,
            dpad = dpad,
            a = primary and 0x10 != 0,
            b = primary and 0x20 != 0,
            back = primary and 0x40 != 0,
            x = primary and 0x80 != 0,
            y = secondary and 0x01 != 0,
            start = secondary and 0x02 != 0,
            leftShoulder = secondary and 0x04 != 0,
            rightShoulder = secondary and 0x08 != 0,
            leftStick = secondary and 0x40 != 0,
            rightStick = secondary and 0x80 != 0,
            guide = fourth and 0x08 != 0,
            m1 = third and 0x04 != 0,
            m2 = third and 0x08 != 0,
            m3 = third and 0x10 != 0,
            m4 = third and 0x20 != 0,
            leftExtra = third and 0x40 != 0,
            rightExtra = third and 0x80 != 0,
            gyroX = s16(17) * gyroScale,
            gyroY = s16(21) * gyroScale,
            gyroZ = -s16(19) * gyroScale,
            accelX = s16(23) * accelScale,
            accelY = s16(27) * accelScale,
            accelZ = -s16(25) * accelScale,
        )
    }

    /** Puts both triggers and (optionally) both grips on the realtime stream. */
    fun buildMotorEnable(realtimeGrips: Boolean = true): Array<ByteArray> {
        val triggers = byteArrayOf(0x01, 0x02, 0x03, 0x00, 0x40)
        val grips = if (realtimeGrips) {
            byteArrayOf(0x01, 0x12, 0x02, 0x40, 0x00)
        } else {
            byteArrayOf(0x01, 0x12, 0x00)
        }
        return arrayOf(buildCommand(CMD_MOTOR_ROUTE, triggers), buildCommand(CMD_MOTOR_ROUTE, grips))
    }

    /** Gives both triggers and both grips back to the controller's own firmware. */
    fun buildMotorDisable(): Array<ByteArray> = arrayOf(
        buildCommand(CMD_MOTOR_ROUTE, byteArrayOf(0x01, 0x02, 0x00)),
        buildCommand(CMD_MOTOR_ROUTE, byteArrayOf(0x01, 0x12, 0x00)),
    )

    fun buildTriggerEnable(route: TriggerRoute): ByteArray =
        buildCommand(CMD_MOTOR_ROUTE, byteArrayOf(0x01, triggerTarget(route).toByte(), 0x03, 0x00, 0x40))

    fun buildTriggerDisable(route: TriggerRoute): ByteArray =
        buildCommand(CMD_MOTOR_ROUTE, byteArrayOf(0x01, triggerTarget(route).toByte(), 0x00))

    fun buildRealtimeMotor(
        block: Array<MotorSubframe>,
        route: TriggerRoute = TriggerRoute.BOTH,
        triggerOn: Boolean = true,
        leftGripOn: Boolean = true,
        rightGripOn: Boolean = true,
        interpolate: Boolean = true,
    ): ByteArray {
        require(block.size == SAMPLES_PER_REPORT) {
            "a realtime report carries $SAMPLES_PER_REPORT samples, got ${block.size}"
        }
        val payload = ByteArray(1 + SAMPLES_PER_REPORT * 3)
        payload[0] = (
            (if (interpolate) 0x80 else 0) or
                (if (rightGripOn) 0x10 else 0) or
                (if (leftGripOn) 0x08 else 0) or
                (if (triggerOn) 0x04 else 0) or
                route.code
            ).toByte()
        for (index in 0 until SAMPLES_PER_REPORT) {
            val at = 1 + index * 3
            val sample = block[index]
            payload[at] = if (triggerOn) encode(sample.trigger) else 0x80.toByte()
            payload[at + 1] = if (leftGripOn) encode(sample.leftGrip) else 0x80.toByte()
            payload[at + 2] = if (rightGripOn) encode(sample.rightGrip) else 0x80.toByte()
        }
        return buildCommand(CMD_REALTIME_MOTOR, payload)
    }

    /**
     * Parses a get-info reply. Accepts a 33-byte report (with report id) or a 32-byte
     * frame. Returns null when the frame is not a valid get-info answer.
     */
    fun parseDeviceInfo(report: ByteArray): DeviceInfo? {
        val frame = protocolFrame(report) ?: return null
        if (frame[2].toInt() and 0xFF != CMD_GET_INFO) return null
        if (frame[FRAME_SIZE - 1].toInt() and 0xFF != frameChecksum(frame)) return null

        val payload = 5
        val featureOffset = payload + 24
        if (featureOffset >= FRAME_SIZE - 1) return null
        return DeviceInfo(
            deviceType = frame[payload].toInt() and 0xFF,
            connectionMode = frame[payload + 1].toInt() and 0xFF,
            features = frame[featureOffset].toInt() and 0xFF,
            batteryLevel = frame[payload + 6].toInt() and 0x0F,
            chargingStatus = (frame[payload + 6].toInt() shr 4) and 0x0F,
            firmwareMain = bigEndian(frame, payload + 10),
            firmwareReceiver = bigEndian(frame, payload + 12),
            firmwareSi = bigEndian(frame, payload + 14),
            firmwareTrigger = bigEndian(frame, payload + 16),
            firmwareScreen = bigEndian(frame, payload + 18),
            firmwareAdc = bigEndian(frame, payload + 20),
            firmwareSstar = bigEndian(frame, payload + 22),
        )
    }

    /** True when [report] is a valid reply to [command]. */
    fun isValidFrame(report: ByteArray, command: Int): Boolean {
        val frame = protocolFrame(report) ?: return false
        return frame[2].toInt() and 0xFF == command &&
            frame[FRAME_SIZE - 1].toInt() and 0xFF == frameChecksum(frame)
    }

    private fun triggerTarget(route: TriggerRoute): Int = when (route) {
        TriggerRoute.LEFT -> 0x00
        TriggerRoute.RIGHT -> 0x01
        TriggerRoute.BOTH, TriggerRoute.MUTE -> 0x02
    }

    private fun encode(sample: Int): Byte = (sample.coerceIn(-127, 127) + 128).toByte()

    private fun frameChecksum(frame: ByteArray): Int {
        var sum = 0
        for (index in 2 until FRAME_SIZE - 1) {
            sum = (sum + (frame[index].toInt() and 0xFF)) and 0xFF
        }
        return sum
    }

    /** Offset of the 0x5A magic in a report, tolerating a leading report id. */
    private fun reportBase(report: ByteArray): Int? = when {
        report.size >= FRAME_SIZE &&
            report[0].toInt() and 0xFF == MAGIC0 &&
            report[1].toInt() and 0xFF == MAGIC1 -> 0
        report.size >= REPORT_SIZE &&
            report[0].toInt() == REPORT_ID &&
            report[1].toInt() and 0xFF == MAGIC0 &&
            report[2].toInt() and 0xFF == MAGIC1 -> 1
        else -> null
    }

    private fun protocolFrame(report: ByteArray): ByteArray? = when {
        report.size >= REPORT_SIZE &&
            report[0].toInt() and 0xFF == REPORT_ID &&
            report[1].toInt() and 0xFF == MAGIC0 &&
            report[2].toInt() and 0xFF == MAGIC1 -> report.copyOfRange(1, REPORT_SIZE)
        report.size >= FRAME_SIZE &&
            report[0].toInt() and 0xFF == MAGIC0 &&
            report[1].toInt() and 0xFF == MAGIC1 -> report.copyOf(FRAME_SIZE)
        else -> null
    }

    private fun bigEndian(frame: ByteArray, offset: Int): Int =
        ((frame[offset].toInt() and 0xFF) shl 8) or (frame[offset + 1].toInt() and 0xFF)
}
