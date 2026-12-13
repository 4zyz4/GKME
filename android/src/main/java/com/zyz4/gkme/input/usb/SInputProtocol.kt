package com.zyz4.gkme.input.usb

/**
 * SInput (Hand Held Legend / HOJA) USB protocol.
 *
 * Facts come from SDL's `SDL_hidapi_sinput.c` (zlib) and the public SInput
 * protocol documentation. The command and input layouts are original Kotlin.
 *
 * Input reports are 64 bytes and start with 0x01. Command reports are 48 bytes
 * and start with 0x03. Haptic type 1 carries two frequency/amplitude bands per
 * side, each a little-endian uint16.
 */
object SInputProtocol {

    const val RASPBERRY_PI_VID = 0x2E8A
    const val ANDGAMER_VID = 0x38D2
    const val GENERIC_PID = 0x10C6

    const val REPORT_ID_JOYSTICK_INPUT = 0x01
    const val REPORT_ID_INPUT_CMD = 0x02
    const val REPORT_ID_OUTPUT_CMD = 0x03

    const val CMD_HAPTIC = 0x01
    const val CMD_FEATURES = 0x02
    const val CMD_PLAYER_LED = 0x03
    const val CMD_RGB = 0x04

    const val INPUT_REPORT_SIZE = 64
    const val COMMAND_REPORT_SIZE = 48

    fun isSInput(vendorId: Int, productId: Int): Boolean = when (vendorId) {
        RASPBERRY_PI_VID -> productId in setOf(0x10C6, 0x10DF, 0x10DD, 0x10E0, 0x10E5)
        ANDGAMER_VID -> productId == 0x1014
        else -> false
    }

    data class Features(
        val protocolVersion: Int,
        val rumble: Boolean,
        val playerLed: Boolean,
        val accelerometer: Boolean,
        val gyroscope: Boolean,
        val leftStick: Boolean,
        val rightStick: Boolean,
        val leftTrigger: Boolean,
        val rightTrigger: Boolean,
        val touchpad: Boolean,
        val rgb: Boolean,
        val handleheld: Boolean,
        val gamepadType: Int,
        val subProduct: Int,
        val pollingUs: Int,
        val accelRangeG: Int,
        val gyroRangeDps: Int,
        val masks: IntArray,
        val touchpadCount: Int,
        val touchpadFingers: Int,
    ) {
        val accelScale: Float
            get() = 9.80665f / (32768.0f / accelRangeG.coerceAtLeast(1))
        val gyroScale: Float
            get() = (Math.PI.toFloat() / 180.0f) / (32768.0f / gyroRangeDps.coerceAtLeast(1))
    }

    fun buildFeatureRequest(): ByteArray {
        val report = ByteArray(COMMAND_REPORT_SIZE)
        report[0] = REPORT_ID_OUTPUT_CMD.toByte()
        report[1] = CMD_FEATURES.toByte()
        return report
    }

    /** Conservative capabilities used until the pad answers the features request. */
    fun defaultFeatures(): Features = Features(
        protocolVersion = 0,
        rumble = true,
        playerLed = true,
        accelerometer = true,
        gyroscope = true,
        leftStick = true,
        rightStick = true,
        leftTrigger = true,
        rightTrigger = true,
        touchpad = false,
        rgb = false,
        handleheld = false,
        gamepadType = 0,
        subProduct = 0,
        pollingUs = 1_000,
        accelRangeG = 8,
        gyroRangeDps = 2_000,
        masks = intArrayOf(0xFF, 0xFF, 0xFF, 0xFF),
        touchpadCount = 0,
        touchpadFingers = 0,
    )

