package com.zyz4.gkme.input.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SInputProtocolTest {

    @Test
    fun recognizesTheIdsSdlOpens() {
        assertTrue(SInputProtocol.isSInput(0x2E8A, 0x10C6))
        assertTrue(SInputProtocol.isSInput(0x2E8A, 0x10DF))
        assertTrue(SInputProtocol.isSInput(0x38D2, 0x1014))
        assertFalse(SInputProtocol.isSInput(0x2E8A, 0x9999))
        assertFalse(SInputProtocol.isSInput(0x054C, 0x0CE6))
    }

    @Test
    fun parsesTheFeaturesReply() {
        val reply = ByteArray(SInputProtocol.INPUT_REPORT_SIZE)
        reply[0] = SInputProtocol.REPORT_ID_INPUT_CMD.toByte()
        reply[1] = SInputProtocol.CMD_FEATURES.toByte()
        val p = 2
        reply[p] = 0x01
        reply[p + 1] = 0x00 // protocol 1
        reply[p + 2] = 0xFF.toByte() // all feature bits
        reply[p + 3] = 0x03 // touchpad + rgb
        reply[p + 4] = 0x01 // gamepad type
        reply[p + 5] = 0x00
        reply[p + 6] = 0xE8.toByte()
        reply[p + 7] = 0x03 // 1000 us
        reply[p + 8] = 0x08
        reply[p + 9] = 0x00 // 8 g
        reply[p + 10] = 0xD0.toByte()
        reply[p + 11] = 0x07 // 2000 dps
        reply[p + 12] = 0xFF.toByte()
        reply[p + 13] = 0xFF.toByte()
        reply[p + 14] = 0xFF.toByte()
        reply[p + 15] = 0xFF.toByte()
        reply[p + 16] = 1
        reply[p + 17] = 1

        val features = SInputProtocol.parseFeatures(reply)
        assertNotNull(features)
        features!!
        assertEquals(1, features.protocolVersion)
        assertTrue(features.rumble)
        assertTrue(features.gyroscope)
        assertTrue(features.leftStick)
        assertTrue(features.rightTrigger)
        assertTrue(features.touchpad)
        assertEquals(1_000, features.pollingUs)
        assertEquals(8, features.accelRangeG)
        assertEquals(2_000, features.gyroRangeDps)
    }

    @Test
    fun parsesButtonsSticksTriggersAndImu() {
        val report = ByteArray(SInputProtocol.INPUT_REPORT_SIZE)
        report[0] = SInputProtocol.REPORT_ID_JOYSTICK_INPUT.toByte()
        report[3] = 0x7F.toByte() // B, A, Y, X, dpad up+down+left
        report[4] = 0x45.toByte() // left stick, left bumper, left paddle1
        report[5] = 0x05.toByte() // start + guide
        putS16(report, 7, 16383)
        putS16(report, 9, -16383)
        putS16(report, 11, 0)
        putS16(report, 13, 32767)
        putU16(report, 15, 65535)
        putU16(report, 17, 0)
        putS16(report, 23, 4096)
        putS16(report, 25, 0)
        putS16(report, 27, -4096)
        putS16(report, 29, 1000)
        putS16(report, 31, 0)
        putS16(report, 33, -1000)
        putS16(report, 35, 16384)
        putS16(report, 37, 0)
        putU16(report, 39, 20000)
        putU16(report, 45, 0)

        val features = SInputProtocol.defaultFeatures().copy(touchpad = true)
        val state = SInputProtocol.parseInput(report, features)
        assertNotNull(state)
        state!!
        assertEquals(0.5f, state.leftX, 0.001f)
        assertEquals(-0.5f, state.leftY, 0.001f)
        assertEquals(1f, state.leftTrigger, 0.001f)
        assertEquals(0f, state.rightTrigger, 0.001f)
        assertEquals(0x07, state.dpad)
        assertTrue(state.b)
        assertTrue(state.y)
        assertTrue(state.x)
        assertTrue(state.leftStick)
        assertTrue(state.leftShoulder)
        assertTrue(state.leftPaddle1)
        assertTrue(state.start)
        assertTrue(state.guide)
        assertTrue(state.accelX < 0f)
        assertTrue(state.accelZ > 0f)
        assertTrue(state.touch1.active)
        assertEquals(0.75f, state.touch1.x, 0.01f)
        assertEquals(0.5f, state.touch1.y, 0.01f)
    }

    @Test
    fun encodesTheTypeOneHapticsFrame() {
        val frame = SInputProtocol.encodeHaptics(
            200, 65535, 80, 1234, 300, 30000, 90, 0,
        )
        assertEquals(SInputProtocol.COMMAND_REPORT_SIZE, frame.size)
        assertEquals(0x03, frame[0].toInt())
        assertEquals(0x01, frame[1].toInt())
        assertEquals(0x01, frame[2].toInt())
        assertEquals(200, u16(frame, 3))
        assertEquals(65535, u16(frame, 5))
        assertEquals(80, u16(frame, 7))
        assertEquals(1234, u16(frame, 9))
        assertEquals(300, u16(frame, 11))
        assertEquals(30000, u16(frame, 13))
        assertEquals(90, u16(frame, 15))
        assertEquals(0, u16(frame, 17))
    }

    @Test
    fun encodesTypeTwoAndLedCommands() {
        val rumble = SInputProtocol.encodeRumble(12, 34)
        assertEquals(0x02, rumble[2].toInt())
        assertEquals(12, rumble[3].toInt())
        assertEquals(34, rumble[5].toInt())

        val led = SInputProtocol.encodePlayerLed(3)
        assertEquals(0x03, led[1].toInt())
        assertEquals(3, led[2].toInt())
    }

    private fun u16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun putU16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun putS16(bytes: ByteArray, offset: Int, value: Int) = putU16(bytes, offset, value and 0xFFFF)
}
