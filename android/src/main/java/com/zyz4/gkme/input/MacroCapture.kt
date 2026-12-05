package com.zyz4.gkme.input

import android.os.SystemClock
import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.model.Macro
import com.zyz4.gkme.model.MacroContact
import com.zyz4.gkme.model.MacroEvent
import com.zyz4.gkme.model.MacroEventType
import com.zyz4.gkme.model.PrecisionTouchpadState
import com.zyz4.gkme.model.TouchPoint

/** 录制时从 ViewModel 读取的一帧「映射后的最终输出」。 */
internal data class MacroSample(
    val buttons: UInt = 0u,
    val dpad: Int = 0,
    val leftStickX: Short = 0,
    val leftStickY: Short = 0,
    val rightStickX: Short = 0,
    val rightStickY: Short = 0,
    val leftTrigger: Int = 0,
    val rightTrigger: Int = 0,
    val keyboard: KeyboardReport = KeyboardReport(),
    val mouseButtons: Int = 0,
    val touchpadX: Int = 0,
    val touchpadY: Int = 0,
    val touchpadTouch: Boolean = false,
    val touchpadClick: Boolean = false,
    val touches: List<TouchPoint> = emptyList(),
    val precisionTouchpad: PrecisionTouchpadState? = null,
)

/**
 * 把高频率的最终输出采样压缩为按时间排序的离散宏事件。
 *
 * - 按键/键鼠/触摸板：状态发生变化时记录；
 * - 摇杆/扳机：数值变化时记录；
 * - 鼠标移动/滚轮：从 [ConnectionManager] 的鼠标输出回调累积，并按 8ms 合并，
 *   因此不依赖发送循环是否正在运行。
 */
