package com.zyz4.gkme.input.apex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Apex6InputTest {

    @Test
    fun parsesSticksTriggersButtonsAndDpad() {
        val report = report()
        writeS16(report, 3, 16383)   // leftX = 0.5
        writeS16(report, 5, -16383)  // leftY = +0.5 after inversion
        writeS16(report, 7, 0)
        writeS16(report, 9, 32767)   // rightY = -1 after inversion
        report[15] = 255.toByte()    // left trigger
        report[16] = 0               // right trigger
        report[11] = (0x03 or 0x10).toByte() // dpad right+up, A
        report[12] = (0x01 or 0x08).toByte() // Y, RB
        report[13] = 0x44.toByte()   // M1 + left extra
        report[14] = 0x08              // guide

        val state = Apex6Protocol.parseInputReport(report)
        assertNotNull(state)
        state!!
        assertEquals(0.5f, state.leftX, 0.001f)
        assertEquals(0.5f, state.leftY, 0.001f)
        assertEquals(0f, state.rightX, 0.001f)
        assertEquals(-1f, state.rightY, 0.001f)
        assertEquals(1f, state.leftTrigger, 0.001f)
        assertEquals(0f, state.rightTrigger, 0.001f)
        assertEquals(0x03, state.dpad)
        assertTrue(state.a)
        assertFalse(state.b)
        assertTrue(state.y)
        assertTrue(state.rightShoulder)
        assertTrue(state.m1)
        assertTrue(state.leftExtra)
        assertTrue(state.guide)
    }

    @Test
    fun acceptsAReportWithALeadingReportId() {
        val frame = report()
        val report = ByteArray(frame.size + 1)
        frame.copyInto(report, 1)
        report[0] = 0
        assertNotNull(Apex6Protocol.parseInputReport(report))
    }

    @Test
    fun rejectsOtherCommands() {
        val report = report()
        report[2] = 0x01
        assertEquals(null, Apex6Protocol.parseInputReport(report))
    }

    @Test
    fun acquireCommandMatchesSdlPayload() {
        val acquire = Apex6Protocol.buildAcquire()
        assertEquals(Apex6Protocol.CMD_ACQUIRE, acquire[3].toInt() and 0xFF)
        assertEquals(25, acquire[4].toInt() and 0xFF)
        assertEquals(0x01, acquire[5].toInt() and 0xFF)
        assertEquals('S'.code, acquire[6].toInt() and 0xFF)
        assertEquals('D'.code, acquire[7].toInt() and 0xFF)
        assertEquals('L'.code, acquire[8].toInt() and 0xFF)
        assertEquals(Apex6Protocol.checksum(acquire), acquire[32].toInt() and 0xFF)
    }

    private fun report(): ByteArray {
        val report = ByteArray(Apex6Protocol.FRAME_SIZE)
        report[0] = 0x5A
        report[1] = 0xA5.toByte()
        report[2] = Apex6Protocol.CMD_INPUT.toByte()
        return report
    }

    private fun writeS16(report: ByteArray, offset: Int, value: Int) {
        report[offset] = (value and 0xFF).toByte()
        report[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }
}
