package com.zyz4.gkme.input.apex

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Apex6ProtocolTest {

    @Test
    fun getInfo_hasReportIdMagicCommandAndChecksum() {
        val report = Apex6Protocol.buildGetInfo()
        assertEquals(Apex6Protocol.REPORT_SIZE, report.size)
        assertEquals(0, report[0].toInt())
        assertEquals(0x5A, report[1].toInt() and 0xFF)
        assertEquals(0xA5, report[2].toInt() and 0xFF)
        assertEquals(Apex6Protocol.CMD_GET_INFO, report[3].toInt() and 0xFF)
        assertEquals(2, report[4].toInt() and 0xFF)
        // Empty payload: the checksum sums the command and length bytes.
        assertEquals(0x03, report[32].toInt() and 0xFF)
        assertEquals(0x03, Apex6Protocol.checksum(report))
    }

    @Test
    fun realtimeMotor_packsEightSamplesPerChannel() {
        val block = Array(Apex6Protocol.SAMPLES_PER_REPORT) { index ->
            Apex6Protocol.MotorSubframe(
                trigger = index,
                leftGrip = -index,
                rightGrip = 127 - index,
            )
        }
        val report = Apex6Protocol.buildRealtimeMotor(block, Apex6Protocol.TriggerRoute.BOTH)
        assertEquals(Apex6Protocol.CMD_REALTIME_MOTOR, report[3].toInt() and 0xFF)
        // Payload is 25 bytes: flags + 8 * 3.
        assertEquals(27, report[4].toInt() and 0xFF)
        // Flags: interpolate 0x80, both grips 0x18, trigger 0x04, route Both 0x02.
        assertEquals(0x9E, report[5].toInt() and 0xFF)
        for (index in 0 until Apex6Protocol.SAMPLES_PER_REPORT) {
            val at = 6 + index * 3
            assertEquals((block[index].trigger + 128) and 0xFF, report[at].toInt() and 0xFF)
            assertEquals((block[index].leftGrip + 128) and 0xFF, report[at + 1].toInt() and 0xFF)
            assertEquals((block[index].rightGrip + 128) and 0xFF, report[at + 2].toInt() and 0xFF)
        }
        assertEquals(Apex6Protocol.checksum(report), report[32].toInt() and 0xFF)
    }

    @Test
    fun motorEnable_matchesUpstreamFrames() {
        val enable = Apex6Protocol.buildMotorEnable()
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03, 0x00, 0x40), enable[0].copyOfRange(5, 10))
        assertArrayEquals(byteArrayOf(0x01, 0x12, 0x02, 0x40, 0x00), enable[1].copyOfRange(5, 10))

        val disable = Apex6Protocol.buildMotorDisable()
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x00), disable[0].copyOfRange(5, 8))
        assertArrayEquals(byteArrayOf(0x01, 0x12, 0x00), disable[1].copyOfRange(5, 8))
    }

    @Test
    fun realtimeMotor_matchesPadForgeGoldenReport() {
        // Golden bytes produced by PadForge's Apex6Command/Apex6Stream layout
        // (FlydigiApexProtocol.cs): report id 0, 5A A5, cmd 57, length 27,
        // flags 9E, eight (trigger, leftGrip, rightGrip) triples, checksum EC.
        val block = Array(Apex6Protocol.SAMPLES_PER_REPORT) { index ->
            Apex6Protocol.MotorSubframe(
                trigger = index,
                leftGrip = -index,
                rightGrip = 127 - index,
            )
        }
        val expected = byteArrayOf(
            0x00, 0x5A, 0xA5.toByte(), 0x57, 0x1B, 0x9E.toByte(),
            0x80.toByte(), 0x80.toByte(), 0xFF.toByte(),
            0x81.toByte(), 0x7F, 0xFE.toByte(),
            0x82.toByte(), 0x7E, 0xFD.toByte(),
            0x83.toByte(), 0x7D, 0xFC.toByte(),
            0x84.toByte(), 0x7C, 0xFB.toByte(),
            0x85.toByte(), 0x7B, 0xFA.toByte(),
            0x86.toByte(), 0x7A, 0xF9.toByte(),
            0x87.toByte(), 0x79, 0xF8.toByte(),
            0x00, 0x00, 0xEC.toByte(),
        )
        assertArrayEquals(expected, Apex6Protocol.buildRealtimeMotor(block))
    }

    @Test
    fun parseDeviceInfo_readsFeaturesBatteryAndFirmware() {
        val report = ByteArray(Apex6Protocol.REPORT_SIZE)
        report[0] = 0
        report[1] = 0x5A
        report[2] = 0xA5.toByte()
        report[3] = Apex6Protocol.CMD_GET_INFO.toByte()
        report[4] = 30
        // frame payload starts at report[6]
        report[6] = Apex6Protocol.DEVICE_TYPE_APEX6_PRO.toByte() // device type
        report[7] = 0x01 // connection mode
        report[12] = 0x25 // battery: level 5, charging 2
        // firmwareMain = 0x0906 at payload +10 -> report[16]
        report[16] = 0x09
        report[17] = 0x06
        report[30] = (Apex6Protocol.FEATURE_GRIP_HAPTIC or Apex6Protocol.FEATURE_TRIGGER_HAPTIC).toByte()
        report[32] = Apex6Protocol.checksum(report).toByte()

        val info = Apex6Protocol.parseDeviceInfo(report)
        assertNotNull(info)
        assertEquals(Apex6Protocol.DEVICE_TYPE_APEX6_PRO, info!!.deviceType)
        assertTrue(info.isApex6Pro)
        assertTrue(info.hasGripHaptics)
        assertTrue(info.hasTriggerHaptics)
        assertEquals(5, info.batteryLevel)
        assertEquals(2, info.chargingStatus)
        assertEquals(0x0906, info.firmwareMain)
    }

    @Test
    fun parseDeviceInfo_rejectsBrokenChecksum() {
        val report = Apex6Protocol.buildGetInfo()
        report[32] = (report[32] + 1).toByte()
        assertNull(Apex6Protocol.parseDeviceInfo(report))
    }
}
