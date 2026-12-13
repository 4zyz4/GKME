package com.zyz4.gkme.input.apex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class ButterworthDecimatorTest {

    @Test
    fun outputLength_tracksTheInputWithDecimation() {
        val decimator = ButterworthDecimator(48_000, 1_000)
        val input = ShortArray(480)
        assertEquals(10, decimator.process(input).size)
    }

    @Test
    fun preservesPitchBelowTheCutoff() {
        val frequency = 100.0
        val input = sine(frequency, 48_000, 4_800)
        val output = ButterworthDecimator(48_000, 1_000).process(input)
        val rms = rms(output.copyOfRange(output.size / 2, output.size))
        val expected = 127.0 / sqrt(2.0)
        assertTrue("100 Hz survived (rms=$rms, expected=$expected)", rms > expected * 0.75)
    }

    @Test
    fun rejectsContentAboveTheOutputNyquist() {
        val input = sine(5_000.0, 48_000, 4_800)
        val output = ButterworthDecimator(48_000, 1_000).process(input)
        val rms = rms(output.copyOfRange(output.size / 2, output.size))
        assertTrue("5 kHz was folded into the coil (rms=$rms)", rms < 4.0)
    }

    private fun sine(hz: Double, rate: Int, count: Int): ShortArray =
        ShortArray(count) { index ->
            (sin(2.0 * PI * hz * index / rate) * 127.0).toInt().toShort()
        }

    private fun rms(values: ShortArray): Double {
        if (values.isEmpty()) return 0.0
        var sum = 0.0
        for (value in values) sum += value.toDouble() * value.toDouble()
        return sqrt(sum / values.size)
    }
}
