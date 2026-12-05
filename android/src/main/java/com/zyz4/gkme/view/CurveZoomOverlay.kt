package com.zyz4.gkme.view

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import com.zyz4.gkme.R
import com.zyz4.gkme.easeOutQuint

/**
 * Full-screen enlarged curve editor with its control buttons.
 *
 * The curve is drawn as a square sized to the short screen edge and shares the vertical space
 * with the buttons, so the whole column fills the screen height. Add this as the last child of a
 * full-screen container (the layout global settings page or the activity content view); the
 * top-left 返回 button mirrors the sidebar 返回 button.
 */
class CurveZoomOverlay @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val curveEditor: CurveEditorView
    private val column: LinearLayout
    private var onCurveChanged: ((List<Float>?) -> Unit)? = null
    /** 退场动画进行中：对外立即视为已隐藏，避免返回键重复触发。 */
    private var hiding = false

    init {
        visibility = View.GONE
        background = ColorUtils.setAlphaComponent(Color.BLACK, 235).toDrawable()
        isClickable = true
        isFocusable = true

        val density = resources.displayMetrics.density
        column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            // Leave room at the top for the top-left 返回 button (same slot as the sidebar one).
            setPadding((16f * density).toInt(), (68f * density).toInt(), (16f * density).toInt(), (12f * density).toInt())
        }

        column.addView(TextView(context).apply {
            text = context.getString(R.string.i18n_sensitivity_curve)
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = (8f * density).toInt()
        })

        curveEditor = CurveEditorView(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        curveEditor.onPointsChanged = { list -> onCurveChanged?.invoke(list) }
        column.addView(curveEditor)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8f * density).toInt()
            }
        }
        val btnHeight = (48f * density).toInt()
        btnRow.addView(Button(context).apply {
            text = context.getString(R.string.i18n_delete_selected_point)
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1, TypedValue.COMPLEX_UNIT_SP)
            setBackgroundResource(R.drawable.button_flat)
            setOnClickListener { curveEditor.deleteSelected() }
        }, LinearLayout.LayoutParams(0, btnHeight, 1f).apply { rightMargin = (6f * density).toInt() })
        btnRow.addView(Button(context).apply {
            text = context.getString(R.string.i18n_reset_to_straight_line)
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1, TypedValue.COMPLEX_UNIT_SP)
            setBackgroundResource(R.drawable.button_flat)
            setOnClickListener {
                curveEditor.setFromFlatList(null)
                onCurveChanged?.invoke(null)
            }
        }, LinearLayout.LayoutParams(0, btnHeight, 1f))
        column.addView(btnRow)

        addView(column)

        // Added last so it sits on top and reliably receives the tap in its slot.
        addView(Button(context).apply {
            text = context.getString(R.string.i18n_back)
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            textSize = 13f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_back, 0, 0, 0)
            compoundDrawablePadding = (4f * density).toInt()
            background = ContextCompat.getColor(context, R.color.bg_surface).toDrawable()
            stateListAnimator = null
            setOnClickListener { hide() }
        }, LayoutParams(
            (120f * density).toInt(),
            (44f * density).toInt(),
            Gravity.TOP or Gravity.START,
        ).apply { topMargin = (16f * density).toInt() })
    }

    /** Shows the overlay seeded with [curve]; [onChanged] receives every edit including reset. */
    fun show(curve: List<Float>?, onChanged: (List<Float>?) -> Unit) {
        this.onCurveChanged = onChanged
        curveEditor.setFromFlatList(curve)
        hiding = false
        animate().cancel()
        column.animate().cancel()
        alpha = 0f
        visibility = View.VISIBLE
        column.scaleX = 0.96f
        column.scaleY = 0.96f
        // 淡入 + 轻微放大，和预览放大/设置浮层的节奏保持一致。
        animate()
            .alpha(1f)
            .setDuration(200L)
            .setInterpolator(easeOutQuint())
            .start()
        column.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(200L)
            .setInterpolator(easeOutQuint())
            .start()
    }

    /** Updates the displayed curve without changing visibility (mirrors the inline editor). */
    fun setCurve(curve: List<Float>?) {
        curveEditor.setFromFlatList(curve)
    }

    fun hide() {
        if (!isOverlayVisible) return
        hiding = true
        animate().cancel()
        column.animate().cancel()
        animate()
            .alpha(0f)
            .setDuration(150L)
            .setInterpolator(easeOutQuint())
            .withEndAction {
                visibility = View.GONE
                alpha = 1f
                column.scaleX = 1f
                column.scaleY = 1f
                hiding = false
            }
            .start()
        column.animate()
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(150L)
            .setInterpolator(easeOutQuint())
            .start()
    }

    val isOverlayVisible: Boolean get() = isVisible && !hiding
}
