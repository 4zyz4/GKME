package com.zyz4.gkme.view

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader

object ShapeImageUtil {
    private class CachedShader(
        val bitmap: Bitmap,
        val width: Float,
        val height: Float,
        val shader: BitmapShader,
    )

    /**
     * Paint → 最近一次构建的着色器。着色器只在位图或目标尺寸变化时重建，避免每个
     * onDraw 都 new BitmapShader/Matrix 并触发着色器编译。弱引用键不会持有控件。
     */
    private val shaderCache = java.util.WeakHashMap<Paint, CachedShader>()

    fun applyCenterCrop(paint: Paint, bitmap: Bitmap, targetW: Float, targetH: Float) {
        apply(paint, bitmap, targetW, targetH, centerCrop = true)
    }

    fun applyFitCenter(paint: Paint, bitmap: Bitmap, targetW: Float, targetH: Float) {
        apply(paint, bitmap, targetW, targetH, centerCrop = false)
    }

    private fun apply(
        paint: Paint,
        bitmap: Bitmap,
        targetW: Float,
        targetH: Float,
        centerCrop: Boolean,
    ) {
        val cached = synchronized(shaderCache) { shaderCache[paint] }
        if (cached != null && cached.bitmap === bitmap &&
            cached.width == targetW && cached.height == targetH
        ) {
            if (paint.shader !== cached.shader) paint.shader = cached.shader
            return
        }

        val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val sx = targetW / bitmap.width
        val sy = targetH / bitmap.height
        val scale = if (centerCrop) maxOf(sx, sy) else minOf(sx, sy)
        val dx = (targetW - bitmap.width * scale) / 2f
        val dy = (targetH - bitmap.height * scale) / 2f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        synchronized(shaderCache) {
            shaderCache[paint] = CachedShader(bitmap, targetW, targetH, shader)
        }
    }
}
