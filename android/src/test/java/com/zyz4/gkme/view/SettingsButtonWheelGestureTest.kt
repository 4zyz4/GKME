package com.zyz4.gkme.view

import com.zyz4.gkme.model.SettingsButtonDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class SettingsButtonWheelGestureTest {

    @Test
    fun fingerInsideWheel_keepsCenterAndResolvesDirection() {
        val gesture = SettingsButtonWheelGesture(radius = 100f, threshold = 10f)
        gesture.reset(centerX = 500f, centerY = 500f, fingerX = 520f, fingerY = 500f, fourWay = true)

        assertEquals(SettingsButtonDirection.RIGHT, gesture.direction)
        assertEquals(500f, gesture.centerX, 0.001f)
        assertEquals(500f, gesture.centerY, 0.001f)
    }

    @Test
    fun fingerInsideCenterDeadZone_returnsNullDirection() {
        val gesture = SettingsButtonWheelGesture(radius = 100f, threshold = 10f)
        gesture.reset(centerX = 500f, centerY = 500f, fingerX = 505f, fingerY = 500f, fourWay = true)

        assertNull(gesture.direction)
    }

    @Test
    fun fingerOutsideWheel_movesCenterToKeepFingerOnWheelEdge() {
        val gesture = SettingsButtonWheelGesture(radius = 100f, threshold = 10f)
        gesture.reset(centerX = 500f, centerY = 500f, fingerX = 800f, fingerY = 500f, fourWay = true)

        assertEquals(SettingsButtonDirection.RIGHT, gesture.direction)
        assertEquals(700f, gesture.centerX, 0.001f)
        assertEquals(500f, gesture.centerY, 0.001f)
        assertTrue(hypot(gesture.fingerX - gesture.centerX, gesture.fingerY - gesture.centerY) <= 100f + 0.001f)

        // 继续向斜下方滑动时中心继续跟随，方向随之改变。
        val next = gesture.update(fingerX = 800f, fingerY = 650f, fourWay = false)
        assertEquals(SettingsButtonDirection.DOWN_RIGHT, next)
        val distance = hypot(gesture.fingerX - gesture.centerX, gesture.fingerY - gesture.centerY)
        assertEquals(100f, distance, 0.001f)
    }

    @Test
    fun cornerButton_canReachAllDirectionsBySlidingAlongScreenEdge() {
        val width = 1080f
        val height = 1920f
        val gesture = SettingsButtonWheelGesture(radius = 300f, threshold = 20f)
        // 设置按钮位于屏幕左上角：手指从角落开始。
        gesture.reset(
            centerX = width / 2f,
            centerY = height / 2f,
            fingerX = 10f,
            fingerY = 10f,
            fourWay = false,
        )
        assertEquals(SettingsButtonDirection.UP_LEFT, gesture.direction)

        val seen = mutableSetOf<SettingsButtonDirection>()
        gesture.direction?.let { seen += it }
        // 沿屏幕四边滑动，轮盘中心应持续跟随并让手指留在轮盘内。
        fun slideTo(x: Float, y: Float) {
            val direction = gesture.update(x, y, fourWay = false)
            if (direction != null) seen += direction
            val distance = hypot(gesture.fingerX - gesture.centerX, gesture.fingerY - gesture.centerY)
            assertTrue("finger should stay inside wheel, distance=$distance", distance <= 300f + 0.01f)
        }
        var x = 10f
        while (x <= width) {
            slideTo(x, 10f)
            x += 10f
        }
        var y = 10f
        while (y <= height) {
            slideTo(width - 10f, y)
            y += 10f
        }
        x = width - 10f
        while (x >= 0f) {
            slideTo(x, height - 10f)
            x -= 10f
        }
        y = height - 10f
        while (y >= 0f) {
            slideTo(10f, y)
            y -= 10f
        }

        assertEquals(SettingsButtonDirection.entries.toSet(), seen)
    }

    @Test
    fun fourWayMode_filtersDiagonalDirections() {
        val gesture = SettingsButtonWheelGesture(radius = 100f, threshold = 10f)
        gesture.reset(centerX = 500f, centerY = 500f, fingerX = 560f, fingerY = 440f, fourWay = true)

        val direction = gesture.direction
        assertTrue(direction != null && !direction.diagonal)
    }
}
