package com.zyz4.gkme.input

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeLongPressStartDetectorTest {

    @Test
    fun shortPress_doesNotTrigger() = runBlocking {
        var triggers = 0
        val detector = HomeLongPressStartDetector(this, thresholdMs = 100) { triggers++ }

        detector.setPressed("virtual", true)
        delay(20)
        detector.setPressed("virtual", false)
        delay(150)

        assertEquals(0, triggers)
    }

    @Test
    fun longPress_triggersOnce() = runBlocking {
        var triggers = 0
        val detector = HomeLongPressStartDetector(this, thresholdMs = 100) { triggers++ }

        detector.setPressed("physical", true)
        delay(200)

        assertEquals(1, triggers)

        // 仍按着不应重复触发；松开后再按是新的按压周期。
        detector.setPressed("physical", true)
        delay(200)
        assertEquals(1, triggers)

        detector.setPressed("physical", false)
        detector.setPressed("physical", true)
        delay(200)
        assertEquals(2, triggers)
    }

    @Test
    fun releaseBeforeThreshold_cancels() = runBlocking {
        var triggers = 0
        val detector = HomeLongPressStartDetector(this, thresholdMs = 100) { triggers++ }

        detector.setPressed("physical", true)
        delay(50)
        detector.setPressed("physical", false)
        delay(150)

        assertEquals(0, triggers)
    }

    @Test
    fun releasingOneSource_keepsTimerWhileOtherStillHeld() = runBlocking {
        var triggers = 0
        val detector = HomeLongPressStartDetector(this, thresholdMs = 100) { triggers++ }

        detector.setPressed("physical", true)
        delay(30)
        detector.setPressed("virtual", true)
        delay(30)
        // 实体手柄先松开，屏幕按键仍按住：从首次按下起算应在阈值后触发。
        detector.setPressed("physical", false)
        delay(100)

        assertEquals(1, triggers)
    }

    @Test
    fun reset_cancelsPendingTrigger() = runBlocking {
        var triggers = 0
        val detector = HomeLongPressStartDetector(this, thresholdMs = 100) { triggers++ }

        detector.setPressed("physical", true)
        delay(30)
        detector.reset()
        delay(150)

        assertEquals(0, triggers)
    }
}