    fun parseFeatures(report: ByteArray): Features? {
        if (report.size < 26) return null
        if (report[0].toInt() and 0xFF != REPORT_ID_INPUT_CMD) return null
        if (report[1].toInt() and 0xFF != CMD_FEATURES) return null
        val p = 2
        fun u8(offset: Int) = report[p + offset].toInt() and 0xFF
        fun u16(offset: Int) = u8(offset) or (u8(offset + 1) shl 8)
        val flags2 = u8(2)
        val flags3 = u8(3)
        return Features(
            protocolVersion = u16(0),
            rumble = flags2 and 0x01 != 0,
            playerLed = flags2 and 0x02 != 0,
            accelerometer = flags2 and 0x04 != 0,
            gyroscope = flags2 and 0x08 != 0,
            leftStick = flags2 and 0x10 != 0,
            rightStick = flags2 and 0x20 != 0,
            leftTrigger = flags2 and 0x40 != 0,
            rightTrigger = flags2 and 0x80 != 0,
            touchpad = flags3 and 0x01 != 0,
            rgb = flags3 and 0x02 != 0,
            handleheld = flags3 and 0x04 != 0,
            gamepadType = u8(4),
            subProduct = u8(5),
            pollingUs = u16(6),
            accelRangeG = u16(8).coerceAtLeast(1),
            gyroRangeDps = u16(10).coerceAtLeast(1),
            masks = intArrayOf(u8(12), u8(13), u8(14), u8(15)),
            touchpadCount = u8(16),
            touchpadFingers = u8(17),
        )
    }

