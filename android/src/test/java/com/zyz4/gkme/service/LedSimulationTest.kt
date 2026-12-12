package com.zyz4.gkme.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedSimulationTest {

    @Test
    fun bluetoothUnpaired_takesPrecedenceOverBatteryAndConnection() {
        assertEquals(
            LedSimulationPattern.BLUE_TRIPLE_FLASH,
            LedSimulation.patternFor(
                serviceRunning = true,
                bluetoothMode = true,
                paired = false,
                connected = false,
                batteryLevel = 10,
                hostLedActive = false,
            ),
        )
    }

    @Test
    fun hostLed_disablesSimulation() {
        assertEquals(
            LedSimulationPattern.OFF,
            LedSimulation.patternFor(
                serviceRunning = true,
                bluetoothMode = true,
                paired = false,
                connected = true,
                batteryLevel = 100,
                hostLedActive = true,
            ),
        )
    }

    @Test
    fun idleService_turnsSimulationOff() {
        assertEquals(
            LedSimulationPattern.OFF,
            LedSimulation.patternFor(
                serviceRunning = false,
                bluetoothMode = false,
                paired = true,
                connected = false,
                batteryLevel = 100,
                hostLedActive = false,
            ),
        )
    }

    @Test
    fun connectedWithoutHostLed_isBlueSolid() {
        assertEquals(
            LedSimulationPattern.BLUE_SOLID,
            LedSimulation.patternFor(
                serviceRunning = true,
                bluetoothMode = true,
                paired = true,
                connected = true,
                batteryLevel = 100,
                hostLedActive = false,
            ),
        )
    }

    @Test
    fun lowBattery_withoutHostLed_isOrangeBreathing() {
        assertEquals(
            LedSimulationPattern.ORANGE_BREATHING,
            LedSimulation.patternFor(
                serviceRunning = true,
                bluetoothMode = false,
                paired = true,
                connected = true,
                batteryLevel = 19,
                hostLedActive = false,
            ),
        )
    }

    @Test
    fun runningAndNotConnected_isBlueBreathing() {
        assertEquals(
            LedSimulationPattern.BLUE_BREATHING,
            LedSimulation.patternFor(
                serviceRunning = true,
                bluetoothMode = false,
                paired = true,
                connected = false,
                batteryLevel = 100,
                hostLedActive = false,
            ),
        )
    }

    @Test
    fun breathing_hasOneSecondFullCycle() {
        // 一轮 1 s：0 ms 最暗，500 ms 最亮，1000 ms 回到最暗。
        val dark = LedSimulation.colorAt(LedSimulationPattern.BLUE_BREATHING, 0)
        val bright = LedSimulation.colorAt(LedSimulationPattern.BLUE_BREATHING, 500)
        val darkAgain = LedSimulation.colorAt(LedSimulationPattern.BLUE_BREATHING, 1000)

        assertEquals(LedSimulation.COLOR_BLUE, bright)
        assertEquals(dark, darkAgain)
        assertTrue(blue(dark) in 1..40)
    }

    @Test
    fun orangeBreathing_usesOrangeHue() {
        val bright = LedSimulation.colorAt(LedSimulationPattern.ORANGE_BREATHING, 500)
        assertEquals(LedSimulation.COLOR_ORANGE, bright)
    }

    @Test
    fun tripleFlash_eachFlashIsOneHundredMillisecondsAndCycleIsOneSecond() {
        assertTrue(isBlue(LedSimulation.colorAt(LedSimulationPattern.BLUE_TRIPLE_FLASH, 0)))
        assertTrue(isBlue(LedSimulation.colorAt(LedSimulationPattern.BLUE_TRIPLE_FLASH, 49)))
        assertEquals(0, LedSimulation.colorAt(LedSimulationPattern.BLUE_TRIPLE_FLASH, 50))
        assertTrue(isBlue(LedSimulation.colorAt(LedSimulationPattern.BLUE_TRIPLE_FLASH, 100)))
        assertTrue(isBlue(LedSimulation.colorAt(LedSimulationPattern.BLUE_TRIPLE_FLASH, 200)))
        // 3 × 100 ms 后进入 700 ms 等待。
        assertEquals(0, LedSimulation.colorAt(LedSimulationPattern.BLUE_TRIPLE_FLASH, 300))
        assertEquals(0, LedSimulation.colorAt(LedSimulationPattern.BLUE_TRIPLE_FLASH, 999))
        assertTrue(isBlue(LedSimulation.colorAt(LedSimulationPattern.BLUE_TRIPLE_FLASH, 1000)))
    }

    @Test
    fun solid_isConstantBlue() {
        assertEquals(LedSimulation.COLOR_BLUE, LedSimulation.colorAt(LedSimulationPattern.BLUE_SOLID, 0))
        assertEquals(LedSimulation.COLOR_BLUE, LedSimulation.colorAt(LedSimulationPattern.BLUE_SOLID, 12345))
    }

    @Test
    fun tripleFlash_schedulesExactBrightnessEdges() {
        assertEquals(50L, LedSimulation.nextFrameDelayMs(LedSimulationPattern.BLUE_TRIPLE_FLASH, 0, 40))
        assertEquals(50L, LedSimulation.nextFrameDelayMs(LedSimulationPattern.BLUE_TRIPLE_FLASH, 50, 40))
        assertEquals(50L, LedSimulation.nextFrameDelayMs(LedSimulationPattern.BLUE_TRIPLE_FLASH, 250, 40))
        assertEquals(700L, LedSimulation.nextFrameDelayMs(LedSimulationPattern.BLUE_TRIPLE_FLASH, 300, 40))
        assertEquals(1L, LedSimulation.nextFrameDelayMs(LedSimulationPattern.BLUE_TRIPLE_FLASH, 999, 40))
        assertEquals(50L, LedSimulation.nextFrameDelayMs(LedSimulationPattern.BLUE_TRIPLE_FLASH, 1000, 40))
    }

    @Test
    fun breathing_usesFixedFrameRate() {
        assertEquals(40L, LedSimulation.nextFrameDelayMs(LedSimulationPattern.BLUE_BREATHING, 123, 40))
    }

    private fun blue(color: Int): Int = (color shr 0) and 0xFF

    private fun isBlue(color: Int): Boolean = color == LedSimulation.COLOR_BLUE
}
