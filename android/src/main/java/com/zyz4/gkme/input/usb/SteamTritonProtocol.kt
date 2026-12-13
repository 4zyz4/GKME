package com.zyz4.gkme.input.usb

/**
 * Steam Controller 2026 (Triton) USB protocol.
 *
 * Facts come from SDL's Triton driver (`SDL_hidapi_steam_triton.c`) and
 * `steam/controller_structs.h` / `controller_constants.h` (zlib). The Kotlin is
 * original. Timing:
 *  - input state 0x42 (wired) carries `TritonMTUNoQuat_t` after the report id;
 *  - the pad streams 8 kHz PCM as 0x88 packets; mu-law carries 31 frames per
 *    64-byte packet, so a packet is due every 31/8000 s = 3.875 ms (258/s);
 *  - the 16-bit mode carries 15 frames and would need 533 packets/s, too tight
 *    for Android's synchronous USB writes, so this driver uses mu-law.
 */
object SteamTritonProtocol {

    const val VALVE_VID = 0x28DE
    const val PID_WIRED = 0x1302
    const val PID_PUCK = 0x1304
    const val PID_PUCK_ALT = 0x1305

    const val CMD_FEATURE = 0x01
    const val REPORT_STATE = 0x42
    const val REPORT_STATE_TS = 0x47
    const val REPORT_BATTERY = 0x43
    const val REPORT_WIRELESS = 0x79

    const val OUT_CONFIG = 0x86
    const val OUT_PCM = 0x88
    const val OUT_RUMBLE = 0x80

    const val TARGET_BOTH_GRIPS = 2
    const val MODE_8K_MULAW = 8
    const val FRAMES_PER_PACKET = 31
    const val SAMPLE_RATE = 8_000
    const val PACKET_PERIOD_US = FRAMES_PER_PACKET * 1_000_000 / SAMPLE_RATE // 3875

