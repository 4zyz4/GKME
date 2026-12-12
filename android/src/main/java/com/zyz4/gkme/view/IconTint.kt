package com.zyz4.gkme.view

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.Drawable
import androidx.core.graphics.createBitmap

/**
 * 给手柄图标着色，同时保留图标自身的明暗与透明度。
 *
 * 图标在游戏内一律被视为绘制在黑色背景之上：
 * - 单色图标（形状本身只有一种亮度）用 [mono]，直接用所选颜色覆盖，源像素的透明度保持不变。
 * - 多明暗图标（如一体十字键、分享/触摸板网格图标的深色填充 + 灰色描边 + 半透明圆点）用
 *   [tint] 的 shaded 分支：先把图标合成到黑底上，再取合成后每个像素的亮度作为所选颜色的
 *   透明度。这样深色填充更透明、浅色描边更不透明，且原本半透明的部分也会按比例混合透明度。
 */
object IconTint {

    /** 单色图标：输出所选颜色，源像素的透明度（抗锯齿 + 半透明）保持不变。 */
    fun mono(color: Int): ColorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)

    /**
     * 按图标类型着色。[shaded] 为 true 时用「黑底 + 亮度作透明度」保留多明暗层次，
     * 否则用单色覆盖。
     */
    fun tint(icon: Drawable, color: Int, shaded: Boolean): Drawable =
        if (shaded) ShadedIconDrawable(icon, color) else icon.apply { colorFilter = mono(color) }

    /** 只更新已有图标的颜色，尽量复用位图与 drawable（LED 动画逐帧调用）。 */
    fun retint(icon: Drawable, color: Int) {
        when (icon) {
            is ShadedIconDrawable -> icon.setTintColor(color)
            else -> icon.colorFilter = mono(color)
        }
    }
}

/**
 * 把 [inner] 先绘制到黑色背景上，再按每个像素的亮度生成白色 + 透明度位图，并用
 * [PorterDuffColorFilter] 着色。这样换色时无需重新合成位图，适合 LED 动画逐帧刷新。
 */
private class ShadedIconDrawable(
    private val inner: Drawable,
    color: Int,
) : Drawable() {

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var bitmap: Bitmap? = null
    private var bitmapW = 0
    private var bitmapH = 0
    private var tintColor = color
    private var externalFilter: ColorFilter? = null

    init {
        updateFilter()
    }

    fun setTintColor(color: Int) {
        if (tintColor == color) return
        tintColor = color
        updateFilter()
        invalidateSelf()
    }

    private fun updateFilter() {
        paint.colorFilter = externalFilter ?: PorterDuffColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
    }

    override fun getIntrinsicWidth(): Int = inner.intrinsicWidth
    override fun getIntrinsicHeight(): Int = inner.intrinsicHeight
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) {
        externalFilter = cf
        updateFilter()
    }
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun draw(canvas: Canvas) {
        val w = bounds.width()
        val h = bounds.height()
        if (w <= 0 || h <= 0) return
        val bmp = ensureBitmap(w, h) ?: return
        canvas.drawBitmap(bmp, null, bounds, paint)
    }

    private fun ensureBitmap(w: Int, h: Int): Bitmap? {
        bitmap?.let { if (bitmapW == w && bitmapH == h) return it }
        val bmp = createBitmap(w, h)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        inner.setBounds(0, 0, w, h)
        inner.draw(c)

        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            // 与黑底合成后的感知亮度即所选颜色应使用的透明度；RGB 固定为白色，
            // 具体颜色由 paint 的 ColorFilter 在绘制时套用。
            val lum = (r * 299 + g * 587 + b * 114) / 1000
            pixels[i] = (lum shl 24) or 0x00FFFFFF
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        bitmap?.recycle()
        bitmap = bmp
        bitmapW = w
        bitmapH = h
        return bmp
    }
}
