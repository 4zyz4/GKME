package com.zyz4.gkme.input.apex

import com.zyz4.gkme.input.AdaptiveTriggerEffect
import kotlin.math.PI
import kotlin.math.sin

/**
 * Renders a DualSense 11-byte trigger effect onto an APEX 6 Pro trigger voice coil.
 *
 * The APEX 6 Pro triggers cannot push back: they only vibrate. Each effect is
 * therefore reduced to a vibration whose amplitude follows the effect's own
 * position curve ([AdaptiveTriggerEffect.amplitudeFor]) and whose carrier follows
 * the effect's native frequency. Resistance effects (Feedback/Weapon) vibrate only
 * while the trigger is being pressed deeper, which reads as a notch under the
 * finger.
 *
 * This is a deliberately smaller port of ApexSenseBridge's trigger rendering; the
 * wire effect decoding is shared with GKME's existing adaptive-trigger parser.
 */
class Apex6TriggerRenderer(private val sampleRateHz: Int = 1_000) {

    private var effect: AdaptiveTriggerEffect = AdaptiveTriggerEffect.parse(null)
    private var phase = 0.0
    private var lastPosition = 0
    private var burstSamples = 0

    val active: Boolean
        @Synchronized get() = effect.active || burstSamples > 0

    @Synchronized
    fun setEffect(raw: ByteArray?) {
        effect = AdaptiveTriggerEffect.parse(raw)
        phase = 0.0
        burstSamples = 0
    }

    @Synchronized
    fun clear() {
        effect = AdaptiveTriggerEffect.parse(null)
        phase = 0.0
        burstSamples = 0
        lastPosition = 0
    }

    /** Fills [out] with one block of signed samples (-127..127). */
    @Synchronized
    fun render(position: Int, out: IntArray) {
        val p = position.coerceIn(0, 255)
        var amplitude = effect.amplitudeFor(p)

        if (effect.risingOnly) {
            if (p > lastPosition && amplitude > 0) {
                // A short ratchet per movement, long enough to feel on a 1 kHz coil.
                burstSamples = (sampleRateHz * 24 / 1_000).coerceAtLeast(8)
            } else if (burstSamples > 0) {
                burstSamples -= out.size
                if (burstSamples <= 0) {
                    burstSamples = 0
                    amplitude = 0
                }
            } else {
                amplitude = 0
            }
        }

        // Bow is a draw: the vibration grows towards the end of the travel.
        if (amplitude > 0 && effect.type == BOW) {
            amplitude = amplitude * p / 255
        }

        val frequency = if (effect.frequencyHz > 0.0) effect.frequencyHz else DEFAULT_CARRIER_HZ
        val step = frequency / sampleRateHz
        val peak = amplitude.coerceIn(0, 255) * 127 / 255
        for (index in out.indices) {
            out[index] = if (peak == 0) {
                0
            } else {
                (sin(2.0 * PI * phase) * peak).toInt()
            }
            phase += step
            if (phase >= 1.0) phase -= 1.0
        }
        lastPosition = p
    }

    companion object {
        /** A comfortable carrier for effects that carry no frequency of their own. */
        const val DEFAULT_CARRIER_HZ = 170.0
        private const val BOW = 0x22
    }
}