    fun isProduct(vendorId: Int, productId: Int): Boolean =
        vendorId == VALVE_VID &&
            productId in setOf(PID_WIRED, PID_PUCK, PID_PUCK_ALT)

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
        val qam: Boolean,
        val leftShoulder: Boolean,
        val rightShoulder: Boolean,
        val leftStick: Boolean,
        val rightStick: Boolean,
        val leftPaddle1: Boolean,
        val rightPaddle1: Boolean,
        val leftPaddle2: Boolean,
        val rightPaddle2: Boolean,
        val leftTouchpadClick: Boolean,
        val rightTouchpadClick: Boolean,
        val leftTouch: Touch,
        val rightTouch: Touch,
        val gyroX: Float,
        val gyroY: Float,
        val gyroZ: Float,
        val accelX: Float,
        val accelY: Float,
        val accelZ: Float,
    )

    /**
     * Decodes a wired Triton state report (0x42). Offsets are the packed
     * `TritonMTUNoQuat_t` layout: seq, buttons u32, triggers, sticks, pads,
     * pressures, then the IMU.
     */
    fun parseInput(report: ByteArray): InputState? {
        if (report.size < 46) return null
        if (report[0].toInt() and 0xFF != REPORT_STATE) return null
        val p = 1
        fun u8(offset: Int) = report[p + offset].toInt() and 0xFF
        fun s16(offset: Int) = (u8(offset) or (report[p + offset + 1].toInt() shl 8)).toShort().toInt()
        fun u32(offset: Int) =
            u8(offset) or (u8(offset + 1) shl 8) or (u8(offset + 2) shl 16) or (u8(offset + 3) shl 24)

        val buttons = u32(1)
        val dpad = (if (buttons and 0x2000 != 0) 0x01 else 0) or
            (if (buttons and 0x0800 != 0) 0x02 else 0) or
            (if (buttons and 0x0400 != 0) 0x04 else 0) or
            (if (buttons and 0x1000 != 0) 0x08 else 0)

        val gyroScale = 2000.0f / 32768.0f
        val accelScale = 2.0f * 9.80665f / 32768.0f
        val leftPressure = u8(21) or (u8(22) shl 8)
        val rightPressure = u8(27) or (u8(28) shl 8)
        return InputState(
            leftX = s16(9) / 32767.0f,
            leftY = -s16(11) / 32767.0f,
            rightX = s16(13) / 32767.0f,
            rightY = -s16(15) / 32767.0f,
            leftTrigger = (s16(5) / 32767.0f).coerceIn(0f, 1f),
            rightTrigger = (s16(7) / 32767.0f).coerceIn(0f, 1f),
            dpad = dpad,
            a = buttons and 0x00000001 != 0,
            b = buttons and 0x00000002 != 0,
            x = buttons and 0x00000004 != 0,
            y = buttons and 0x00000008 != 0,
            qam = buttons and 0x00000010 != 0,
            back = buttons and 0x00004000 != 0,
            start = buttons and 0x00000040 != 0,
            guide = buttons and 0x00010000 != 0,
            leftShoulder = buttons and 0x00080000 != 0,
            rightShoulder = buttons and 0x00000200 != 0,
            leftStick = buttons and 0x00008000 != 0,
            rightStick = buttons and 0x00000020 != 0,
            leftPaddle1 = buttons and 0x00020000 != 0,
            rightPaddle1 = buttons and 0x00000080 != 0,
            leftPaddle2 = buttons and 0x00040000 != 0,
            rightPaddle2 = buttons and 0x00000100 != 0,
            leftTouchpadClick = buttons and 0x04000000 != 0,
            rightTouchpadClick = buttons and 0x00400000 != 0,
            leftTouch = Touch(
                active = buttons and 0x02000000 != 0,
                x = (s16(17) / 65536.0f + 0.5f).coerceIn(0f, 1f),
                y = (-s16(19) / 65536.0f + 0.5f).coerceIn(0f, 1f),
                pressure = (leftPressure / 32768.0f).coerceIn(0f, 1f),
            ),
            rightTouch = Touch(
                active = buttons and 0x00200000 != 0,
                x = (s16(23) / 65536.0f + 0.5f).coerceIn(0f, 1f),
                y = (-s16(25) / 65536.0f + 0.5f).coerceIn(0f, 1f),
                pressure = (rightPressure / 32768.0f).coerceIn(0f, 1f),
            ),
            gyroX = s16(39) * gyroScale,
            gyroY = s16(43) * gyroScale,
            gyroZ = -s16(41) * gyroScale,
            accelX = s16(33) * accelScale,
            accelY = s16(37) * accelScale,
            accelZ = -s16(35) * accelScale,
        )
    }

    /** Feature report payload (63 bytes, without report id): lizard mode off. */
    fun buildLizardOff(): ByteArray {
        val report = ByteArray(63)
        report[0] = 0x87.toByte() // ID_SET_SETTINGS_VALUES
        report[1] = 3             // one ControllerSetting (3 bytes)
        report[2] = 9             // SETTING_LIZARD_MODE
        report[3] = 0             // LIZARD_MODE_OFF
        report[4] = 0
        return report
    }

    /** 0x86 stream configuration. Disable first, then enable after a short delay. */
    fun buildPcmConfig(enable: Boolean): ByteArray = byteArrayOf(
        OUT_CONFIG.toByte(),
        if (enable) 0x02 else 0x01,
        TARGET_BOTH_GRIPS.toByte(),
        if (enable) MODE_8K_MULAW.toByte() else 0,
    )

    /** 64-byte 0x88 packet: 31 mu-law frames per channel, silence 0xFF. */
    fun encodePcmPacket(interleaved: ShortArray, frameCount: Int = FRAMES_PER_PACKET): ByteArray {
        val report = ByteArray(64)
        report[0] = OUT_PCM.toByte()
        report[1] = FRAMES_PER_PACKET.toByte()
        val frames = frameCount.coerceIn(0, FRAMES_PER_PACKET)
        for (index in 0 until frames) {
            report[2 + index] = muLaw(interleaved[index * 2].toInt())
            report[33 + index] = muLaw(interleaved[index * 2 + 1].toInt())
        }
        for (index in frames until FRAMES_PER_PACKET) {
            report[2 + index] = 0xFF.toByte()
            report[33 + index] = 0xFF.toByte()
        }
        return report
    }

    /** 0x80 rumble report: type 0 (simple), speed per side. */
    fun encodeRumble(left: Int, right: Int): ByteArray {
        val report = ByteArray(10)
        report[0] = OUT_RUMBLE.toByte()
        report[1] = 0
        report[2] = 0
        report[3] = 0
        put16(report, 4, left)
        report[6] = 0
        put16(report, 7, right)
        report[9] = 0
        return report
    }

    /** Standard G.711 mu-law encode; silence is 0xFF. */
    fun muLaw(sample: Int): Byte {
        var s = sample
        if (s < -32767) s = -32767
        if (s > 32767) s = 32767
        val sign = if (s < 0) 0x80 else 0
        if (s < 0) s = -s
        if (s > 32635) s = 32635
        s += 0x84
        var exponent = 7
        var mask = 0x4000
        while (exponent > 0 && (s and mask) == 0) {
            exponent--
            mask = mask shr 1
        }
        val mantissa = (s shr (exponent + 3)) and 0x0F
        return (sign or (exponent shl 4) or mantissa).inv().toByte()
    }

    private fun put16(report: ByteArray, offset: Int, value: Int) {
        val v = value.coerceIn(0, 65535)
        report[offset] = (v and 0xFF).toByte()
        report[offset + 1] = ((v shr 8) and 0xFF).toByte()
    }
}
