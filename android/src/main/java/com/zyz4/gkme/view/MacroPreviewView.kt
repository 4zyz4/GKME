package com.zyz4.gkme.view

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.zyz4.gkme.BitNameMapper
import com.zyz4.gkme.R
import com.zyz4.gkme.SETTINGS_OPEN_DURATION
import com.zyz4.gkme.easeOutQuint
import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.model.Macro
import com.zyz4.gkme.model.MacroEvent
import com.zyz4.gkme.model.MacroEventType
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 宏预览：只读展示整条宏。
 *
 * - 模拟量（摇杆 X/Y、扳机力度）绘制为曲线，每个通道一行；
 * - 数字量（按键、键盘、鼠标、触摸板）每个通道独占一行，按下绘制为亮色短横线，
 *   松开绘制为暗色细横线，因此每个按键有独立的 Y 坐标；
 * - 时间轴支持单指左右拖动平移、双指缩放（1x–8x），双击复位；
 * - 开启裁切模式后，可以用两侧把手选择要保留的区间，区间外会变暗。
 */
class MacroPreviewView(context: Context) : View(context) {

    private data class Lane(
        val type: MacroEventType,
        val code: Int,
        val trigger: Boolean,
        val label: String,
    )

    private data class DigitalChannel(
        val type: MacroEventType,
        val label: String,
        val events: List<MacroEvent>,
    )

    private enum class Handle { START, END }

    private enum class Gesture { NONE, UNDECIDED, PAN, PINCH, SCROLL }

    private var durationMs = 0
    private var events: List<MacroEvent> = emptyList()
    private val lanes = mutableListOf<Lane>()
    private val channels = mutableListOf<DigitalChannel>()

    var trimEnabled: Boolean = false
        private set
    var trimStartMs: Int = 0
        private set
    var trimEndMs: Int = 0
        private set

    /** 拖动裁切把手时回调，参数为保留区间的起止毫秒。 */
    var onTrimChanged: ((startMs: Int, endMs: Int) -> Unit)? = null

    private var dragging: Handle? = null

    /** 当前可视时间窗口：起点 + 跨度（缩放后跨度变小）。 */
    private var viewStartMs = 0f
    private var viewSpanMs = 0f

    /** 揭示动画进度：0 = 只显示起点，1 = 显示整条宏。 */
    private var revealFraction = 1f
    private var revealAnimator: ValueAnimator? = null

