package com.zyz4.gkme.view

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.zyz4.gkme.R
import com.zyz4.gkme.SETTINGS_OPEN_DURATION
import com.zyz4.gkme.easeOutQuint
import com.zyz4.gkme.model.Macro
import com.zyz4.gkme.model.MacroEvent
import com.zyz4.gkme.model.MacroEventType
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 宏预览：只读展示整条宏。
 *
 * - 模拟量（摇杆 X/Y、扳机力度）绘制为曲线，每个通道一行；
 * - 数字量（按键、键盘、鼠标、触摸板）绘制为时间轴上的点：
 *   实心表示按下，空心表示松开，鼠标移动绘制为短竖线；
 * - 开启裁切模式后，可以用两侧把手选择要保留的区间，区间外会变暗。
 */
class MacroPreviewView(context: Context) : View(context) {

    private data class Lane(
        val type: MacroEventType,
        val code: Int,
        val trigger: Boolean,
        val label: String,
    )

    private enum class Handle { START, END }

    private var durationMs = 0
    private var events: List<MacroEvent> = emptyList()
    private val lanes = mutableListOf<Lane>()

    var trimEnabled: Boolean = false
        private set
    var trimStartMs: Int = 0
        private set
    var trimEndMs: Int = 0
        private set

    /** 拖动裁切把手时回调，参数为保留区间的起止毫秒。 */
    var onTrimChanged: ((startMs: Int, endMs: Int) -> Unit)? = null

    private var dragging: Handle? = null

    /** 揭示动画进度：0 = 只显示起点，1 = 显示整条宏。 */
    private var revealFraction = 1f
    private var revealAnimator: ValueAnimator? = null

