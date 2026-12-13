package com.zyz4.gkme.input.apex

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Band-limited 48 kHz -> 1/2 kHz decimator for the APEX 6 voice coils.
 *
 * A voice-coil actuator plays a 1 kHz (or 2 kHz) stream. Feeding it a linearly
 * decimated 48 kHz signal folds everything above Nyquist back into the audible
 * band, which is heard as a dull, buzzing tone. This class applies a fourth-order
 * Butterworth low-pass (two cascaded RBJ biquads) before taking every Nth sample.
 *
 * The filter design is the standard RBJ cookbook form with the fourth-order Q
 * split 0.5411961 / 1.3065630; no third-party code is copied.
 */
class ButterworthDecimator(
    private val inputRate: Int = 48_000,
    private val outputRate: Int = 1_000,
    cutoffHz: Int = defaultCutoff(outputRate),
) {
    companion object {
        /** Keeps the passband below the output Nyquist with room for the transition band. */
        fun defaultCutoff(outputRate: Int): Int = (outputRate * 2 / 5).coerceIn(120, 900)
    }

    private val factor: Int
    private val cutoff = cutoffHz.coerceIn(40, inputRate / 2 - 1)
    private val stage1: Biquad
    private val stage2: Biquad
    private var phase = 0

    init {
        require(inputRate > 0 && outputRate > 0) { "sample rates must be positive" }
        require(inputRate % outputRate == 0) {
            "input rate $inputRate is not an integer multiple of $outputRate"
        }
        factor = inputRate / outputRate
        val q1 = 0.5411961
        val q2 = 1.3065630
        stage1 = Biquad(inputRate.toDouble(), cutoff.toDouble(), q1)
        stage2 = Biquad(inputRate.toDouble(), cutoff.toDouble(), q2)
    }

    fun reset() {
        stage1.reset()
        stage2.reset()
        phase = 0
    }

    /**
     * Filters [count] samples and returns every [factor]-th output. The caller keeps
     * one instance per channel so the filter state stays continuous across blocks.
     */
    fun process(input: ShortArray, count: Int = input.size): ShortArray {
        val n = count.coerceIn(0, input.size)
        val output = ShortArray((n + factor - 1) / factor)
        var written = 0
        for (index in 0 until n) {
            val filtered = stage2.process(stage1.process(input[index].toDouble()))
            if (phase == 0) {
                val rounded = Math.round(filtered).toInt().coerceIn(-32768, 32767)
                output[written++] = rounded.toShort()
            }
            phase++
            if (phase == factor) phase = 0
        }
        return if (written == output.size) output else output.copyOf(written)
    }

    private class Biquad(sampleRate: Double, cutoffHz: Double, q: Double) {
        private val b0: Double
        private val b1: Double
        private val b2: Double
        private val a1: Double
        private val a2: Double
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        init {
            val w0 = 2.0 * PI * cutoffHz / sampleRate
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = (1.0 - cosW0) / 2.0 / a0
            b1 = (1.0 - cosW0) / a0
            b2 = b0
            a1 = -2.0 * cosW0 / a0
            a2 = (1.0 - alpha) / a0
        }

        fun process(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            return y
        }

        fun reset() {
            x1 = 0.0
            x2 = 0.0
            y1 = 0.0
            y2 = 0.0
        }
    }
}
