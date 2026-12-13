package com.zyz4.gkme.input.apex

import com.zyz4.gkme.input.apex.Apex6Protocol.MotorSubframe
import kotlin.math.PI
import kotlin.math.sin

/**
 * Turns a 48 kHz four-channel haptic frame (ch2 = left coil, ch3 = right coil)
 * into the APEX 6 Pro's 1 kHz, three-channel realtime stream.
 *
 * The engine is transport free: [nextBlock] produces eight 1 ms samples and the
 * USB writer paces them. This keeps the DSP and the queue behaviour unit-testable
 * without a controller.
 */
class Apex6VoiceEngine(
    private val outputRateHz: Int = 1_000,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {

    companion object {
        const val INPUT_RATE_HZ = 48_000
        const val CHANNELS = 4
        const val BYTES_PER_SAMPLE = 2
        const val FRAME_BYTES = CHANNELS * BYTES_PER_SAMPLE
        const val HAND_BACK_AFTER_QUIET_MS = 3_000L
        /** Rumble carriers used when a grip has no PCM of its own. */
        const val LOW_CARRIER_HZ = 65.0
        const val HIGH_CARRIER_HZ = 150.0
    }

    private val leftDecimator = ButterworthDecimator(INPUT_RATE_HZ, outputRateHz)
    private val rightDecimator = ButterworthDecimator(INPUT_RATE_HZ, outputRateHz)
    // Three 8 ms reports of slack, matching PadForge's PCM queue; older samples are
    // dropped rather than played late.
    private val leftRing = ShortRing(64)
    private val rightRing = ShortRing(64)

    private val triggerLeft = Apex6TriggerRenderer(outputRateHz)
    private val triggerRight = Apex6TriggerRenderer(outputRateHz)
    @Volatile
    private var triggerPositionLeft = 0

    @Volatile
    private var triggerPositionRight = 0

    @Volatile
    private var rumbleLeft = 0

    @Volatile
    private var rumbleRight = 0

    private var carrierPhaseLeft = 0.0
    private var carrierPhaseRight = 0.0

    @Volatile
    private var lastActivityMs = 0L

    /** Queues a controller audio frame (interleaved 4ch/48k S16LE) for the grips. */
    fun submitPcm4ch48k(frame: ByteArray) {
        if (frame.isEmpty() || frame.size % FRAME_BYTES != 0) return
        val frames = frame.size / FRAME_BYTES
        val left = ShortArray(frames)
        val right = ShortArray(frames)
        for (index in 0 until frames) {
            val at = index * FRAME_BYTES
            left[index] = readShortLe(frame, at + 4)
            right[index] = readShortLe(frame, at + 6)
        }
        val decimatedLeft = leftDecimator.process(left)
        val decimatedRight = rightDecimator.process(right)
        leftRing.push(decimatedLeft)
        rightRing.push(decimatedRight)
        touch()
    }

    fun setRumble(left: Int, right: Int) {
        rumbleLeft = left.coerceIn(0, 255)
        rumbleRight = right.coerceIn(0, 255)
        if (rumbleLeft != 0 || rumbleRight != 0) touch()
    }

    fun setTriggerEffect(side: Int, raw: ByteArray?) {
        if (side == 0) triggerLeft.setEffect(raw) else triggerRight.setEffect(raw)
        if (raw != null && raw.any { it.toInt() != 0 }) touch()
    }

    fun setTriggerPosition(side: Int, position: Int) {
        if (side == 0) triggerPositionLeft = position.coerceIn(0, 255)
        else triggerPositionRight = position.coerceIn(0, 255)
    }

    /** True while the stream still has something to play. */
    fun needsStream(now: Long = nowMs()): Boolean =
        now - lastActivityMs < HAND_BACK_AFTER_QUIET_MS ||
            leftRing.isNotEmpty || rightRing.isNotEmpty ||
            rumbleLeft != 0 || rumbleRight != 0 ||
            triggerLeft.active || triggerRight.active

    fun nextBlock(): Array<MotorSubframe> {
        val triggerLeftSamples = IntArray(Apex6Protocol.SAMPLES_PER_REPORT)
        val triggerRightSamples = IntArray(Apex6Protocol.SAMPLES_PER_REPORT)
        triggerLeft.render(triggerPositionLeft, triggerLeftSamples)
        triggerRight.render(triggerPositionRight, triggerRightSamples)

        return Array(Apex6Protocol.SAMPLES_PER_REPORT) { index ->
            val gripLeft = leftRing.pop()?.toInt() ?: nextCarrier(
                phase = carrierPhaseLeft,
                frequency = LOW_CARRIER_HZ,
                amplitude = rumbleLeft,
            ).also { carrierPhaseLeft = it.second }.first
            val gripRight = rightRing.pop()?.toInt() ?: nextCarrier(
                phase = carrierPhaseRight,
                frequency = HIGH_CARRIER_HZ,
                amplitude = rumbleRight,
            ).also { carrierPhaseRight = it.second }.first
            // The pad drives both trigger coils from one column. When both effects are
            // active, blend them (average) instead of summing into the clamp; the
            // firmware itself mixes the two triggers.
            val leftSample = triggerLeftSamples[index]
            val rightSample = triggerRightSamples[index]
            val trigger = when {
                leftSample == 0 -> rightSample
                rightSample == 0 -> leftSample
                else -> (leftSample + rightSample) / 2
            }.coerceIn(-127, 127)
            MotorSubframe(
                trigger = trigger,
                leftGrip = gripLeft,
                rightGrip = gripRight,
            )
        }
    }

    fun reset() {
        leftDecimator.reset()
        rightDecimator.reset()
        leftRing.clear()
        rightRing.clear()
        triggerLeft.clear()
        triggerRight.clear()
        triggerPositionLeft = 0
        triggerPositionRight = 0
        rumbleLeft = 0
        rumbleRight = 0
        carrierPhaseLeft = 0.0
        carrierPhaseRight = 0.0
        lastActivityMs = 0L
    }

    private fun touch() {
        lastActivityMs = nowMs()
    }

    /** Returns the sample and the advanced phase. */
    private fun nextCarrier(phase: Double, frequency: Double, amplitude: Int): Pair<Int, Double> {
        if (amplitude <= 0) return 0 to phase
        val peak = amplitude * 127 / 255
        val value = (sin(2.0 * PI * phase) * peak).toInt()
        var next = phase + frequency / outputRateHz
        if (next >= 1.0) next -= 1.0
        return value to next
    }

    private fun readShortLe(bytes: ByteArray, offset: Int): Short =
        ((bytes[offset].toInt() and 0xFF) or (bytes[offset + 1].toInt() shl 8)).toShort()

    private class ShortRing(capacity: Int) {
        private val data = ShortArray(capacity)
        private var head = 0
        private var size = 0

        val isNotEmpty: Boolean
            @Synchronized get() = size > 0

        @Synchronized
        fun push(values: ShortArray) {
            for (value in values) {
                if (size == data.size) {
                    // Drop the oldest sample rather than stall the stream.
                    head = (head + 1) % data.size
                    size--
                }
                data[(head + size) % data.size] = value
                size++
            }
        }

        @Synchronized
        fun pop(): Short? {
            if (size == 0) return null
            val value = data[head]
            head = (head + 1) % data.size
            size--
            return value
        }

        @Synchronized
        fun clear() {
            head = 0
            size = 0
        }
    }
}