    data class Touch(
        val active: Boolean,
        val x: Float,
        val y: Float,
        val pressure: Float,
    )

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
        val guide: Boolean,
        val capture: Boolean,
        val leftShoulder: Boolean,
        val rightShoulder: Boolean,
        val leftStick: Boolean,
        val rightStick: Boolean,
        val leftPaddle1: Boolean,
        val rightPaddle1: Boolean,
        val leftPaddle2: Boolean,
        val rightPaddle2: Boolean,
        val touchpad1Click: Boolean,
        val touchpad2Click: Boolean,
        val touch1: Touch,
        val touch2: Touch,
        val gyroX: Float,
        val gyroY: Float,
        val gyroZ: Float,
        val accelX: Float,
        val accelY: Float,
        val accelZ: Float,
    )

    fun parseInput(report: ByteArray, features: Features): InputState? {
        if (report.size < 35) return null
        if (report[0].toInt() and 0xFF != REPORT_ID_JOYSTICK_INPUT) return null

        fun u8(offset: Int) = report[offset].toInt() and 0xFF
        fun s16(offset: Int) = (u8(offset) or (report[offset + 1].toInt() shl 8)).toShort().toInt()

        val b0 = u8(3)
        val b1 = u8(4)
        val b2 = u8(5)
        val dpad = (if (b0 and 0x10 != 0) 0x01 else 0) or
            (if (b0 and 0x20 != 0) 0x02 else 0) or
            (if (b0 and 0x40 != 0) 0x04 else 0) or
            (if (b0 and 0x80 != 0) 0x08 else 0)

        val gyroScale = features.gyroScale
        val accelScale = features.accelScale
        return InputState(
            leftX = s16(7) / 32767.0f,
            leftY = s16(9) / 32767.0f,
            rightX = s16(11) / 32767.0f,
            rightY = s16(13) / 32767.0f,
            leftTrigger = ((u8(15) or (u8(16) shl 8)) / 32767.0f).coerceIn(0.0f, 1.0f),
            rightTrigger = ((u8(17) or (u8(18) shl 8)) / 32767.0f).coerceIn(0.0f, 1.0f),
            dpad = dpad,
            b = b0 and 0x01 != 0,
            a = b0 and 0x02 != 0,
            y = b0 and 0x04 != 0,
            x = b0 and 0x08 != 0,
            leftStick = b1 and 0x01 != 0,
            rightStick = b1 and 0x02 != 0,
            leftShoulder = b1 and 0x04 != 0,
            rightShoulder = b1 and 0x08 != 0,
            leftPaddle1 = b1 and 0x40 != 0,
            rightPaddle1 = b1 and 0x80 != 0,
            start = b2 and 0x01 != 0,
            back = b2 and 0x02 != 0,
            guide = b2 and 0x04 != 0,
            capture = b2 and 0x08 != 0,
            leftPaddle2 = b2 and 0x10 != 0,
            rightPaddle2 = b2 and 0x20 != 0,
            touchpad1Click = b2 and 0x40 != 0,
            touchpad2Click = b2 and 0x80 != 0,
            touch1 = if (features.touchpad) {
                val p = u8(39) or (u8(40) shl 8)
                Touch(
                    active = p > 0,
                    x = (s16(35) / 65536.0f + 0.5f).coerceIn(0.0f, 1.0f),
                    y = (s16(37) / 65536.0f + 0.5f).coerceIn(0.0f, 1.0f),
                    pressure = (p / 32768.0f).coerceIn(0.0f, 1.0f),
                )
            } else {
                Touch(false, 0.5f, 0.5f, 0f)
            },
            touch2 = if (features.touchpad) {
                val p = u8(45) or (u8(46) shl 8)
                Touch(
                    active = p > 0,
                    x = (s16(41) / 65536.0f + 0.5f).coerceIn(0.0f, 1.0f),
                    y = (s16(43) / 65536.0f + 0.5f).coerceIn(0.0f, 1.0f),
                    pressure = (p / 32768.0f).coerceIn(0.0f, 1.0f),
                )
            } else {
                Touch(false, 0.5f, 0.5f, 0f)
            },
            gyroX = -s16(29) * gyroScale,
            gyroY = s16(31) * gyroScale,
            gyroZ = -s16(33) * gyroScale,
            accelX = -s16(23) * accelScale,
            accelY = s16(25) * accelScale,
            accelZ = -s16(27) * accelScale,
        )
    }

    /** Type 1 frame: two frequency/amplitude bands per side. */
    fun encodeHaptics(
        leftFreq1: Int, leftAmp1: Int,
        leftFreq2: Int, leftAmp2: Int,
        rightFreq1: Int, rightAmp1: Int,
        rightFreq2: Int, rightAmp2: Int,
    ): ByteArray {
        val report = ByteArray(COMMAND_REPORT_SIZE)
        report[0] = REPORT_ID_OUTPUT_CMD.toByte()
        report[1] = CMD_HAPTIC.toByte()
        report[2] = 0x01
        put16(report, 3, leftFreq1)
        put16(report, 5, leftAmp1)
        put16(report, 7, leftFreq2)
        put16(report, 9, leftAmp2)
        put16(report, 11, rightFreq1)
        put16(report, 13, rightAmp1)
        put16(report, 15, rightFreq2)
        put16(report, 17, rightAmp2)
        return report
    }

    /** Type 2 frame: ERM-style amplitude only. */
    fun encodeRumble(leftAmp: Int, rightAmp: Int): ByteArray {
        val report = ByteArray(COMMAND_REPORT_SIZE)
        report[0] = REPORT_ID_OUTPUT_CMD.toByte()
        report[1] = CMD_HAPTIC.toByte()
        report[2] = 0x02
        report[3] = leftAmp.coerceIn(0, 255).toByte()
        report[4] = 0
        report[5] = rightAmp.coerceIn(0, 255).toByte()
        report[6] = 0
        return report
    }

    fun encodePlayerLed(player: Int): ByteArray {
        val report = ByteArray(COMMAND_REPORT_SIZE)
        report[0] = REPORT_ID_OUTPUT_CMD.toByte()
        report[1] = CMD_PLAYER_LED.toByte()
        report[2] = player.coerceIn(0, 255).toByte()
        return report
    }

    fun encodeRgb(red: Int, green: Int, blue: Int): ByteArray {
        val report = ByteArray(COMMAND_REPORT_SIZE)
        report[0] = REPORT_ID_OUTPUT_CMD.toByte()
        report[1] = CMD_RGB.toByte()
        report[2] = red.coerceIn(0, 255).toByte()
        report[3] = green.coerceIn(0, 255).toByte()
        report[4] = blue.coerceIn(0, 255).toByte()
        return report
    }

    private fun put16(report: ByteArray, offset: Int, value: Int) {
        val v = value.coerceIn(0, 65535)
        report[offset] = (v and 0xFF).toByte()
        report[offset + 1] = ((v shr 8) and 0xFF).toByte()
    }
}