    private val density = resources.displayMetrics.density
    private val padH = 14f * density
    private val padTop = 12f * density
    private val padBottom = 18f * density
    private val digitalHeight = 34f * density
    private val laneGap = 6f * density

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
    private val markerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val markerReleasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt()
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt()
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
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
    }

    private fun hasAnalog(type: MacroEventType, code: Int): Boolean =
        events.any { it.type == type && it.code == code }

    private fun hasDigital(): Boolean = events.any { it.type.isDigital() }

    private fun MacroEventType.isDigital(): Boolean = when (this) {
        MacroEventType.BUTTON,
        MacroEventType.KEY,
        MacroEventType.MOUSE_BUTTON,
        MacroEventType.MOUSE_MOVE,
        MacroEventType.TOUCHPAD -> true
        else -> false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = padH
        val right = width - padH
        val top = padTop
        val bottom = height - padBottom
        if (right <= left || bottom <= top) return

        val digitalVisible = hasDigital()
        val digitalH = if (digitalVisible) digitalHeight else 0f
        val analogBottom = bottom - digitalH - if (digitalVisible) laneGap else 0f
        val analogHeight = max(0f, analogBottom - top)

        if (durationMs <= 0 || events.isEmpty()) {
            canvas.drawText(
                context.getString(R.string.i18n_no_events),
                left,
                (top + bottom) / 2f,
                laneLabelPaint,
            )
            return
        }

        // 竖向网格。
        for (i in 0..4) {
            val x = left + (right - left) * i / 4f
            canvas.drawLine(x, top, x, bottom, gridPaint)
        }
        canvas.drawLine(left, top, left, bottom, axisPaint)
        canvas.drawLine(left, bottom, right, bottom, axisPaint)

        // 曲线和点在时间轴上从左向右渐次出现，呼应设置面板的揭示节奏。
        val reveal = revealFraction.coerceIn(0f, 1f)
        val clipped = reveal < 1f
        if (clipped) {
            canvas.save()
            canvas.clipRect(left, top, left + (right - left) * reveal, bottom)
        }

        lanes.forEachIndexed { index, lane ->
            val laneTop = top + analogHeight * index / lanes.size
            val laneBottom = top + analogHeight * (index + 1) / lanes.size
            drawLane(canvas, lane, left, right, laneTop + 2f * density, laneBottom - 2f * density)
        }

        if (digitalVisible) {
            val digitalTop = bottom - digitalH
            canvas.drawLine(left, digitalTop, right, digitalTop, gridPaint)
            drawDigitalMarkers(canvas, left, right, digitalTop, bottom)
        }

        if (clipped) canvas.restore()

        // 时间刻度。
        val baseline = bottom + 12f * density
        canvas.drawText(formatTime(0), left, baseline, timePaint)
        val endText = formatTime(durationMs)
        canvas.drawText(endText, right - timePaint.measureText(endText), baseline, timePaint)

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
        canvas.drawText(lane.label, left + 2f * density, top + 8f * density, laneLabelPaint)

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

    private fun drawDigitalMarkers(
        canvas: Canvas,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
    ) {
        val centerY = (top + bottom) / 2f
        val radius = 2.6f * density
        var lastMoveX = Float.NEGATIVE_INFINITY
        events.forEach { event ->
            if (!event.type.isDigital()) return@forEach
            val x = timeToX(event.timeMs, left, right)
            when (event.type) {
                MacroEventType.MOUSE_MOVE -> {
                    // 鼠标移动很密集，按像素合并，避免整条轴被涂满。
                    if (x - lastMoveX < 2.5f * density) return@forEach
                    lastMoveX = x
                    canvas.drawLine(x, centerY - 4f * density, x, centerY + 4f * density, tickPaint)
                }
                MacroEventType.TOUCHPAD -> {
                    val path = Path().apply {
                        moveTo(x, centerY - radius)
                        lineTo(x + radius, centerY + radius)
                        lineTo(x - radius, centerY + radius)
                        close()
                    }
                    canvas.drawPath(path, if (event.touch || event.click || event.contacts.isNotEmpty()) {
                        markerFillPaint
                    } else {
                        markerReleasePaint
                    })
                }
                MacroEventType.KEY -> {
                    val rect = RectF(x - radius, centerY - radius, x + radius, centerY + radius)
                    canvas.drawRect(rect, if (event.pressed) markerFillPaint else markerReleasePaint)
                }
                MacroEventType.MOUSE_BUTTON -> {
                    val path = Path().apply {
                        moveTo(x, centerY - radius)
                        lineTo(x + radius, centerY)
                        lineTo(x, centerY + radius)
                        lineTo(x - radius, centerY)
                        close()
                    }
                    canvas.drawPath(path, if (event.pressed) markerFillPaint else markerReleasePaint)
                }
                else -> {
                    canvas.drawCircle(
                        x,
                        centerY,
                        radius,
                        if (event.pressed) markerFillPaint else markerReleasePaint,
                    )
                }
            }
        }
    }

    private fun drawTrim(
        canvas: Canvas,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
    ) {
        val startX = timeToX(trimStartMs, left, right)
        val endX = timeToX(trimEndMs, left, right)
        if (startX > left) canvas.drawRect(left, top, startX, bottom, dimPaint)
        if (endX < right) canvas.drawRect(endX, top, right, bottom, dimPaint)

        canvas.drawLine(startX, top, startX, bottom, handlePaint)
        canvas.drawLine(endX, top, endX, bottom, handlePaint)

        val tabHalf = 4f * density
        val tabH = 16f * density
        canvas.drawRoundRect(
            RectF(startX - tabHalf, top - padTop, startX + tabHalf, top - padTop + tabH),
            tabHalf,
            tabHalf,
            handleTabPaint,
        )
        canvas.drawRoundRect(
            RectF(endX - tabHalf, top - padTop, endX + tabHalf, top - padTop + tabH),
            tabHalf,
            tabHalf,
            handleTabPaint,
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!trimEnabled || durationMs <= 0) return false
        val left = padH
        val right = width - padH
        if (right <= left) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 开始拖动时立即显示完整内容，避免把手落在尚未揭示的区域。
                revealAnimator?.cancel()
                revealAnimator = null
                revealFraction = 1f
                val startX = timeToX(trimStartMs, left, right)
                val endX = timeToX(trimEndMs, left, right)
                val startDistance = abs(event.x - startX)
                val endDistance = abs(event.x - endX)
                val threshold = 22f * density
                dragging = when {
                    startDistance <= threshold && startDistance <= endDistance -> Handle.START
                    endDistance <= threshold -> Handle.END
                    else -> null
                }
                if (dragging != null) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val handle = dragging ?: return false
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
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging == null) return false
                dragging = null
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun timeToX(timeMs: Int, left: Float, right: Float): Float {
        if (durationMs <= 0) return left
        return left + (right - left) * timeMs.coerceIn(0, durationMs).toFloat() / durationMs
    }

    private fun xToTime(x: Float, left: Float, right: Float): Int {
        if (right <= left) return 0
        val ratio = ((x - left) / (right - left)).coerceIn(0f, 1f)
        return (ratio * durationMs).roundToInt()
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
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            (180f * density).toInt()
        }
        setMeasuredDimension(width, max(height, (120f * density).toInt()))
    }

    override fun onDetachedFromWindow() {
        revealAnimator?.cancel()
        revealAnimator = null
        revealFraction = 1f
        super.onDetachedFromWindow()
    }

    private companion object {
        const val TRIM_MIN_RANGE_MS = 80
    }
}
