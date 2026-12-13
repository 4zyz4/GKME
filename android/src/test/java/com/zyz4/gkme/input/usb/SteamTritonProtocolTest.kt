package com.zyz4.gkme.input.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamTritonProtocolTest {

    @Test
    fun recognizesWiredAndPuckIds() {
        assertTrue(SteamTritonProtocol.isProduct(0x28DE, 0x1302))
        assertTrue(SteamTritonProtocol.isProduct(0x28DE, 0x1304))
        assertTrue(SteamTritonProtocol.isProduct(0x28DE, 0x1305))
        assertFalse(SteamTritonProtocol.isProduct(0x28DE, 0x1102))
        assertFalse(SteamTritonProtocol.isProduct(0x054C, 0x0CE6))
    }

    @Test
    fun parsesTheWiredStateReport() {
        val report = ByteArray(64)
        report[0] = SteamTritonProtocol.REPORT_STATE.toByte()
        // buttons: A|B|dpad up|left touch active|left touch click
        val buttons = 0x00000001 or 0x00000002 or 0x00002000 or
            0x02000000 or 0x04000000
        putU32(report, 2, buttons)
        putS16(report, 6, 16383)  // left trigger ~0.5
        putS16(report, 8, 32767)  // right trigger 1
        putS16(report, 10, 16383) // leftX 0.5
        putS16(report, 12, -16383) // leftY +0.5 after inversion
        putS16(report, 14, 0)
        putS16(report, 16, 32767) // rightY -1
        putS16(report, 18, 16384) // left pad x = 0.75
        putS16(report, 20, 0)     // left pad y = 0.5
        putU16(report, 22, 20000) // left pressure
        putS16(report, 34, 4096)  // accelX
        putS16(report, 36, -4096) // accelY raw -> +Z after the axis swap
        putS16(report, 38, 0)     // accelZ raw -> Y
        putS16(report, 40, 1000)  // gyroX
        putS16(report, 42, 0)     // gyroY (raw) -> z
        putS16(report, 44, -1000) // gyroZ (raw) -> -y

        val state = SteamTritonProtocol.parseInput(report)
        assertNotNull(state)
        state!!
        assertEquals(0.5f, state.leftTrigger, 0.01f)
        assertEquals(1f, state.rightTrigger, 0.01f)
        assertEquals(0.5f, state.leftX, 0.01f)
        assertEquals(0.5f, state.leftY, 0.01f)
        assertEquals(-1f, state.rightY, 0.01f)
        assertEquals(0x01, state.dpad)
        assertTrue(state.a)
        assertTrue(state.b)
        assertTrue(state.leftTouch.active)
        assertTrue(state.leftTouchpadClick)
        assertEquals(0.75f, state.leftTouch.x, 0.01f)
        assertEquals(0.5f, state.leftTouch.y, 0.01f)
        assertTrue(state.accelX > 0f)
        assertTrue(state.accelZ > 0f)
    }

    @Test
    fun muLawKnownValues() {
        assertEquals(0xFF, SteamTritonProtocol.muLaw(0).toInt() and 0xFF)
        assertEquals(0x80, SteamTritonProtocol.muLaw(32767).toInt() and 0xFF)
        assertEquals(0x00, SteamTritonProtocol.muLaw(-32767).toInt() and 0xFF)
    }

    @Test
    fun pcmPacketCarries31MuLawFramesPerSide() {
        val samples = ShortArray(SteamTritonProtocol.FRAMES_PER_PACKET * 2) { 0 }
        samples[0] = 32767
        samples[1] = -32767
        val packet = SteamTritonProtocol.encodePcmPacket(samples)
        assertEquals(64, packet.size)
        assertEquals(0x88, packet[0].toInt() and 0xFF)
        assertEquals(31, packet[1].toInt())
        assertEquals(0x80, packet[2].toInt() and 0xFF)
        assertEquals(0x00, packet[33].toInt() and 0xFF)
        assertEquals(0xFF, packet[3].toInt() and 0xFF) // silence tail
    }

    @Test
    fun timingMatchesTheSdlTritonDriver() {
        assertEquals(3_875, SteamTritonProtocol.PACKET_PERIOD_US)
        assertEquals(258, 1_000_000 / SteamTritonProtocol.PACKET_PERIOD_US)
    }

    @Test
    fun configAndLizardOffBytes() {
        val disable = SteamTritonProtocol.buildPcmConfig(false)
        assertEquals(0x86, disable[0].toInt() and 0xFF)
        assertEquals(0x01, disable[1].toInt())
        assertEquals(0x02, disable[2].toInt())
        assertEquals(0x00, disable[3].toInt())

        val enable = SteamTritonProtocol.buildPcmConfig(true)
        assertEquals(0x02, enable[1].toInt())
        assertEquals(0x08, enable[3].toInt())

        val feature = SteamTritonProtocol.buildLizardOff()
        assertEquals(63, feature.size)
        assertEquals(0x87, feature[0].toInt() and 0xFF)
        assertEquals(3, feature[1].toInt())
        assertEquals(9, feature[2].toInt())
        assertEquals(0, feature[3].toInt())
    }

    private fun putU16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun putS16(bytes: ByteArray, offset: Int, value: Int) = putU16(bytes, offset, value and 0xFFFF)

    private fun putU32(bytes: ByteArray, offset: Int, value: Int) {
        putU16(bytes, offset, value and 0xFFFF)
        putU16(bytes, offset + 2, (value ushr 16) and 0xFFFF)
    }
}
