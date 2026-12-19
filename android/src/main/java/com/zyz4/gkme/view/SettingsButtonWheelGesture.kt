package com.zyz4.gkme.view

import com.zyz4.gkme.model.SettingsButtonDirection
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/** 轮盘半径（px）：按屏幕短边比例计算并限制在 96dp–200dp，绘制与手势共用。 */
internal fun settingsButtonWheelRadius(width: Int, height: Int, density: Float): Float =
    (min(width, height).toFloat() * 0.30f).coerceIn(96f * density, 200f * density)

/**
 * 设置按钮轮盘的「计算中心跟随」手势状态（纯计算）。
 *
 * 用于计算方向的逻辑中心初始位于屏幕中心（与视觉上固定在屏幕中心的轮盘一致）；
 * 当手指滑出轮盘（到逻辑中心的距离超过半径）时，逻辑中心沿「中心 → 手指」方向平移，
 * 使手指始终位于轮盘内。这样手指相对逻辑中心的向量始终存在，即使设置按钮贴着屏幕
 * 边缘或角落，也能通过继续滑动改变方向并触发所有方向。视觉轮盘本身保持居中不动。
 */
internal class SettingsButtonWheelGesture(
    private val radius: Float,
    private val threshold: Float,
) {
    var centerX = 0f
        private set
    var centerY = 0f
        private set
    var fingerX = 0f
        private set
    var fingerY = 0f
        private set
    var direction: SettingsButtonDirection? = null
        private set

    /** 手指相对逻辑中心的偏移，用于在居中的视觉轮盘内绘制触点。 */
    val offsetX: Float get() = fingerX - centerX
    val offsetY: Float get() = fingerY - centerY

    fun reset(
        centerX: Float,
        centerY: Float,
        fingerX: Float,
        fingerY: Float,
        fourWay: Boolean,
    ) {
        this.centerX = centerX
        this.centerY = centerY
        update(fingerX, fingerY, fourWay)
    }

    fun update(
        fingerX: Float,
        fingerY: Float,
        fourWay: Boolean,
    ): SettingsButtonDirection? {
        this.fingerX = fingerX
        this.fingerY = fingerY
        var dx = fingerX - centerX
        var dy = fingerY - centerY
        val distance = hypot(dx, dy)
        if (distance > radius) {
            val scale = radius / distance
            dx *= scale
            dy *= scale
            // 把中心向手指方向推进，使手指刚好落在轮盘边缘。
            centerX = fingerX - dx
            centerY = fingerY - dy
        }
        val effectiveDistance = if (distance > radius) radius else distance
        direction = if (effectiveDistance < threshold) {
            null
        } else {
            resolveDirection(dx, dy, fourWay)
        }
        return direction
    }

    private fun resolveDirection(
        dx: Float,
        dy: Float,
        fourWay: Boolean,
    ): SettingsButtonDirection {
        // 屏幕坐标 y 向下，取反后 0° = 向右、90° = 向上。
        var angle = Math.toDegrees(atan2(-dy.toDouble(), dx.toDouble())).toFloat()
        if (angle < 0f) angle += 360f
        return SettingsButtonDirection.entries
            .filter { !fourWay || !it.diagonal }
            .minByOrNull { angleDistance(it.angleDeg, angle) }
            ?: SettingsButtonDirection.UP
    }

    private fun angleDistance(a: Float, b: Float): Float {
        val diff = abs(a - b) % 360f
        return if (diff > 180f) 360f - diff else diff
    }
}
