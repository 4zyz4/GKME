package com.zyz4.gkme.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * LED 拟真：被控端没有下发 LED 颜色时，用实体手柄灯条表示当前服务/连接状态。
 *
 * 所有「周期」都指完整的一轮循环：
 * - 呼吸：1 s 一轮（暗 → 亮 → 暗）。
 * - 三连闪：单次闪烁 100 ms（亮 50 ms + 灭 50 ms），闪 3 次后等待 700 ms，
 *   合计仍是 1 s 一轮。
 */
enum class LedSimulationPattern {
    OFF,
    BLUE_BREATHING,
    BLUE_TRIPLE_FLASH,
    BLUE_SOLID,
    ORANGE_BREATHING,
}

object LedSimulation {
    const val COLOR_BLUE = 0x0000FF
    const val COLOR_ORANGE = 0xFF7A00

    /** 呼吸效果一轮完整循环的时长。 */
    const val BREATHING_PERIOD_MS = 1000L

    /** 单次闪烁的完整周期（亮 50 ms + 灭 50 ms）。 */
    const val FLASH_CYCLE_MS = 100L
    const val FLASH_ON_MS = 50L
    const val FLASH_COUNT = 3

    /** 三连闪后等待的时长。 */
    const val FLASH_GAP_MS = 700L

    /** 三连闪一轮完整循环：3 × 100 ms + 700 ms = 1 s。 */
    const val TRIPLE_FLASH_PERIOD_MS = FLASH_CYCLE_MS * FLASH_COUNT + FLASH_GAP_MS

    /** 低电量提示阈值（百分比）。 */
    const val LOW_BATTERY_THRESHOLD = 20

    /** 呼吸最暗时仍保留一点亮度，避免看起来像完全熄灭。 */
    private const val MIN_BREATHING_BRIGHTNESS = 0.08

    /**
     * 根据当前状态选择 LED 样式。
     *
     * 优先级：被控端 LED > 蓝牙未配对三连闪 > 低电量橙色呼吸 > 已连接蓝色恒亮 >
     * 服务运行中未连接蓝色呼吸。蓝牙未配对属于配对提示，优先于低电量，避免用户
     * 看不到可配对状态。
     */
    fun patternFor(
        serviceRunning: Boolean,
        bluetoothMode: Boolean,
        paired: Boolean,
        connected: Boolean,
        batteryLevel: Int,
        hostLedActive: Boolean,
    ): LedSimulationPattern {
        if (hostLedActive) return LedSimulationPattern.OFF
        if (!serviceRunning) return LedSimulationPattern.OFF
        if (bluetoothMode && !paired) return LedSimulationPattern.BLUE_TRIPLE_FLASH
        if (batteryLevel < LOW_BATTERY_THRESHOLD) return LedSimulationPattern.ORANGE_BREATHING
        if (connected) return LedSimulationPattern.BLUE_SOLID
        return LedSimulationPattern.BLUE_BREATHING
    }

    /** 返回 [elapsedMs] 时刻应显示的颜色（0xRRGGBB，0 表示熄灭）。 */
    fun colorAt(pattern: LedSimulationPattern, elapsedMs: Long): Int = when (pattern) {
        LedSimulationPattern.OFF -> 0
        LedSimulationPattern.BLUE_SOLID -> COLOR_BLUE
        LedSimulationPattern.BLUE_BREATHING -> breathing(COLOR_BLUE, elapsedMs)
        LedSimulationPattern.ORANGE_BREATHING -> breathing(COLOR_ORANGE, elapsedMs)
        LedSimulationPattern.BLUE_TRIPLE_FLASH -> tripleFlash(elapsedMs)
    }

    private fun breathing(color: Int, elapsedMs: Long): Int {
        val phase = (elapsedMs % BREATHING_PERIOD_MS).toDouble() / BREATHING_PERIOD_MS
        val wave = 0.5 - 0.5 * cos(2 * PI * phase)
        val brightness = MIN_BREATHING_BRIGHTNESS +
            (1 - MIN_BREATHING_BRIGHTNESS) * wave
        return scale(color, brightness)
    }

    private fun tripleFlash(elapsedMs: Long): Int {
        val inCycle = elapsedMs % TRIPLE_FLASH_PERIOD_MS
        val flashIndex = inCycle / FLASH_CYCLE_MS
        if (flashIndex >= FLASH_COUNT) return 0
        return if (inCycle % FLASH_CYCLE_MS < FLASH_ON_MS) COLOR_BLUE else 0
    }

    /**
     * 下一次需要重绘的间隔。闪烁按 50 ms 的亮灭边界精确调度，呼吸则按固定帧率刷新，
     * 避免为了精确闪烁而让呼吸也高频写 HID。
     */
    fun nextFrameDelayMs(
        pattern: LedSimulationPattern,
        elapsedMs: Long,
        breathingTickMs: Long,
    ): Long {
        if (pattern != LedSimulationPattern.BLUE_TRIPLE_FLASH) return breathingTickMs
        val inCycle = elapsedMs % TRIPLE_FLASH_PERIOD_MS
        if (inCycle >= FLASH_CYCLE_MS * FLASH_COUNT) {
            return (TRIPLE_FLASH_PERIOD_MS - inCycle).coerceAtLeast(1)
        }
        val phase = inCycle % FLASH_CYCLE_MS
        return if (phase < FLASH_ON_MS) FLASH_ON_MS - phase else FLASH_CYCLE_MS - phase
    }

    private fun scale(color: Int, factor: Double): Int {
        val r = (((color shr 16) and 0xFF) * factor).roundToInt().coerceIn(0, 255)
        val g = (((color shr 8) and 0xFF) * factor).roundToInt().coerceIn(0, 255)
        val b = ((color and 0xFF) * factor).roundToInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or b
    }
}

/**
 * 驱动一个动态 LED 样式，并把每个颜色帧交给 [onColor]。
 *
 * 只有呼吸/闪烁会启动协程；恒亮和熄灭只回调一次。重复设置同一样式不会重新开始
 * 计时，避免连接状态频繁刷新时动画抖动。默认 16 ms 一帧（约 60 Hz），屏幕外观可
 * 逐帧跟随；实体 LED 是否限频由调用方决定。
 */
class LedSimulator(
    private val scope: CoroutineScope,
    private val tickMs: Long = 16L,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val onColor: (Int) -> Unit,
) {
    private var pattern: LedSimulationPattern? = null
    private var job: Job? = null

    @Synchronized
    fun setPattern(next: LedSimulationPattern) {
        if (next == pattern) return
        pattern = next
        job?.cancel()
        job = null
        when {
            next == LedSimulationPattern.OFF -> onColor(0)
            next == LedSimulationPattern.BLUE_SOLID -> onColor(LedSimulation.colorAt(next, 0))
            else -> {
                val start = nowMs()
                job = scope.launch {
                    while (isActive) {
                        val elapsed = nowMs() - start
                        synchronized(this@LedSimulator) {
                            // 切到其它样式后，已取消的旧协程不能再写入一帧旧颜色。
                            if (pattern == next && isActive) {
                                onColor(LedSimulation.colorAt(next, elapsed))
                            }
                        }
                        delay(LedSimulation.nextFrameDelayMs(next, elapsed, tickMs))
                    }
                }
            }
        }
    }
}