internal class MacroCapture(
    private val sampleProvider: () -> MacroSample,
) {
    private val lock = Any()
    private var active = false
    private var startRealtime = 0L
    private var lastSample: MacroSample? = null
    private var events = mutableListOf<MacroEvent>()
    private var lastReportedMouseButtons = 0

    fun isActive(): Boolean = synchronized(lock) { active }

    fun start() {
        synchronized(lock) {
            events = mutableListOf()
            active = true
            startRealtime = SystemClock.elapsedRealtime()
            lastSample = sampleProvider()
            lastReportedMouseButtons = 0
        }
    }

    fun cancel() {
        synchronized(lock) {
            active = false
            lastSample = null
            events.clear()
        }
    }

    /** 由录制循环周期调用；主线程与输入回调并发时由 [lock] 串行化。 */
    fun tick() {
        synchronized(lock) {
            if (!active) return
            val now = elapsed()
            val sample = sampleProvider()
            diff(lastSample, sample, now)
            lastSample = sample
        }
    }

    /** ConnectionManager 每次发出鼠标报文时调用。 */
    fun onMouseReport(
        buttons: Int,
        dx: Int,
        dy: Int,
        wheel: Int,
        pan: Int,
        source: MouseReportSource,
    ) {
        synchronized(lock) {
            if (!active) return
            val now = elapsed()
            if (dx != 0 || dy != 0 || wheel != 0 || pan != 0) {
                addMouseMove(now, dx, dy, wheel, pan)
            }
            // 屏幕鼠标板的按钮已经写入 GamepadState，由 tick() 记录；
            // 这里只补充不经过 GamepadState 的外接鼠标按钮。
            if (source == MouseReportSource.EXTERNAL && buttons != lastReportedMouseButtons) {
                val changed = buttons xor lastReportedMouseButtons
                for (mask in MOUSE_BIT_ORDER) {
                    if (changed and mask == 0) continue
                    val pressed = buttons and mask != 0
                    add(MacroEvent(timeMs = now, type = MacroEventType.MOUSE_BUTTON, code = mask, pressed = pressed))
                }
                lastReportedMouseButtons = buttons and MOUSE_ALL_MASK
            }
        }
    }

    /** 结束录制并返回宏（名称留空，由调用方命名）。 */
    fun stop(): Macro? {
        synchronized(lock) {
            if (!active) return null
            val now = elapsed()
            // 录制最后一帧，避免停止瞬间的松开/回中丢失。
            val sample = sampleProvider()
            diff(lastSample, sample, now)
            lastSample = null
            active = false
            if (events.isEmpty()) return null
            val duration = now.coerceAtLeast(events.maxOf { it.timeMs })
            val sorted = events.sortedBy { it.timeMs }
            events = mutableListOf()
            return Macro(
                name = "",
                durationMs = duration,
                events = sorted,
                createdAt = System.currentTimeMillis(),
            ).normalized()
        }
    }

    private fun elapsed(): Int =
        (SystemClock.elapsedRealtime() - startRealtime).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    private fun diff(previous: MacroSample?, current: MacroSample, time: Int) {
        val prev = previous ?: return

        val prevButtons = buttonBits(prev)
        val curButtons = buttonBits(current)
        val changedButtons = prevButtons xor curButtons
        if (changedButtons != 0u) {
            for (bit in GAMEPAD_BUTTON_BITS) {
                if (changedButtons and bit.toUInt() == 0u) continue
                add(
                    MacroEvent(
                        timeMs = time,
                        type = MacroEventType.BUTTON,
                        code = bit,
                        pressed = curButtons and bit.toUInt() != 0u,
                    )
                )
            }
        }

        // 摇杆/扳机：只要仍处于非中位（摇杆）或按下状态（扳机），每个采样周期都记录一帧。
        // 这样手指放慢或停住时采样率不会下降；回到 0 时再记录一帧释放。
        if (current.leftStickX.toInt() != 0 || current.leftStickY.toInt() != 0 ||
            current.leftStickX != prev.leftStickX || current.leftStickY != prev.leftStickY
        ) {
            add(
                MacroEvent(
                    timeMs = time,
                    type = MacroEventType.STICK,
                    code = MacroEvent.STICK_LEFT,
                    x = current.leftStickX.toInt(),
                    y = current.leftStickY.toInt(),
                )
            )
        }
        if (current.rightStickX.toInt() != 0 || current.rightStickY.toInt() != 0 ||
            current.rightStickX != prev.rightStickX || current.rightStickY != prev.rightStickY
        ) {
            add(
                MacroEvent(
                    timeMs = time,
                    type = MacroEventType.STICK,
                    code = MacroEvent.STICK_RIGHT,
                    x = current.rightStickX.toInt(),
                    y = current.rightStickY.toInt(),
                )
            )
        }
        if (current.leftTrigger > 0 || current.leftTrigger != prev.leftTrigger) {
            add(
                MacroEvent(
                    timeMs = time,
                    type = MacroEventType.TRIGGER,
                    code = MacroEvent.TRIGGER_LEFT,
                    value = current.leftTrigger,
                )
            )
        }
        if (current.rightTrigger > 0 || current.rightTrigger != prev.rightTrigger) {
            add(
                MacroEvent(
                    timeMs = time,
                    type = MacroEventType.TRIGGER,
                    code = MacroEvent.TRIGGER_RIGHT,
                    value = current.rightTrigger,
                )
            )
        }

        val prevKeys = keyboardCodes(prev.keyboard)
        val currentKeys = keyboardCodes(current.keyboard)
        for (code in prevKeys - currentKeys) {
            add(MacroEvent(timeMs = time, type = MacroEventType.KEY, code = code, pressed = false))
        }
        for (code in currentKeys - prevKeys) {
            add(MacroEvent(timeMs = time, type = MacroEventType.KEY, code = code, pressed = true))
        }

        val prevMouse = prev.mouseButtons and MOUSE_ALL_MASK
        val currentMouse = current.mouseButtons and MOUSE_ALL_MASK
        if (prevMouse != currentMouse) {
            for (mask in MOUSE_BIT_ORDER) {
                if ((prevMouse xor currentMouse) and mask == 0) continue
                add(
                    MacroEvent(
                        timeMs = time,
                        type = MacroEventType.MOUSE_BUTTON,
                        code = mask,
                        pressed = currentMouse and mask != 0,
                    )
                )
            }
        }

        if (!touchpadEquals(prev, current)) {
            val precision = current.precisionTouchpad
            add(
                MacroEvent(
                    timeMs = time,
                    type = MacroEventType.TOUCHPAD,
                    x = current.touchpadX,
                    y = current.touchpadY,
                    touch = current.touchpadTouch,
                    click = current.touchpadClick,
                    precision = precision != null,
                    precisionButtons = precision?.buttons ?: 0,
                    contacts = if (precision != null) {
                        precision.contacts.map { MacroContact(id = it.id, x = it.x, y = it.y) }
                    } else {
                        current.touches.filter { it.active }.map {
                            MacroContact(id = it.id, x = it.x, y = it.y)
                        }
                    },
                )
            )
        }
    }

    private fun addMouseMove(time: Int, dx: Int, dy: Int, wheel: Int, pan: Int) {
        val last = events.lastOrNull()
        if (last != null &&
            last.type == MacroEventType.MOUSE_MOVE &&
            time - last.timeMs <= MOUSE_MERGE_WINDOW_MS
        ) {
            events[events.lastIndex] = last.copy(
                dx = (last.dx + dx).coerceIn(-32768, 32767),
                dy = (last.dy + dy).coerceIn(-32768, 32767),
                wheel = (last.wheel + wheel).coerceIn(-32768, 32767),
                pan = (last.pan + pan).coerceIn(-32768, 32767),
            )
        } else {
            add(
                MacroEvent(
                    timeMs = time,
                    type = MacroEventType.MOUSE_MOVE,
                    dx = dx,
                    dy = dy,
                    wheel = wheel,
                    pan = pan,
                )
            )
        }
    }

    private fun add(event: MacroEvent) {
        events.add(event)
    }

    private fun buttonBits(sample: MacroSample): UInt =
        sample.buttons or dpadBits(sample.dpad).toUInt()

    private fun dpadBits(hat: Int): Int {
        var bits = 0
        if (hat and GamepadState.DPAD_UP != 0) bits = bits or GamepadState.DPAD_BIT_UP
        if (hat and GamepadState.DPAD_DOWN != 0) bits = bits or GamepadState.DPAD_BIT_DOWN
        if (hat and GamepadState.DPAD_LEFT != 0) bits = bits or GamepadState.DPAD_BIT_LEFT
        if (hat and GamepadState.DPAD_RIGHT != 0) bits = bits or GamepadState.DPAD_BIT_RIGHT
        return bits
    }

    private fun keyboardCodes(report: KeyboardReport): Set<Int> = buildSet {
        report.keys.forEach { add(it) }
        for (i in 0..7) {
            if (report.modifier and (1 shl i) != 0) add(0xE0 + i)
        }
    }

    private fun touchpadEquals(a: MacroSample, b: MacroSample): Boolean =
        a.touchpadX == b.touchpadX &&
            a.touchpadY == b.touchpadY &&
            a.touchpadTouch == b.touchpadTouch &&
            a.touchpadClick == b.touchpadClick &&
            a.touches == b.touches &&
            a.precisionTouchpad == b.precisionTouchpad

    private companion object {
        const val MOUSE_MERGE_WINDOW_MS = 8
        const val MOUSE_ALL_MASK = 1 or 2 or 4 or 8 or 16

        val MOUSE_BIT_ORDER = listOf(1, 2, 4, 8, 16)

        /** 手柄输出位（不含由 MOUSE_BUTTON 事件单独表达的鼠标位）。 */
        val GAMEPAD_BUTTON_BITS = buildList {
            add(GamepadState.A)
            add(GamepadState.B)
            add(GamepadState.X)
            add(GamepadState.Y)
            add(GamepadState.LB)
            add(GamepadState.RB)
            add(GamepadState.LT)
            add(GamepadState.RT)
            add(GamepadState.SELECT)
            add(GamepadState.START)
            add(GamepadState.L3)
            add(GamepadState.R3)
            add(GamepadState.DPAD_BIT_UP)
            add(GamepadState.DPAD_BIT_DOWN)
            add(GamepadState.DPAD_BIT_LEFT)
            add(GamepadState.DPAD_BIT_RIGHT)
            add(GamepadState.HOME)
            add(GamepadState.TOUCHPAD_CLICK)
            add(GamepadState.MIC_MUTE)
        }
    }
}
