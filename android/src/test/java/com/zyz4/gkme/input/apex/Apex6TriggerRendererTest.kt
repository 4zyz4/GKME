package com.zyz4.gkme.input.apex

import com.zyz4.gkme.input.AdaptiveTriggerEffect
import org.junit.Assert.assertTrue
import org.junit.Test

class Apex6TriggerRendererTest {

    @Test
    fun offEffectRendersSilence() {
        val renderer = Apex6TriggerRenderer()
        val out = IntArray(Apex6Protocol.SAMPLES_PER_REPORT)
        renderer.render(255, out)
        assertTrue(out.all { it == 0 })
    }

    @Test
    fun vibrationEffectOnlyVibratesInsideItsZone() {
        val renderer = Apex6TriggerRenderer()
        renderer.setEffect(AdaptiveTriggerEffect.vibrationPacket(255, 40))

        val atZero = IntArray(Apex6Protocol.SAMPLES_PER_REPORT)
        renderer.render(0, atZero)
        assertTrue("a released trigger must be silent", atZero.all { it == 0 })

        val pressed = IntArray(Apex6Protocol.SAMPLES_PER_REPORT)
        renderer.render(128, pressed)
        assertTrue(pressed.any { it != 0 })
        assertTrue(pressed.all { it in -127..127 })
    }

    @Test
    fun resistanceEffectRatchetStopsWhenTheTriggerStopsMoving() {
        val renderer = Apex6TriggerRenderer()
        // Simple Feedback: force starts at position 0 and applies from the first press.
        val effect = ByteArray(11)
        effect[0] = 0x01.toByte()
        effect[1] = 0
        effect[2] = 255.toByte()
        renderer.setEffect(effect)

        val rising = IntArray(Apex6Protocol.SAMPLES_PER_REPORT)
        renderer.render(60, rising)
        assertTrue("a rising trigger should ratchet", rising.any { it != 0 })

        var stillBuzzing = false
        repeat(8) { index ->
            val held = IntArray(Apex6Protocol.SAMPLES_PER_REPORT)
            renderer.render(60, held)
            if (index >= 4 && held.any { it != 0 }) stillBuzzing = true
        }
        assertTrue("a held trigger must stop buzzing", !stillBuzzing)
    }
}
