package com.zyz4.gkme.input

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeGestureDetectorTest {

    private data class Counters(
        var starts: Int = 0,
        var stops: Int = 0,
        var bluetoothPairs: Int = 0,
    )

    private fun kotlinx.coroutines.CoroutineScope.detector(
        counters: Counters,
        isServiceRunning: () -> Boolean,
    ) = HomeGestureDetector(
        scope = this,
        startThresholdMs = 60,
        stopThresholdMs = 140,
        bluetoothPairThresholdMs = 100,
        isServiceRunning = isServiceRunning,
        onStartTriggered = { counters.starts++ },
        onStopTriggered = { counters.stops++ },
        onBluetoothPairTriggered = { counters.bluetoothPairs++ },
    )

    @Test
    fun shortPress_doesNotTrigger() = runBlocking {
        val counters = Counters()
        val detector = detector(counters) { false }

        detector.setHomePressed("virtual", true)
        delay(20)
        detector.setHomePressed("virtual", false)
        delay(160)

        assertEquals(Counters(), counters)
    }

    @Test
    fun homeLongPress_whenStopped_startsOnce() = runBlocking {
        val counters = Counters()
        val detector = detector(counters) { false }

        detector.setHomePressed("physical", true)
        delay(120)

        assertEquals(1, counters.starts)
        assertEquals(0, counters.stops)
        assertEquals(0, counters.bluetoothPairs)

        // 仍按着不应重复触发；松开后再按是新的按压周期。
        delay(100)
        assertEquals(1, counters.starts)
        detector.setHomePressed("physical", false)
        detector.setHomePressed("physical", true)
        delay(120)
        assertEquals(2, counters.starts)
        detector.setHomePressed("physical", false)
    }

    @Test
    fun homeLongPress_whenRunning_stopsAfterLongThreshold() = runBlocking {
        val counters = Counters()
        val detector = detector(counters) { true }

        detector.setHomePressed("physical", true)
        // 超过旧启动阈值时不能触发启动，也不能提前停止。
        delay(80)
        assertEquals(0, counters.starts)
        assertEquals(0, counters.stops)

        delay(100)
        assertEquals(1, counters.stops)
        assertEquals(0, counters.starts)
        assertEquals(0, counters.bluetoothPairs)
        detector.setHomePressed("physical", false)
    }

    @Test
    fun homeSelectLongPress_whenStopped_switchesBluetoothWithoutStarting() = runBlocking {
        val counters = Counters()
        val detector = detector(counters) { false }

        detector.setHomePressed("physical", true)
        detector.setSelectPressed("physical", true)
        delay(80)
        // 组合键按住时，Home 单独启动的 1 秒阈值应被抑制。
        assertEquals(0, counters.starts)

        delay(60)
        assertEquals(1, counters.bluetoothPairs)
        assertEquals(0, counters.starts)
        assertEquals(0, counters.stops)

        // 同一次按压周期只触发一次。
        delay(120)
        assertEquals(1, counters.bluetoothPairs)
        detector.setHomePressed("physical", false)
        detector.setSelectPressed("physical", false)
    }

    @Test
    fun homeSelectLongPress_whenRunning_doesNotSwitchBluetooth() = runBlocking {
        val counters = Counters()
        val detector = detector(counters) { true }

        detector.setHomePressed("physical", true)
        detector.setSelectPressed("physical", true)
        delay(120)
        assertEquals(0, counters.bluetoothPairs)
        assertEquals(0, counters.starts)

        delay(80)
        // 服务已启动时只响应 Home 5 秒停止。
        assertEquals(1, counters.stops)
        detector.setHomePressed("physical", false)
        detector.setSelectPressed("physical", false)
    }

    @Test
    fun releasingSelect_cancelsBluetoothPairTimer() = runBlocking {
        val counters = Counters()
        val detector = detector(counters) { false }

        detector.setHomePressed("physical", true)
        detector.setSelectPressed("physical", true)
        delay(50)
        detector.setSelectPressed("physical", false)
        delay(120)

        assertEquals(0, counters.bluetoothPairs)
        // 松开 Select 后仍按着 Home，只按 Home 单独启动重新计时。
        assertEquals(1, counters.starts)
        detector.setHomePressed("physical", false)
    }

    @Test
    fun releasingOneSource_keepsTimerWhileOtherStillHeld() = runBlocking {
        val counters = Counters()
        val detector = detector(counters) { false }

        detector.setHomePressed("physical", true)
        delay(20)
        detector.setHomePressed("virtual", true)
        delay(20)
        // 实体手柄先松开，屏幕按键仍按住：从首次按下起算应在阈值后触发。
        detector.setHomePressed("physical", false)
        delay(60)

        assertEquals(1, counters.starts)
        detector.setHomePressed("virtual", false)
    }

    @Test
    fun crossSourceHomeAndSelect_formsChord() = runBlocking {
        val counters = Counters()
        val detector = detector(counters) { false }

        detector.setHomePressed("physical", true)
        detector.setSelectPressed("virtual", true)
        delay(130)

        assertEquals(1, counters.bluetoothPairs)
        assertEquals(0, counters.starts)
        detector.setHomePressed("physical", false)
        detector.setSelectPressed("virtual", false)
    }

    @Test
    fun reset_cancelsPendingTrigger() = runBlocking {
        val counters = Counters()
        val detector = detector(counters) { false }

        detector.setHomePressed("physical", true)
        delay(20)
        detector.reset()
        delay(160)

        assertEquals(Counters(), counters)
    }
}