    private val density = resources.displayMetrics.density
    private val gutter = 62f * density
    private val padRight = 12f * density
    private val padTop = 12f * density
    private val padBottom = 18f * density
    private val laneMinHeight = 44f * density
    private val rowPrefHeight = 14f * density
    private val rowMaxHeight = 24f * density
    private val digitalGap = 10f * density
    private val minViewHeight = 140f * density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private var gesture = Gesture.NONE
    private var downX = 0f
    private var downY = 0f
    private var panStartView = 0f
    private var pinchStartDistance = 1f
    private var pinchStartSpan = 0f
    private var pinchAnchorTime = 0f
    private var lastTapUpTime = 0L
    private var lastTapX = 0f

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x1AFFFFFF
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }
    private val laneLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF888888.toInt()
        textSize = 9f * density
    }
    private val gutterLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF888888.toInt()
        textSize = 9f * density
        textAlign = Paint.Align.RIGHT
    }
    private val xPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 1.6f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val yPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF888888.toInt()
        strokeWidth = 1.4f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEBFFFFFF.toInt()
        strokeWidth = 2f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val releasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x61FFFFFF
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val moveTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x57FFFFFF
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val markerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99000000.toInt()
        style = Paint.Style.FILL
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 1.8f * density
        style = Paint.Style.STROKE
    }
    private val handleTabPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF888888.toInt()
        textSize = 9f * density
    }

    fun setMacro(macro: Macro?, trimEnabled: Boolean = false, animate: Boolean = true) {
        val safe = macro?.normalized()
        durationMs = safe?.durationMs ?: 0
        events = safe?.events.orEmpty()
        this.trimEnabled = trimEnabled
        rebuildLanes()
        resetView()
        resetTrim()
        if (animate) {
            revealFraction = 0f
            post { playRevealAnimation() }
        } else {
            revealAnimator?.cancel()
            revealAnimator = null
            revealFraction = 1f
            invalidate()
        }
    }

    /** 从左向右揭示整条宏，时长与缓动复用设置面板动画。 */
    fun playRevealAnimation() {
        revealAnimator?.cancel()
        revealAnimator = null
        if (durationMs <= 0 || events.isEmpty() || !isAttachedToWindow) {
            revealFraction = 1f
            invalidate()
            return
        }
        revealFraction = 0f
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SETTINGS_OPEN_DURATION
            interpolator = easeOutQuint()
            addUpdateListener {
                revealFraction = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (revealAnimator !== animation) return
                    revealAnimator = null
                    revealFraction = 1f
                    invalidate()
                }
            })
        }
        revealAnimator = animator
        animator.start()
    }

    fun resetTrim() {
        trimStartMs = 0
        trimEndMs = durationMs
        dragging = null
        invalidate()
        if (trimEnabled) onTrimChanged?.invoke(trimStartMs, trimEndMs)
    }

    /** 把时间轴恢复到完整时长（取消缩放/平移）。 */
    fun resetView() {
        viewStartMs = 0f
        viewSpanMs = durationMs.toFloat()
        gesture = Gesture.NONE
        invalidate()
    }

    /** 当前选择区间是否改变了整条宏。 */
    fun isTrimDirty(): Boolean =
        trimEnabled && (trimStartMs > 0 || trimEndMs < durationMs)

    private fun rebuildLanes() {
        lanes.clear()
        if (hasAnalog(MacroEventType.STICK, MacroEvent.STICK_LEFT)) {
            lanes.add(Lane(MacroEventType.STICK, MacroEvent.STICK_LEFT, false, context.getString(R.string.i18n_macro_lane_left_stick)))
        }
        if (hasAnalog(MacroEventType.STICK, MacroEvent.STICK_RIGHT)) {
            lanes.add(Lane(MacroEventType.STICK, MacroEvent.STICK_RIGHT, false, context.getString(R.string.i18n_macro_lane_right_stick)))
        }
        if (hasAnalog(MacroEventType.TRIGGER, MacroEvent.TRIGGER_LEFT)) {
            lanes.add(Lane(MacroEventType.TRIGGER, MacroEvent.TRIGGER_LEFT, true, context.getString(R.string.i18n_macro_lane_left_trigger)))
        }
        if (hasAnalog(MacroEventType.TRIGGER, MacroEvent.TRIGGER_RIGHT)) {
            lanes.add(Lane(MacroEventType.TRIGGER, MacroEvent.TRIGGER_RIGHT, true, context.getString(R.string.i18n_macro_lane_right_trigger)))
        }
        rebuildChannels()
    }

    /** 每个数字通道一行，按首次出现时间排序。 */
    private fun rebuildChannels() {
        channels.clear()
        val grouped = LinkedHashMap<String, MutableList<MacroEvent>>()
        val labels = HashMap<String, String>()
        events.forEach { event ->
            val key: String
            val label: String
            when (event.type) {
                MacroEventType.BUTTON -> {
                    key = "B:${event.code}"
                    label = BitNameMapper.getBitName(event.code)
                }
                MacroEventType.KEY -> {
                    key = "K:${event.code}"
                    label = BitNameMapper.getBitName(-event.code)
                }
                MacroEventType.MOUSE_BUTTON -> {
                    key = "M:${event.code}"
                    label = BitNameMapper.getBitName(mouseMacroBitToGamepad(event.code))
                }
                MacroEventType.MOUSE_MOVE -> {
                    key = "MM"
                    label = context.getString(R.string.i18n_mouse_move_short)
                }
                MacroEventType.TOUCHPAD -> {
                    key = "TP"
                    label = context.getString(R.string.i18n_touchpad)
                }
                else -> return@forEach
            }
            grouped.getOrPut(key) { mutableListOf() }.add(event)
            labels[key] = label
        }
        grouped.forEach { (key, list) ->
            channels.add(DigitalChannel(list.first().type, labels[key].orEmpty(), list))
        }
    }

    private fun mouseMacroBitToGamepad(code: Int): Int = when (code) {
        1 -> GamepadState.MOUSE_LMB
        2 -> GamepadState.MOUSE_RMB
        4 -> GamepadState.MOUSE_MMB
        8 -> GamepadState.MOUSE_BACK
        16 -> GamepadState.MOUSE_FORWARD
        else -> 0
    }

    private fun hasAnalog(type: MacroEventType, code: Int): Boolean =
        events.any { it.type == type && it.code == code }

    // ── 时间窗口 ──

    private fun visibleSpan(): Float {
        val duration = durationMs.toFloat()
        if (duration <= 0f) return 1f
        val raw = if (viewSpanMs > 0f) viewSpanMs else duration
        return raw.coerceIn(duration / MAX_ZOOM, duration)
    }

    private fun visibleStart(): Float {
        val duration = durationMs.toFloat()
        return viewStartMs.coerceIn(0f, max(0f, duration - visibleSpan()))
    }

    private fun clampViewStart() {
        viewStartMs = visibleStart()
    }

    // ── 绘制 ──

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = gutter
        val right = width - padRight
        val top = padTop
        val bottom = height - padBottom
        if (right <= left || bottom <= top) return

        if (durationMs <= 0 || events.isEmpty()) {
            canvas.drawText(
                context.getString(R.string.i18n_no_events),
                left,
                (top + bottom) / 2f,
                laneLabelPaint,
            )
            return
        }

        val rows = channels.size
        val hasRows = rows > 0
        val hasLanes = lanes.isNotEmpty()
        val gap = if (hasLanes && hasRows) digitalGap else 0f
        val available = bottom - top
        val rowHeight = if (hasRows) {
            val share = if (hasLanes) 0.45f else 1f
            (available * share / rows).coerceIn(rowPrefHeight, rowMaxHeight)
        } else {
            0f
        }
        val rowBlock = rowHeight * rows
        val analogHeight = max(0f, available - gap - rowBlock)
        val digitalTop = if (hasLanes) bottom - rowBlock else top + (available - rowBlock) / 2f

        // 竖向网格（可视窗口内均分）。
        for (i in 0..4) {
            val x = left + (right - left) * i / 4f
            canvas.drawLine(x, top, x, bottom, gridPaint)
        }
        canvas.drawLine(left, top, left, bottom, axisPaint)
        canvas.drawLine(left, bottom, right, bottom, axisPaint)

        // 曲线和事件在时间轴上从左向右渐次出现，呼应设置面板的揭示节奏。
        // 始终裁剪到绘图区，缩放/平移后越界的曲线不会盖住左侧标签。
        val reveal = revealFraction.coerceIn(0f, 1f)
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        if (reveal < 1f) {
            canvas.clipRect(left, top, left + (right - left) * reveal, bottom)
        }

        lanes.forEachIndexed { index, lane ->
            val laneTop = top + analogHeight * index / lanes.size
            val laneBottom = top + analogHeight * (index + 1) / lanes.size
            drawLane(canvas, lane, left, right, laneTop + 2f * density, laneBottom - 2f * density)
        }

        if (hasRows) {
            if (hasLanes) {
                canvas.drawLine(left, top + analogHeight + gap / 2f, right, top + analogHeight + gap / 2f, gridPaint)
            }
            drawDigitalChannels(canvas, left, right, digitalTop, rowHeight)
        }

        canvas.restore()

        drawGutterLabels(canvas, left, top, analogHeight, digitalTop, rowHeight)

        // 时间刻度跟随可视窗口。
        val baseline = bottom + 12f * density
        val start = visibleStart()
        val span = visibleSpan()
        for (i in 0..4) {
            val time = (start + span * i / 4f).roundToInt()
            val text = formatTime(time)
            val x = left + (right - left) * i / 4f
            val alignLeft = when (i) {
                0 -> x
                4 -> x - timePaint.measureText(text)
                else -> x - timePaint.measureText(text) / 2f
            }
            canvas.drawText(text, alignLeft, baseline, timePaint)
        }

        if (trimEnabled) drawTrim(canvas, left, right, top, bottom)
    }

    private fun drawLane(
        canvas: Canvas,
        lane: Lane,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
    ) {
        if (bottom <= top) return
        val mid = (top + bottom) / 2f
        canvas.drawLine(left, mid, right, mid, gridPaint)

        val path = Path()
        var started = false
        var pointCount = 0
        var lastX = 0f
        var lastY = 0f
        events.forEach { event ->
            if (event.type != lane.type || event.code != lane.code) return@forEach
            val px = timeToX(event.timeMs, left, right)
            val value = if (lane.trigger) event.value else event.x
            val py = valueToY(value, top, bottom, lane.trigger)
            if (!started) {
                path.moveTo(px, py)
                started = true
            } else {
                path.lineTo(px, py)
            }
            pointCount++
            lastX = px
            lastY = py
        }
        if (started) {
            canvas.drawPath(path, xPaint)
            if (pointCount == 1) {
                canvas.drawCircle(lastX, lastY, 2.2f * density, markerFillPaint)
            }
        }

        if (!lane.trigger) {
            val yPath = Path()
            var yStarted = false
            var yPointCount = 0
            var yLastX = 0f
            var yLastY = 0f
            events.forEach { event ->
                if (event.type != lane.type || event.code != lane.code) return@forEach
                val px = timeToX(event.timeMs, left, right)
                val py = valueToY(event.y, top, bottom, false)
                if (!yStarted) {
                    yPath.moveTo(px, py)
                    yStarted = true
                } else {
                    yPath.lineTo(px, py)
                }
                yPointCount++
                yLastX = px
                yLastY = py
            }
            if (yStarted) {
                canvas.drawPath(yPath, yPaint)
                if (yPointCount == 1) {
                    canvas.drawCircle(yLastX, yLastY, 2f * density, markerFillPaint)
                }
            }
        }
    }

    /** 左侧行标签在裁剪区域之外绘制，避免揭示动画把标签一起裁掉。 */
    private fun drawGutterLabels(
        canvas: Canvas,
        left: Float,
        top: Float,
        analogHeight: Float,
        digitalTop: Float,
        rowHeight: Float,
    ) {
        val maxWidth = gutter - 8f * density
        lanes.forEachIndexed { index, lane ->
            val laneTop = top + analogHeight * index / lanes.size
            canvas.drawText(
                fitLabel(lane.label, maxWidth),
                left - 6f * density,
                laneTop + 8f * density,
                gutterLabelPaint,
            )
        }
        if (rowHeight <= 0f) return
        channels.forEachIndexed { index, channel ->
            val centerY = digitalTop + rowHeight * index + rowHeight / 2f
            canvas.drawText(
                fitLabel(channel.label, maxWidth),
                left - 6f * density,
                centerY + 3f * density,
                gutterLabelPaint,
            )
        }
    }

    /** 数字通道：每行一个按键，按下为亮色短横线，松开为暗色细横线。 */
    private fun drawDigitalChannels(
        canvas: Canvas,
        left: Float,
        right: Float,
        digitalTop: Float,
        rowHeight: Float,
    ) {
        if (rowHeight <= 0f) return
        channels.forEachIndexed { index, channel ->
            val rowTop = digitalTop + rowHeight * index
            val centerY = rowTop + rowHeight / 2f
            if (index > 0) {
                canvas.drawLine(left, rowTop, right, rowTop, gridPaint)
            }

            var lastMoveX = Float.NEGATIVE_INFINITY
            channel.events.forEach { event ->
                val x = timeToX(event.timeMs, left, right)
                if (x < left - 6f * density || x > right + 6f * density) return@forEach
                when (channel.type) {
                    MacroEventType.MOUSE_MOVE -> {
                        // 鼠标移动很密集，按像素合并，避免整行被涂满。
                        if (x - lastMoveX < 3f * density) return@forEach
                        lastMoveX = x
                        canvas.drawLine(x - 2f * density, centerY, x + 2f * density, centerY, moveTickPaint)
                    }
                    MacroEventType.TOUCHPAD -> {
                        val active = event.touch || event.click || event.contacts.isNotEmpty()
                        drawDash(canvas, x, centerY, active)
                    }
                    else -> drawDash(canvas, x, centerY, event.pressed)
                }
            }
        }
    }

    private fun drawDash(canvas: Canvas, x: Float, y: Float, pressed: Boolean) {
        if (pressed) {
            val half = 3.6f * density
            canvas.drawLine(x - half, y, x + half, y, pressPaint)
        } else {
            val half = 2.4f * density
            canvas.drawLine(x - half, y, x + half, y, releasePaint)
        }
    }

    private fun fitLabel(text: String, maxWidth: Float): String {
        if (gutterLabelPaint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && gutterLabelPaint.measureText(text.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return text.substring(0, end) + "…"
    }

    private fun drawTrim(
        canvas: Canvas,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
    ) {
        val rawStartX = timeToX(trimStartMs, left, right)
        val rawEndX = timeToX(trimEndMs, left, right)
        val startX = rawStartX.coerceIn(left, right)
        val endX = rawEndX.coerceIn(left, right)
        if (startX > left) canvas.drawRect(left, top, min(startX, right), bottom, dimPaint)
        if (endX < right) canvas.drawRect(max(endX, left), top, right, bottom, dimPaint)

        fun drawHandle(x: Float, rawX: Float) {
            if (rawX < left || rawX > right) {
                // 把手在可视窗口之外时贴到边缘，用尖角提示可拖动。
                val dir = if (rawX < left) -1f else 1f
                val chevron = Path().apply {
                    moveTo(x + dir * 5f * density, top - 1f * density)
                    lineTo(x, top + 5f * density)
                    lineTo(x + dir * 5f * density, top + 11f * density)
                }
                canvas.drawPath(chevron, handlePaint)
                return
            }
            canvas.drawLine(x, top, x, bottom, handlePaint)
            val tabHalf = 4f * density
            val tabH = 16f * density
            canvas.drawRoundRect(
                RectF(x - tabHalf, top - 12f * density, x + tabHalf, top - 12f * density + tabH),
                tabHalf,
                tabHalf,
                handleTabPaint,
            )
        }
        drawHandle(startX, rawStartX)
        drawHandle(endX, rawEndX)
    }

    // ── 触摸：裁切把手 / 平移 / 缩放 ──

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (durationMs <= 0 || events.isEmpty()) return super.onTouchEvent(event)
        val left = gutter
        val right = width - padRight
        if (right <= left) return super.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 开始操作时立即显示完整内容，避免把手落在尚未揭示的区域。
                revealAnimator?.cancel()
                revealAnimator = null
                revealFraction = 1f
                val now = SystemClock.uptimeMillis()
                if (now - lastTapUpTime <= DOUBLE_TAP_TIMEOUT &&
                    abs(event.x - lastTapX) <= DOUBLE_TAP_SLOP * density
                ) {
                    lastTapUpTime = 0L
                    resetView()
                    gesture = Gesture.SCROLL
                    return true
                }
                downX = event.x
                downY = event.y
                dragging = null
                gesture = Gesture.UNDECIDED
                if (trimEnabled) {
                    val rawStartX = timeToX(trimStartMs, left, right)
                    val rawEndX = timeToX(trimEndMs, left, right)
                    val startX = rawStartX.coerceIn(left, right)
                    val endX = rawEndX.coerceIn(left, right)
                    val startDistance = abs(event.x - startX)
                    val endDistance = abs(event.x - endX)
                    val threshold = 22f * density
                    // 把手在窗口外时只允许从顶部条带抓取，避免在边缘拖动时误触。
                    val nearTop = event.y <= padTop + 20f * density
                    val startHit = startDistance <= threshold &&
                        (rawStartX in left..right || nearTop)
                    val endHit = endDistance <= threshold &&
                        (rawEndX in left..right || nearTop)
                    dragging = when {
                        startHit && startDistance <= endDistance -> Handle.START
                        endHit -> Handle.END
                        else -> null
                    }
                    if (dragging != null) {
                        gesture = Gesture.NONE
                        parent?.requestDisallowInterceptTouchEvent(true)
                        invalidate()
                    }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    dragging = null
                    gesture = Gesture.PINCH
                    pinchStartDistance = max(
                        1f,
                        hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1)),
                    )
                    pinchStartSpan = visibleSpan()
                    pinchAnchorTime = xToTime((event.getX(0) + event.getX(1)) / 2f, left, right).toFloat()
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val handle = dragging
                if (handle != null) {
                    val time = xToTime(event.x, left, right)
                    val minRange = min(TRIM_MIN_RANGE_MS, durationMs)
                    if (handle == Handle.START) {
                        trimStartMs = time.coerceIn(0, trimEndMs - minRange)
                    } else {
                        trimEndMs = time.coerceIn(trimStartMs + minRange, durationMs)
                    }
                    invalidate()
                    onTrimChanged?.invoke(trimStartMs, trimEndMs)
                    return true
                }
                when (gesture) {
                    Gesture.PINCH -> {
                        if (event.pointerCount >= 2) {
                            updatePinch(event, left, right)
                        }
                    }
                    Gesture.UNDECIDED -> {
                        val dx = event.x - downX
                        val dy = event.y - downY
                        if (hypot(dx, dy) < touchSlop) return true
                        if (abs(dx) > abs(dy) * 1.15f) {
                            gesture = Gesture.PAN
                            panStartView = visibleStart()
                            parent?.requestDisallowInterceptTouchEvent(true)
                        } else {
                            // 竖向手势交给外层滚动容器。
                            gesture = Gesture.SCROLL
                            return false
                        }
                    }
                    Gesture.PAN -> {
                        val dx = event.x - downX
                        val span = visibleSpan()
                        if (span < durationMs) {
                            viewStartMs = panStartView - dx * span / max(1f, right - left)
                            clampViewStart()
                            invalidate()
                        }
                    }
                    Gesture.SCROLL -> return false
                    else -> Unit
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (gesture == Gesture.PINCH) {
                    val remaining = if (event.actionIndex == 0) 1 else 0
                    if (remaining < event.pointerCount) {
                        downX = event.getX(remaining)
                        downY = event.getY(remaining)
                    }
                    gesture = Gesture.PAN
                    panStartView = visibleStart()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasGesture = gesture
                if (dragging != null || wasGesture == Gesture.PAN || wasGesture == Gesture.PINCH) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                dragging = null
                gesture = Gesture.NONE
                if (event.actionMasked == MotionEvent.ACTION_UP && wasGesture == Gesture.UNDECIDED) {
                    lastTapUpTime = SystemClock.uptimeMillis()
                    lastTapX = event.x
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updatePinch(event: MotionEvent, left: Float, right: Float) {
        val x0 = event.getX(0)
        val y0 = event.getY(0)
        val x1 = event.getX(1)
        val y1 = event.getY(1)
        val distance = max(1f, hypot(x1 - x0, y1 - y0))
        val midX = (x0 + x1) / 2f
        val ratio = ((midX - left) / max(1f, right - left)).coerceIn(0f, 1f)
        val duration = durationMs.toFloat()
        val span = (pinchStartSpan * pinchStartDistance / distance)
            .coerceIn(duration / MAX_ZOOM, duration)
        viewSpanMs = span
        viewStartMs = pinchAnchorTime - ratio * span
        clampViewStart()
        invalidate()
    }

    private fun timeToX(timeMs: Int, left: Float, right: Float): Float {
        if (durationMs <= 0) return left
        val span = visibleSpan()
        val start = visibleStart()
        return left + (right - left) * (timeMs.coerceIn(0, durationMs) - start) / span
    }

    private fun xToTime(x: Float, left: Float, right: Float): Int {
        if (right <= left) return 0
        val ratio = ((x - left) / (right - left)).coerceIn(0f, 1f)
        return (visibleStart() + ratio * visibleSpan()).roundToInt().coerceIn(0, durationMs)
    }

    private fun valueToY(value: Int, top: Float, bottom: Float, trigger: Boolean): Float {
        val ratio = if (trigger) {
            value.coerceIn(0, 255) / 255f
        } else {
            (value.coerceIn(-32768, 32767) + 32768f) / 65535f
        }
        return bottom - (bottom - top) * ratio
    }

    private fun formatTime(ms: Int): String {
        val safe = ms.coerceAtLeast(0)
        val minutes = safe / 60000
        val seconds = (safe / 1000) % 60
        val centiseconds = (safe % 1000) / 10
        return String.format(Locale.US, "%02d:%02d.%02d", minutes, seconds, centiseconds)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val rows = channels.size
        val gap = if (lanes.isNotEmpty() && rows > 0) digitalGap else 0f
        val desired = (
            padTop + lanes.size * laneMinHeight + gap + rows * rowPrefHeight + padBottom
        ).toInt()
        val minHeight = minViewHeight.toInt()
        val height = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            else -> max(desired, minHeight)
        }
        setMeasuredDimension(width, max(height, minHeight))
    }

    override fun onDetachedFromWindow() {
        revealAnimator?.cancel()
        revealAnimator = null
        revealFraction = 1f
        super.onDetachedFromWindow()
    }

    private companion object {
        const val TRIM_MIN_RANGE_MS = 80
        const val MAX_ZOOM = 8f
        const val DOUBLE_TAP_TIMEOUT = 300L
        const val DOUBLE_TAP_SLOP = 24f
    }
}
