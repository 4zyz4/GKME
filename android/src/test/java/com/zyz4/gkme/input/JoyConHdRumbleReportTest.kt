package com.zyz4.gkme.input

import com.zyz4.gkme.input.usb.HdRumbleCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class JoyConHdRumbleReportTest {
    @Test
    fun neutralReportCarriesNoSubcommandAndNeutralRumble() {
        val expected = byteArrayOf(
            0x01, 0x03,
            0x00, 0x01, 0x40, 0x40,
            0x00, 0x01, 0x40, 0x40,
        ).copyOf(49)
        assertArrayEquals(expected, joyConNeutralRumbleReport(0x13))
    }

    @Test
    fun hdRumbleReportEncodesBothClassicSides() {
        val left = ByteArray(4).also {
            HdRumbleCodec.writeClassicSide(it, 0, 160.0, 0.5, 80.0, 0.5)
        }
        val right = ByteArray(4).also {
            HdRumbleCodec.writeClassicSide(it, 0, 240.0, 0.25, 120.0, 0.25)
        }
        val expected = ByteArray(49).apply {
            this[0] = 0x01
            this[1] = 0x05
            left.copyInto(this, 2)
            right.copyInto(this, 6)
        }
        val actual = joyConHdRumbleReport(
            0x15,
            leftHighFreq = 160f, leftHighAmp = 0.5f,
            leftLowFreq = 80f, leftLowAmp = 0.5f,
            rightHighFreq = 240f, rightHighAmp = 0.25f,
            rightLowFreq = 120f, rightLowAmp = 0.25f,
        )
        assertArrayEquals(expected, actual)
    }

    @Test
    fun silentSideStaysNeutral() {
        assertArrayEquals(
            JOY_CON_NEUTRAL_RUMBLE,
            joyConRumbleSide(160f, 0f, 80f, 0.1f),
        )
    }

    @Test
    fun enableVibrationReportUsesSubcommand0x48() {
        val expected = byteArrayOf(
            0x01, 0x01,
            0x00, 0x01, 0x40, 0x40,
            0x00, 0x01, 0x40, 0x40,
            0x48, 0x01,
        ).copyOf(49)
        assertArrayEquals(expected, joyConEnableVibrationReport(0x11))
    }
}
