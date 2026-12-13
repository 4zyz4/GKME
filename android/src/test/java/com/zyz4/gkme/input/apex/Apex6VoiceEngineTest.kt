package com.zyz4.gkme.input.apex

import com.zyz4.gkme.input.AdaptiveTriggerEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class Apex6VoiceEngineTest {

    @Test
    fun rumbleDrivesTheGripCarriersWithoutPcm() {
        val engine = Apex6VoiceEngine(nowMs = { 1_000L })
        engine.setRumble(255, 0)
        assertTrue(engine.needsStream(1_000L))

        val block = engine.nextBlock()
        assertTrue(block.any { it.leftGrip != 0 })
        assertTrue(block.all { it.rightGrip == 0 })
        assertEquals(Apex6Protocol.SAMPLES_PER_REPORT, block.size)
    }

    @Test
    fun pcmOnChannelsTwoAndThreeReachesTheGrips() {
        val engine = Apex6VoiceEngine(nowMs = { 1_000L })
        engine.submitPcm4ch48k(fourChannelFrame(100.0, leftAmplitude = 127, rightAmplitude = 0))
        assertTrue(engine.needsStream(1_000L))

        // The decimator output accumulates in the grip ring; the first block may still
        // be inside the filter's start-up transient.
        var leftPeak = 0
        var rightPeak = 0
        repeat(8) {
            val block = engine.nextBlock()
            leftPeak = maxOf(leftPeak, block.maxOf { kotlin.math.abs(it.leftGrip) })
            rightPeak = maxOf(rightPeak, block.maxOf { kotlin.math.abs(it.rightGrip) })
        }
        assertTrue("left coil stayed silent", leftPeak > 20)
        assertEquals("right coil must stay silent", 0, rightPeak)
    }

    @Test
    fun triggerEffectRendersOnTheTriggerColumn() {
        val engine = Apex6VoiceEngine(nowMs = { 1_000L })
        engine.setTriggerPosition(0, 128)
        engine.setTriggerEffect(0, AdaptiveTriggerEffect.vibrationPacket(255, 40))

        val block = engine.nextBlock()
        assertTrue(block.any { it.trigger != 0 })
    }

    @Test
    fun streamStopsAfterThreeQuietSeconds() {
        var now = 0L
        val engine = Apex6VoiceEngine(nowMs = { now })
        assertFalse(engine.needsStream(4_000L))

        now = 3_000L
        engine.setRumble(10, 10)
        assertTrue(engine.needsStream(3_000L))

        now = 5_000L
        engine.setRumble(0, 0)
        assertTrue(engine.needsStream(5_000L))
        assertFalse(engine.needsStream(8_000L))
    }

    private fun fourChannelFrame(
        hz: Double,
        leftAmplitude: Int,
        rightAmplitude: Int,
    ): ByteArray {
        val frames = 480
        val bytes = ByteArray(frames * Apex6VoiceEngine.FRAME_BYTES)
        for (index in 0 until frames) {
            val left = (sin(2.0 * PI * hz * index / 48_000) * leftAmplitude).toInt()
            val right = (sin(2.0 * PI * hz * index / 48_000) * rightAmplitude).toInt()
            writeShort(bytes, index * Apex6VoiceEngine.FRAME_BYTES + 4, left)
            writeShort(bytes, index * Apex6VoiceEngine.FRAME_BYTES + 6, right)
        }
        return bytes
    }

    private fun writeShort(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }
}
