package com.zyz4.gkme

import com.zyz4.gkme.R
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.zyz4.gkme.model.ButtonPosition
import com.zyz4.gkme.model.DisplayMode
import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.model.GyroActivateMode
import com.zyz4.gkme.model.GyroBaseDirection
import com.zyz4.gkme.model.GyroCoordinateSystem
import com.zyz4.gkme.model.GyroMode
import com.zyz4.gkme.model.GyroOrientation
import com.zyz4.gkme.model.PhysicalStickSettings
import com.zyz4.gkme.model.PhysicalTouchpadSettings
import com.zyz4.gkme.view.FloatingEditorPanel
import com.zyz4.gkme.view.LayoutGlobalSettingsPanel
import com.zyz4.gkme.view.GamepadLayout
import com.zyz4.gkme.view.OverlapSelectionPopup
import com.zyz4.gkme.view.JoystickView
import com.zyz4.gkme.view.RotatableButton
import com.zyz4.gkme.view.CustomKeypadView
import com.zyz4.gkme.view.AutoHoldTokens
import com.zyz4.gkme.view.setControlPressed
import kotlin.math.roundToInt

private fun lastIndexOfUnderscore(s: String): Int = s.lastIndexOf('_')

// ── Floating Editor ──────────────────────────────────────

// Built lazily via `floatingEditor by lazy` so the ~1100-line panel is not
// constructed during startup.
internal fun MainActivity.createFloatingEditor(): FloatingEditorPanel {
    val a = this
    val contentRoot = a.findViewById<View>(android.R.id.content) as ViewGroup
    // 首次冷启动时 resources.displayMetrics 可能还是竖屏尺寸，浮窗会按错误方向排版。
    // 内容根视图已由 WMS 按当前窗口方向布局，优先用它的真实尺寸。
    val hostWidth = contentRoot.width.takeIf { it > 0 } ?: a.resources.displayMetrics.widthPixels
    val hostHeight = contentRoot.height.takeIf { it > 0 } ?: a.resources.displayMetrics.heightPixels
    return FloatingEditorPanel(a, hostWidth, hostHeight).apply {
        visibility = View.GONE
        gridColsProvider = { a.gamepadLayout.getGridCols() }
        editorListener = object : FloatingEditorPanel.EditorListener {
            override fun onSave() {
                a.viewModel.saveCurrentPreset(a.gamepadLayout.getPreset())
                a.gamepadLayout.exitEditMode()
                a.viewModel.updateEditMode(false)
                a.applyPreset(a.viewModel.currentPreset.value)
            }

            override fun onDiscard() {
                if (!a.gamepadLayout.hasUnsavedChanges()) {
                    a.discardLayoutEdits()
                    return
                }
                CustomDialog.showConfirm(a, getString(R.string.i18n_discard_changes), getString(R.string.i18n_discard_the_current_layout_changes),
                    positiveText = getString(R.string.i18n_discard), onPositive = {
                        a.discardLayoutEdits()
                    })
            }

            override fun onAddButton() {
                a.showAddButtonDialog()
            }

            override fun onDeleteButton(buttonId: String) {
                CustomDialog.showConfirm(a, getString(R.string.i18n_delete_control), getString(R.string.i18n_delete_this_control),
                    positiveText = getString(R.string.i18n_delete), onPositive = {
                        a.viewModel.clearKeyBlock("custom:$buttonId")
                        a.gamepadLayout.removeButtonPosition(buttonId)
                        a.floatingEditor.clearParameters()
                    })
            }

            override fun onClearSelection() {
                a.gamepadLayout.deselectButton()
            }

            override fun onDeleteSelected() {
                // settings 按钮不可删除，批量删除时跳过。
                val ids = a.gamepadLayout.selectedButtonIds
                    .filter { it != GamepadLayout.SETTINGS_BUTTON_ID }
                if (ids.isEmpty()) {
                    a.gamepadLayout.deselectButton()
                    a.floatingEditor.clearParameters()
                    return
                }
                CustomDialog.showConfirm(
                    a,
                    getString(R.string.i18n_delete_control),
                    getString(R.string.i18n_delete_selected_controls, ids.size),
                    positiveText = getString(R.string.i18n_delete),
                    onPositive = {
                        ids.forEach {
                            a.viewModel.clearKeyBlock("custom:$it")
                            a.gamepadLayout.removeButtonPosition(it)
                        }
                        a.gamepadLayout.deselectButton()
                        a.floatingEditor.clearParameters()
                    },
                )
            }

            override fun onButtonUpdated(buttonId: String, updated: ButtonPosition) {
                val current = a.gamepadLayout.currentButtons.find { it.id == buttonId }
                val merged = current?.let { cur ->
                    // While adjusting the follow-area the panel owns those values (seekbars,
                    // drag refresh). Otherwise the layout is authoritative for an already
                    // initialized area so a stale panel copy can't clobber in-canvas edits.
                    // When the area is still uninitialized we must accept the panel's init.
                    val keepArea = !a.gamepadLayout.isAdjustingFollowArea &&
                        cur.followAreaW > 0 && cur.followAreaH > 0
                    if (keepArea) {
                        updated.copy(
                            x = cur.x,
                            y = cur.y,
                            followAreaX = cur.followAreaX,
                            followAreaY = cur.followAreaY,
                            followAreaW = cur.followAreaW,
                            followAreaH = cur.followAreaH,
                        )
                    } else {
                        updated.copy(x = cur.x, y = cur.y)
                    }
                } ?: updated
                a.gamepadLayout.updateButtonPosition(buttonId, merged)
                val wasLinearTrigger = current?.linearTriggerEnabled == true
                val isLinearTrigger = merged.linearTriggerEnabled && setOf("btnLT", "btnRT").contains(merged.id.substringBefore("_"))
                if (wasLinearTrigger != isLinearTrigger) {
                    a.recreateViewForButton(buttonId, merged)
                } else {
                    a.updateButtonLabels(a.viewModel.settings.value.displayMode)
                }
            }

            override fun onPickOutputValues(buttonId: String, currentBits: List<Int>, onResult: (List<Int>) -> Unit) {
                a.showOutputValuePicker(currentBits, onResult = onResult)
            }
            override fun onPickBlockedKeys(buttonId: String, currentBits: List<Int>, onResult: (List<Int>) -> Unit) {
                a.showOutputValuePicker(
                    currentBits,
                    multiSelect = true,
                    title = a.getString(R.string.i18n_select_blocked_keys),
                    onResult = onResult,
                )
            }
            override fun onPickMacro(buttonId: String, currentMacroId: String?, onResult: (String?) -> Unit) {
                a.showMacroPicker(currentMacroId, onResult)
            }
            override fun macroName(macroId: String?): String =
                a.viewModel.macroById(macroId)?.name ?: a.getString(R.string.i18n_no_macro_selected)
            override fun onEnterFollowAreaAdjust(buttonId: String) {
                a.floatingEditor.isAdjustingFollowArea = true
                a.gamepadLayout.enterFollowAreaAdjust(buttonId)
            }

            override fun onExitFollowAreaAdjust() {
                a.floatingEditor.isAdjustingFollowArea = false
                a.gamepadLayout.exitFollowAreaAdjust()
                // Re-show the joystick's parameters
                val pos = a.gamepadLayout.currentButtons.find { it.id == a.gamepadLayout.selectedButtonId }
                if (pos != null) {
                    a.floatingEditor.showParameters(a.gamepadLayout.selectedButtonId!!, pos)
                }
            }

            override fun onOpacityPreviewStart(buttonId: String, isIdle: Boolean) {
                a.gamepadLayout.setOpacityPreview(buttonId, isIdle, true)
            }

override fun onOpacityPreviewEnd(buttonId: String) {
                    a.gamepadLayout.setOpacityPreview(buttonId, true, false)
                }

            override fun onEnterGlobalGyroSettings() {
                a.showLayoutGlobalSettings()
            }

            override fun onExitGlobalGyroSettings() {
                a.hideLayoutGlobalSettings()
            }

            override fun onEnlargeCurve(curve: List<Float>?, onChanged: (List<Float>?) -> Unit) {
                a.showCurveZoom(curve, onChanged)
            }
        }
    }.also { panel ->
        contentRoot.addView(
            panel,
            FrameLayout.LayoutParams(
                (hostWidth * 0.4f).toInt(),
                (hostHeight * 0.8f).toInt()
            )
        )
    }
}

// ── 重叠控件澄清选择 ─────────────────────────────────────

/**
 * 编辑模式下轻点重叠控件时，在触点附近弹出候选列表（自顶向下）。
 * 点选候选项后才切换选中状态并刷新参数面板；点击外部关闭则保持原选择。
 */
internal fun MainActivity.showOverlapSelectionPicker(candidateIds: List<String>, x: Float, y: Float) {
    if (candidateIds.isEmpty()) return
    val a = this
    val popup = a.overlapSelectionPopup ?: OverlapSelectionPopup(a.gamepadLayout).also {
        a.overlapSelectionPopup = it
    }
    popup.show(
        items = candidateIds.map { id -> OverlapSelectionPopup.Item(id, a.overlapPickerLabel(id)) },
        x = x,
        y = y,
    ) { id ->
        a.gamepadLayout.setSelectedButton(id)
    }
}

/** 澄清选择器里的控件名：自定义控件优先用自定义文本，重名控件用 id 后缀区分。 */
private fun MainActivity.overlapPickerLabel(buttonId: String): String {
    val pos = gamepadLayout.currentButtons.find { it.id == buttonId }
    val base = buttonId.substringBefore("_")
    val customName = pos?.takeIf { it.isCustom }?.customText?.takeIf { it.isNotBlank() }
    val name = when {
        customName != null -> customName
        base == GamepadLayout.SETTINGS_BUTTON_ID -> getString(R.string.i18n_settings_button)
        else -> allControls.find { it.baseId == base }?.let { getString(it.nameRes) } ?: base
    }
    val suffix = parseSuffix(buttonId)
    return if (suffix != null) "$name $suffix" else name
}

internal fun MainActivity.dismissOverlapSelectionPicker() {
    overlapSelectionPopup?.dismiss()
}

// ── Layout global settings (full-screen page) ────────────

internal fun MainActivity.createGlobalSettingsPanel(): LayoutGlobalSettingsPanel {
    val a = this
    return LayoutGlobalSettingsPanel(a).apply {
        visibility = View.GONE
        listener = object : LayoutGlobalSettingsPanel.Listener {
            override fun onClose() {
                a.hideLayoutGlobalSettings()
            }

            override fun onGyroOrientationChanged(orientation: GyroOrientation?) {
                val updated = a.gamepadLayout.getPreset().copy(gyroOrientation = orientation)
                a.gamepadLayout.loadPreset(updated)
                a.viewModel.updatePresetButtons(updated)
                a.viewModel.currentPresetGyroOrientation = orientation
            }

            override fun onGyroBaseDirectionChanged(direction: GyroBaseDirection) {
                a.viewModel.updateGyroBaseDirection(direction)
            }

            override fun onGyroCoordinateSystemChanged(coordinateSystem: GyroCoordinateSystem) {
                a.viewModel.updateGyroCoordinateSystem(coordinateSystem)
            }

            override fun onGyroModeChanged(mode: GyroMode) {
                val preset = a.gamepadLayout.currentGyroPreset.copy(gyroMode = mode)
                a.gamepadLayout.loadPreset(preset)
                a.viewModel.updatePresetButtons(preset)
                a.viewModel.updateGyroMode(mode)
            }

            override fun onGyroModeSensitivityChanged(value: Int) {
                val preset = a.gamepadLayout.currentGyroPreset.copy(gyroModeSensitivity = value)
                a.gamepadLayout.loadPreset(preset)
                a.viewModel.updatePresetButtons(preset)
                a.viewModel.updateGyroModeSensitivity(value)
            }

            override fun onGyroDeadZoneChanged(value: Int) {
                val preset = a.gamepadLayout.currentGyroPreset.copy(gyroDeadZone = value)
                a.gamepadLayout.loadPreset(preset)
                a.viewModel.updatePresetButtons(preset)
                a.viewModel.updateGyroDeadZone(value)
            }

            override fun onGyroReverseDeadZoneChanged(value: Int) {
                val preset = a.gamepadLayout.currentGyroPreset.copy(gyroReverseDeadZone = value)
                a.gamepadLayout.loadPreset(preset)
                a.viewModel.updatePresetButtons(preset)
                a.viewModel.updateGyroReverseDeadZone(value)
            }

            override fun onGyroStickCurveChanged(curve: List<Float>?) {
                val preset = a.gamepadLayout.currentGyroPreset.copy(gyroStickCurve = curve)
                a.gamepadLayout.loadPreset(preset)
                a.viewModel.updatePresetButtons(preset)
                a.viewModel.updateGyroStickCurve(curve)
            }

            override fun onGyroActivateModeChanged(mode: GyroActivateMode) {
                val preset = a.gamepadLayout.currentGyroPreset.copy(gyroActivateMode = mode)
                a.gamepadLayout.loadPreset(preset)
                a.viewModel.updatePresetButtons(preset)
                a.viewModel.updateGyroActivateMode(mode)
            }

            override fun onPopulatePhysicalMapping(container: LinearLayout) {
                a.populatePhysicalMapping(container)
            }

            override fun onPopulateVolumeMapping(container: LinearLayout) {
                a.populateVolumeMapping(container)
            }

            override fun onPhysicalStickSettingsChanged(left: PhysicalStickSettings, right: PhysicalStickSettings) {
                a.gamepadLayout.setPhysicalStickSettings(left, right)
                a.viewModel.updatePresetButtons(a.gamepadLayout.getPreset())
            }

            override fun onPickPhysicalStickOutputs(currentBits: List<Int>, onResult: (List<Int>) -> Unit) {
                a.showOutputValuePicker(currentBits, onResult = onResult)
            }

            override fun onPhysicalTouchpadSettingsChanged(settings: PhysicalTouchpadSettings) {
                a.gamepadLayout.setPhysicalTouchpadSettings(settings)
                a.viewModel.updatePresetButtons(a.gamepadLayout.getPreset())
            }

            override fun onGridSettingsChanged(useGrid: Boolean, density: Int) {
                a.gamepadLayout.setGridSettings(useGrid, density)
                a.viewModel.updatePresetButtons(a.gamepadLayout.getPreset())
            }

            override fun onGridDensityDragStart() {
                a.gamepadLayout.beginGridSettingsDrag()
            }

            override fun onGridDensityDragEnd() {
                a.gamepadLayout.endGridSettingsDrag()
            }
        }
    }.also { panel ->
        (a.findViewById<View>(android.R.id.content) as ViewGroup).addView(
            panel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }
}

internal fun MainActivity.isLayoutGlobalSettingsVisible(): Boolean =
    layoutGlobalSettingsPanel?.visibility == View.VISIBLE

internal fun MainActivity.showLayoutGlobalSettings() {
    val a = this
    val panel = a.layoutGlobalSettingsPanel ?: createGlobalSettingsPanel().also { a.layoutGlobalSettingsPanel = it }
    a.floatingEditor.showingGlobalSettings = true
    a.floatingEditor.updateActionButtonsVisibility()
    a.floatingEditor.hideAnimated(LayoutGlobalSettingsPanel.SHOW_DURATION_MS)
    a.gamepadLayout.deselectButton()
    a.gamepadLayout.blockSelectionForGlobalSettings = true
    val settings = a.viewModel.settings.value
    panel.showForPreset(
        a.gamepadLayout.currentGyroPreset,
        settings.gyroBaseDirection,
        settings.gyroCoordinateSystem,
    )
}

internal fun MainActivity.hideLayoutGlobalSettings() {
    val a = this
    val panel = a.layoutGlobalSettingsPanel ?: return
    a.gamepadLayout.blockSelectionForGlobalSettings = false
    a.floatingEditor.showingGlobalSettings = false
    a.floatingEditor.updateActionButtonsVisibility()
    a.floatingEditor.showAnimated(LayoutGlobalSettingsPanel.HIDE_DURATION_MS)
    panel.hide()
}

// ── Enlarged curve editor (joystick sensitivity curve) ───

internal fun MainActivity.showCurveZoom(curve: List<Float>?, onChanged: (List<Float>?) -> Unit) {
    val a = this
    val overlay = a.curveZoomOverlay ?: com.zyz4.gkme.view.CurveZoomOverlay(a).also {
        (a.findViewById<View>(android.R.id.content) as ViewGroup).addView(
            it,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        a.curveZoomOverlay = it
    }
    overlay.show(curve, onChanged)
}

internal fun MainActivity.hideCurveZoom() {
    curveZoomOverlay?.hide()
}

internal fun MainActivity.isCurveZoomVisible(): Boolean =
    curveZoomOverlay?.isOverlayVisible == true

internal fun MainActivity.getPreviewText(entry: CtrlEntry, mode: DisplayMode): String? {
    return when (entry.baseId) {
        "btnA" -> when (mode) { DisplayMode.XBOX -> "A"; DisplayMode.SWITCH -> "B"; else -> null }
        "btnB" -> when (mode) { DisplayMode.XBOX -> "B"; DisplayMode.SWITCH -> "A"; else -> null }
        "btnX" -> when (mode) { DisplayMode.XBOX -> "X"; DisplayMode.SWITCH -> "Y"; else -> null }
        "btnY" -> when (mode) { DisplayMode.XBOX -> "Y"; DisplayMode.SWITCH -> "X"; else -> null }
        "btnLB" -> when (mode) { DisplayMode.XBOX -> "LB"; DisplayMode.PLAYSTATION -> "L1"; DisplayMode.SWITCH -> "L" }
        "btnRB" -> when (mode) { DisplayMode.XBOX -> "RB"; DisplayMode.PLAYSTATION -> "R1"; DisplayMode.SWITCH -> "R" }
        "btnLT" -> when (mode) { DisplayMode.XBOX -> "LT"; DisplayMode.PLAYSTATION -> "L2"; DisplayMode.SWITCH -> "ZL" }
        "btnRT" -> when (mode) { DisplayMode.XBOX -> "RT"; DisplayMode.PLAYSTATION -> "R2"; DisplayMode.SWITCH -> "ZR" }
        "btnSelect" -> when (mode) { DisplayMode.PLAYSTATION -> "SHARE"; else -> null }
        "btnMenu" -> when (mode) { DisplayMode.PLAYSTATION -> "OPTION"; else -> null }
        "btnLS" -> "L"
        "btnRS" -> "R"
        "btnMouseLMB" -> "LMB"
        "btnMouseRMB" -> "RMB"
        "btnMouseMMB" -> "MMB"
        "btnMouseBack" -> "BACK"
        "btnMouseForward" -> "FWD"
        "btnCustomCircle", "btnCustomRect" -> ButtonPosition.CUSTOM_BUTTON_DEFAULT_TEXT
        "btnMacroCircle", "btnMacroRect" -> "M"
        else -> null
    }
}

internal fun MainActivity.getPreviewIcon(entry: CtrlEntry, mode: DisplayMode): Int {
    val text = getPreviewText(entry, mode)
    if (text != null) {
        return when (entry.baseId) {
            "btnLB", "btnRB", "btnLT", "btnRT" -> R.drawable.button_rounded_rect
            "btnCustomRect", "btnMacroRect", "btnMouseLMB", "btnMouseRMB", "btnMouseMMB", "btnMouseBack", "btnMouseForward" -> R.drawable.button_rounded_rect
            else -> R.drawable.button_circle
        }
    }
    return when (entry.baseId) {
        "btnA" -> R.drawable.btn_ps_cross
        "btnB" -> R.drawable.btn_ps_circle
        "btnX" -> R.drawable.btn_ps_square
        "btnY" -> R.drawable.btn_ps_triangle
        "btnSelect" -> when (mode) { DisplayMode.XBOX -> R.drawable.btn_select_xbox; DisplayMode.SWITCH -> R.drawable.btn_select_switch; else -> R.drawable.button_circle }
        "btnMenu" -> when (mode) { DisplayMode.XBOX -> R.drawable.btn_menu_xbox; DisplayMode.SWITCH -> R.drawable.btn_menu_switch; else -> R.drawable.button_circle }
        "btnHome" -> when (mode) { DisplayMode.XBOX -> R.drawable.ic_home_xbox; DisplayMode.PLAYSTATION -> R.drawable.ic_home_playstation; else -> R.drawable.ic_home }
        "btnShare" -> when (mode) { DisplayMode.XBOX -> R.drawable.ic_share_xbox; DisplayMode.SWITCH -> R.drawable.ic_screenshot_switch; else -> R.drawable.ic_touchpad_grid }
        "btnLS" -> R.drawable.ic_ls
        "btnRS" -> R.drawable.ic_rs
        "customKeypad" -> R.drawable.ic_custom_keypad
        else -> entry.icon
    }
}

/**
 * 自定义按键盘在「添加控件」对话框里的预览图标：圆盘 + 四向罗盘字母 N/E/S/W。
 * 矢量 drawable 无法绘制文字，这里用 View 动态绘制，替代 [R.drawable.ic_custom_keypad]。
 */
private fun createKeypadPreviewView(context: android.content.Context, sizePx: Int): View =
    object : View(context) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF2A2A2A.toInt()
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF666666.toInt()
            style = Paint.Style.STROKE
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF666666.toInt()
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(cx, cy) * 0.92f
            strokePaint.strokeWidth = r * 0.08f

            canvas.drawCircle(cx, cy, r, fillPaint)
            canvas.drawCircle(cx, cy, r, strokePaint)

            // 中心方块 + 四角对角分隔线（与 ic_custom_keypad 一致）。
            val half = r * 0.4f
            canvas.drawRect(cx - half, cy - half, cx + half, cy + half, strokePaint)
            val d = half * 1.4142f
            canvas.drawLine(cx - half, cy - half, cx - d, cy - d, strokePaint)
            canvas.drawLine(cx + half, cy - half, cx + d, cy - d, strokePaint)
            canvas.drawLine(cx - half, cy + half, cx - d, cy + d, strokePaint)
            canvas.drawLine(cx + half, cy + half, cx + d, cy + d, strokePaint)

            // 四向方位字母：N 上 / E 右 / S 下 / W 左。
            textPaint.textSize = r * 0.42f
            val baseline = -(textPaint.ascent() + textPaint.descent()) / 2f
            val ring = (half + r) / 2f
            canvas.drawText("N", cx, cy - ring + baseline, textPaint)
            canvas.drawText("E", cx + ring, cy + baseline, textPaint)
            canvas.drawText("S", cx, cy + ring + baseline, textPaint)
            canvas.drawText("W", cx - ring, cy + baseline, textPaint)
        }
    }.apply { layoutParams = LinearLayout.LayoutParams(sizePx, sizePx) }

private data class DialogGridMetrics(val dialogWidth: Int, val cols: Int, val cellWidth: Int)

/**
 * 「添加控件」与「选择输出」对话框共用同一套栅格尺寸：列数按对话框可用宽度自适应，
 * 避免固定 6 列在竖屏 / 窄屏上超出对话框、右侧控件被裁掉。
 */
private fun dialogGridMetrics(context: android.content.Context): DialogGridMetrics {
    val dm = context.resources.displayMetrics
    val dialogWidth = minOf((dm.widthPixels * 0.85f).toInt(), (700f * dm.density).toInt())
    val gap = (6f * dm.density).toInt()
    // 扣除对话框根布局（24dp × 2）、内容容器（12dp × 2）与栅格自身（12dp × 2）的水平内边距。
    val available = dialogWidth - (96f * dm.density).toInt()
    // 单个格子至少容纳 48dp 图标 + 左右 6dp 内边距。
    val minCell = (64f * dm.density).toInt()
    val cols = maxOf(1, (available + gap) / (minCell + gap))
    val cellWidth = (available - gap * (cols - 1)) / cols
    return DialogGridMetrics(dialogWidth, cols, cellWidth)
}

internal fun MainActivity.showAddButtonDialog() {
    val a = this
    val density = a.resources.displayMetrics.density
    val iconSize = (48f * density).toInt()
    val mode = a.viewModel.settings.value.displayMode
    val gridMetrics = dialogGridMetrics(a)
    val dialogW = gridMetrics.dialogWidth
    val cols = gridMetrics.cols
    val cellW = gridMetrics.cellWidth

// Categorize controls
    val gamepadControls = allControls.filter {
        val base = it.baseId
        !base.startsWith("btnMouse") && base != "mousepad" &&
            base != "btnCustomCircle" && base != "btnCustomRect" && base != "customKeypad" &&
            base != "btnMacroCircle" && base != "btnMacroRect" && !it.isKeyboard && !it.isMacro
    }
    val mouseControls = allControls.filter { it.baseId.startsWith("btnMouse") || it.baseId == "mousepad" }
    val customControls = allControls.filter {
        it.baseId in listOf("btnCustomCircle", "btnCustomRect", "customKeypad", "btnMacroCircle", "btnMacroRect")
    }
    val keyboardControls = allControls.filter { it.isKeyboard }

    fun createPreviewView(entry: CtrlEntry): View {
        val wrapper = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setOnClickListener { a.addDialog?.dismiss(); a.addControl(entry) }
            isClickable = true
            isFocusable = true
            setPadding((6f * density).toInt(), (6f * density).toInt(), (6f * density).toInt(), (6f * density).toInt())
        }
        val text = a.getPreviewText(entry, mode)
        val labelText = getString(entry.nameRes)
        if (text != null) {
            if (entry.baseId in listOf("btnLS", "btnRS")) {
                val fl = FrameLayout(a).apply {
                    setBackgroundResource(R.drawable.button_circle)
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
                }
                val iconId = if (entry.baseId == "btnLS") R.drawable.ic_ls else R.drawable.ic_rs
                ImageView(a).apply {
                    setImageResource(iconId)
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    )
                }.also { fl.addView(it) }
                TextView(a).apply {
                    this.text = text
                    setTextColor(-0x333334)
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER
                    )
                }.also { fl.addView(it) }
                wrapper.addView(fl)
            } else {
                val btn = Button(a).apply {
                    this.text = text
                    setTextColor(-0x333334)
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setBackgroundResource(a.getPreviewIcon(entry, mode))
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
                    isClickable = false
                }
                wrapper.addView(btn)
            }
        } else if (entry.isJoystick) {
            val jl = if (entry.baseId.startsWith("left")) "L" else "R"
            val jv = object : View(a) {
                private val outerP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -0xdddddd; style = Paint.Style.FILL }
                private val outerS = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -0xaaaaab; style = Paint.Style.STROKE; strokeWidth = 2f }
                private val innerP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -0xaaaaab; style = Paint.Style.FILL }
                private val innerS = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -0x888889; style = Paint.Style.STROKE; strokeWidth = 1.5f }
                private val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -0x555556; textAlign = Paint.Align.CENTER }
                override fun onDraw(canvas: Canvas) {
                    val cx = width / 2f; val cy = height / 2f
                    val r = minOf(cx, cy)
                    val kr = r * 0.32f
                    canvas.drawCircle(cx, cy, r, outerP)
                    canvas.drawCircle(cx, cy, r, outerS)
                    canvas.drawCircle(cx, cy, kr, innerP)
                    canvas.drawCircle(cx, cy, kr, innerS)
                    lp.textSize = kr * 1.1f
                    val textY = cy - (lp.ascent() + lp.descent()) / 2f
                    canvas.drawText(jl, cx, textY, lp)
                }
            }
            jv.layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            wrapper.addView(jv)
        } else if (entry.isTouchpad) {
            val iv = ImageView(a).apply {
                setImageResource(a.getPreviewIcon(entry, mode))
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            }
            wrapper.addView(iv)
        } else if (entry.isKeypad) {
            wrapper.addView(createKeypadPreviewView(a, iconSize))
        } else if (entry.isMousepad) {
            val iv = ImageView(a).apply {
                setImageResource(a.getPreviewIcon(entry, mode))
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            }
            wrapper.addView(iv)
        } else if (entry.isKeyboard) {
            val btn = Button(a).apply {
                this.text = BitNameMapper.getKeyboardPreviewText(entry.keyboardKeyCode)
                setTextColor(-0x333334)
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setBackgroundResource(R.drawable.button_rounded_rect)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
                isClickable = false
            }
            wrapper.addView(btn)
        } else {
            val iv = ImageView(a).apply {
                setImageResource(a.getPreviewIcon(entry, mode))
                if (!entry.isDpadPad) setBackgroundResource(R.drawable.button_circle)
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            }
            wrapper.addView(iv)
        }
        val label = TextView(a)
        label.text = labelText
        label.setTextColor(-0x333334)
        label.textSize = 10f
        label.gravity = Gravity.CENTER
        wrapper.addView(label)
        return wrapper
    }

    fun buildGrid(controls: List<CtrlEntry>): View {
        val grid = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12f * density).toInt(), (12f * density).toInt(), (12f * density).toInt(), (12f * density).toInt())
        }
        controls.chunked(cols).forEach { rowItems ->
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            rowItems.forEach { entry ->
                row.addView(createPreviewView(entry), LinearLayout.LayoutParams(cellW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (rowItems.indexOf(entry) < rowItems.lastIndex) rightMargin = (6f * density).toInt()
                })
            }
            grid.addView(row)
        }
        return grid
    }

    // Tab layout
    val content = NestedScrollView(a)
    val contentLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((12f * density).toInt(), 0, (12f * density).toInt(), (12f * density).toInt())
    }

    val tabRow = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        gravity = Gravity.CENTER
    }

    var selectedIndex = 0
    val tabLabels = arrayOf(getString(R.string.i18n_gamepad), getString(R.string.i18n_mouse), getString(R.string.i18n_keyboard), getString(R.string.i18n_custom))
    val tabViews = arrayOfNulls<TextView>(4)
    val tabDatas = arrayOf(gamepadControls, mouseControls, keyboardControls, customControls)

    // Page container - defined before updateTabs so the lambda can reference it
    val pageContainer = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
    }

    // Pre-build pages first so pageViews is available in updateTabs lambda
    val pageViews = arrayOfNulls<View>(4)
    for (i in tabDatas.indices) {
        pageViews[i] = buildGrid(tabDatas[i])
    }
    pageViews[0]?.let { pageContainer.addView(it) }

    fun updateTabs() {
        tabRow.removeAllViews()
        for (i in tabLabels.indices) {
            val tab = TextView(a).apply {
                text = tabLabels[i]
                setTextColor(if (i == selectedIndex) -0x1 else -0x666667)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setBackgroundResource(if (i == selectedIndex) R.drawable.bg_chip_selected else R.drawable.bg_chip)
                setPadding((16f * density).toInt(), (6f * density).toInt(), (16f * density).toInt(), (6f * density).toInt())
                setOnClickListener {
                    if (it != this) return@setOnClickListener
                    selectedIndex = i
                    pageContainer.removeAllViews()
                    pageViews[i]?.let { pageContainer.addView(it) }
                    // Re-render tabs to update selected style
                    updateTabs()
                }
            }
            tabViews[i] = tab
            tabRow.addView(tab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i < tabLabels.lastIndex) rightMargin = (8f * density).toInt()
            })
        }
    }

    updateTabs()
    contentLayout.addView(tabRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = (8f * density).toInt()
        bottomMargin = (8f * density).toInt()
    })

    contentLayout.addView(pageContainer)
    content.addView(contentLayout)

    a.addDialog = CustomDialog.showCustomView(a, getString(R.string.i18n_add_control), content, dialogW, negativeText = getString(R.string.i18n_cancel), scrollable = true)
}

@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.addControl(entry: CtrlEntry) {
    val a = this
    val id = "${entry.baseId}_${a.addCounter++}"
    val view: View = when {
        entry.useImageButton -> ImageButton(a).apply {
            this.id = View.generateViewId(); tag = id
            setBackgroundResource(R.drawable.button_circle)
            setImageResource(entry.icon)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        entry.isJoystick -> JoystickView(a).apply {
            this.id = View.generateViewId(); tag = id
            val isLeft = entry.baseId == "leftJoystick"
            val clickBit = if (isLeft) GamepadState.L3 else GamepadState.R3
            label = if (isLeft) "L" else "R"
            onStickClickDown = { a.viewModel.onButtonDown(clickBit); a.viewModel.triggerHapticPress() }
            onStickClickUp = { a.viewModel.onButtonUp(clickBit); a.viewModel.triggerHapticRelease() }
            onStickMoved = { sx, sy -> if (isLeft) a.viewModel.onLeftStick(sx, sy) else a.viewModel.onRightStick(sx, sy) }
            onVisualChanged = { nx, ny -> a.gamepadLayout.mirrorJoystickVisual(this, nx, ny) }
            doubleClickEnable = true
        }
        entry.isTouchpad -> {
            val tp = FrameLayout(a).apply {
                this.id = View.generateViewId(); tag = id
                setBackgroundResource(R.drawable.center_rect)
            }
            val label = TextView(a).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
                setTextColor(-0x6699999a)
                textSize = 11f
            }
            tp.addView(label)
            label.text = a.viewModel.connectionState.value.statusText
            a.touchpadLabels.add(label)
            a.setupTouchpadView(tp)
            tp
        }
        entry.isMousepad -> {
            val mp = FrameLayout(a).apply {
                this.id = View.generateViewId(); tag = id
                setBackgroundResource(R.drawable.center_rect)
            }
            val label = TextView(a).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
                setTextColor(-0x6699999a)
                textSize = 11f
            }
            mp.addView(label)
            label.text = a.viewModel.connectionState.value.statusText
            a.mousepadLabels.add(label)
            a.setupMousepadView(mp)
            mp
        }
        entry.isDpadPad -> a.createDpadPadView(id)
        entry.isKeypad -> a.createCustomKeypadView(id)
        entry.isKeyboard -> {
            val btn = if (!entry.lockAspect) RotatableButton(a) else Button(a)
            btn.apply {
                this.id = View.generateViewId(); tag = id
                text = BitNameMapper.getKeyboardPreviewText(entry.keyboardKeyCode, a.viewModel.keyboardShiftActive.value)
                setAllCaps(false)
                setTextColor(-0x333334); textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setBackgroundResource(R.drawable.button_rounded_rect)
                gravity = Gravity.CENTER
                enableAutoFitButtonText(20f)
            }
            btn
        }
        entry.isCustom -> {
            val btn = if (!entry.lockAspect) RotatableButton(a) else Button(a)
            btn.apply {
                this.id = View.generateViewId(); tag = id
                text = ButtonPosition.CUSTOM_BUTTON_DEFAULT_TEXT
                setAllCaps(false)
                setTextColor(-0x333334); textSize = 20f
                setTypeface(null, Typeface.BOLD)
                setBackgroundResource(entry.bgRes)
                gravity = Gravity.CENTER
                enableAutoFitButtonText(20f)
            }
            btn
        }
        entry.baseId.startsWith("btnMouse") -> com.zyz4.gkme.view.RotatableButton(a).apply {
            this.id = View.generateViewId(); tag = id
            text = when (entry.baseId) {
                "btnMouseLMB" -> "LMB"
                "btnMouseRMB" -> "RMB"
                "btnMouseMMB" -> "MMB"
                "btnMouseBack" -> "BACK"
                "btnMouseForward" -> "FWD"
                else -> getString(entry.nameRes)
            }
            setAllCaps(false)
            setTextColor(-0x333334); textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(R.drawable.button_rounded_rect)
            gravity = Gravity.CENTER
            enableAutoFitButtonText(20f)
        }
        !entry.lockAspect -> RotatableButton(a).apply {
            this.id = View.generateViewId(); tag = id
            setTextColor(-0x333334); textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(entry.bgRes)
            gravity = Gravity.CENTER
            enableAutoFitButtonText(20f)
        }
        else -> Button(a).apply {
            this.id = View.generateViewId(); tag = id
            setTextColor(-0x333334); textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(entry.bgRes)
            gravity = Gravity.CENTER
            enableAutoFitButtonText(20f)
        }
    }

    // Add both the view and position together using post to ensure they are processed
    // in the same layout pass, avoiding a layout request where only the view exists.
    val mouseTexts = mapOf(
        "btnMouseLMB" to "LMB",
        "btnMouseRMB" to "RMB",
        "btnMouseMMB" to "MMB",
        "btnMouseBack" to "BACK",
        "btnMouseForward" to "FWD",
    )
    val cols = a.gamepadLayout.getGridCols()
    val gridScale = cols.toFloat() / GamepadLayout.GRID_COLS
    val entryW = (entry.w * gridScale).roundToInt().coerceAtLeast(1)
    val entryH = (entry.h * gridScale).roundToInt().coerceAtLeast(1)
    val defaultX = (50 * gridScale).roundToInt()
    val defaultY = (20 * gridScale).roundToInt()
    val pos = if (entry.isKeypad) {
        ButtonPosition(
            id = id, x = defaultX, y = defaultY,
            width = entryW, height = entryH,
            lockAspect = entry.lockAspect,
            isCustom = entry.isCustom,
            isKeypad = entry.isKeypad,
            keypadTexts = ButtonPosition.KEYPAD_DEFAULT_TEXTS,
            keypadBits = ButtonPosition.KEYPAD_DEFAULT_BITS,
            roundShape = false,
        )
    } else if (entry.isKeyboard) {
        val existingKeyboardPositions = a.gamepadLayout.currentButtons.filter { it.isKeyboard }
        var newX = defaultX
        var newY = defaultY
        for (kp in existingKeyboardPositions) {
            if (kp.x + kp.width > newX && kp.x < newX + entryW && kp.y + kp.height > newY && kp.y < newY + entryH) {
                newX += entryW + 1
                if (newX + entryW > cols) {
                    newX = defaultX
                    newY += entryH + 1
                }
            }
        }
        ButtonPosition(
            id = id, x = newX, y = newY.coerceIn(0, (cols - entryH).coerceAtLeast(0)),
            width = entryW, height = entryH,
            lockAspect = entry.lockAspect,
            isCustom = entry.isCustom,
            isKeyboard = entry.isKeyboard,
            customText = getString(R.string.i18n_keyboard),
            customBits = emptyList(),
            roundShape = false,
        )
    } else {
        val existingSameBase = a.gamepadLayout.currentButtons.filter { it.id.substringBefore("_") == entry.baseId }
        var newX = defaultX
        var newY = defaultY
        for (bp in existingSameBase) {
            if (bp.x + bp.width > newX && bp.x < newX + entryW && bp.y + bp.height > newY && bp.y < newY + entryH) {
                newX += entryW + 1
                if (newX + entryW > cols) {
                    newX = defaultX
                    newY += entryH + 1
                }
            }
        }
        ButtonPosition(
            id = id, x = newX, y = newY.coerceIn(0, (cols - entryH).coerceAtLeast(0)),
            width = entryW, height = entryH,
            lockAspect = entry.lockAspect,
            isCustom = entry.isCustom,
            isMacro = entry.isMacro,
            customText = when {
                entry.isMacro -> ButtonPosition.MACRO_BUTTON_DEFAULT_TEXT
                else -> mouseTexts[entry.baseId] ?: ButtonPosition.CUSTOM_BUTTON_DEFAULT_TEXT
            },
            customBits = if (entry.isCustom) emptyList() else listOfNotNull(a.getBitForEntry(entry)),
            roundShape = entry.baseId == "btnCustomCircle" || entry.baseId == "btnMacroCircle",
        )
    }

    a.gamepadLayout.post {
        a.gamepadLayout.addView(view)
        a.gamepadLayout.addButtonPosition(pos)

        if (!entry.isTouchpad && !entry.isMousepad && !entry.isDpadPad && !entry.isKeyboard) {
            if (entry.isMacro) {
                a.setupMacroTouchHandler(view)
            } else if (entry.isCustom) {
                a.setupCustomTouchHandler(view)
            } else if (!entry.isKeypad) {
                a.setupTouchHandler(view, entry.bit, entry.isDpad, entry.isTrigger, entry.isJoystick)
            }
        } else if (entry.isKeyboard) {
            a.setupKeyboardTouchHandler(view, entry.keyboardKeyCode, pos)
        }

        a.gamepadLayout.post {
            a.gamepadLayout.setSelectedButton(id)
            a.updateButtonLabels(a.viewModel.settings.value.displayMode)
        }
    }
}

internal fun MainActivity.createCustomButtonView(pos: ButtonPosition): View {
    val a = this
    val displayText = (pos.customText ?: ButtonPosition.CUSTOM_BUTTON_DEFAULT_TEXT).ifEmpty { ButtonPosition.CUSTOM_BUTTON_DEFAULT_TEXT }
    val view: View = if (pos.roundShape || pos.lockAspect) {
        Button(a).apply {
            id = View.generateViewId(); tag = pos.id
            text = displayText
            setAllCaps(false)
            setTextColor(-0x333334); textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(R.drawable.button_circle)
            gravity = Gravity.CENTER
            enableAutoFitButtonText(20f)
        }
    } else {
        RotatableButton(a).apply {
            id = View.generateViewId(); tag = pos.id
            text = displayText
            setAllCaps(false)
            setTextColor(-0x333334); textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(R.drawable.button_rounded_rect)
            gravity = Gravity.CENTER
            enableAutoFitButtonText(20f)
        }
    }
    a.gamepadLayout.addView(view)
    if (pos.isMacro) a.setupMacroTouchHandler(view) else a.setupCustomTouchHandler(view)
    return view
}

@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.setupKeyboardTouchHandler(view: View, keyCode: Int, pos: com.zyz4.gkme.model.ButtonPosition) {
    val a = this
    val autoHold = a.autoHoldController
    val tokens = if (keyCode != 0) listOf(AutoHoldTokens.key(keyCode)) else emptyList()
    val swipeActive = mutableMapOf<String, Boolean>()

    fun getButtonBounds(): android.graphics.Rect? {
        return android.graphics.Rect(view.left, view.top, view.right, view.bottom)
    }

    fun doKeyDown() {
        a.viewModel.triggerHapticPress()
        a.viewModel.onKeyDown(keyCode)
    }
    fun doKeyUp() {
        a.viewModel.triggerHapticRelease()
        a.viewModel.onKeyUp(keyCode)
    }

    view.setOnTouchListener { v, event ->
        val masked = event.action and android.view.MotionEvent.ACTION_MASK
        when (masked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                v.setControlPressed(true)
                if (pos.swipeTrigger) {
                    swipeActive[pos.id] = true
                    doKeyDown()
                } else if (pos.autoHold) {
                    if (autoHold.isHeld(pos.id)) {
                        autoHold.release(pos.id)
                        doKeyUp()
                        autoHold.releaseOutputs(tokens)
                    } else {
                        autoHold.hold(pos.id, tokens) {
                            // 输出已被同键值的普通按键松开：只同步锁存状态，不重复上报。
                            v.setControlPressed(false)
                        }
                        doKeyDown()
                    }
                } else {
                    doKeyDown()
                }
                true
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (pos.swipeTrigger) {
                    val bounds = getButtonBounds()
                    if (bounds != null) {
                        val x = event.x
                        val y = event.y
                        val shouldPress = x >= bounds.left && x <= bounds.right && y >= bounds.top && y <= bounds.bottom
                        val wasActive = swipeActive[pos.id] == true
                        if (shouldPress && !wasActive) {
                            swipeActive[pos.id] = true
                            doKeyDown()
                            v.setControlPressed(true)
                        } else if (!shouldPress && wasActive) {
                            swipeActive[pos.id] = false
                            doKeyUp()
                            autoHold.releaseOutputs(tokens)
                            v.setControlPressed(false)
                        }
                    }
                    true
                } else {
                    true
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                v.setControlPressed(false)
                if (pos.swipeTrigger) {
                    swipeActive.remove(pos.id)?.let { wasActive ->
                        if (wasActive) {
                            doKeyUp()
                            autoHold.releaseOutputs(tokens)
                        }
                    }
                } else if (pos.autoHold) {
                    if (autoHold.isHeld(pos.id)) {
                        v.setControlPressed(true)
                    } else {
                        v.setControlPressed(false)
                        autoHold.release(pos.id)
                    }
                } else {
                    doKeyUp()
                    autoHold.releaseOutputs(tokens)
                }
                true
            }
            else -> true
        }
    }
}

internal fun MainActivity.applyPreset(preset: com.zyz4.gkme.model.LayoutPreset) {
    gamepadLayout.loadPreset(preset)
    ensureViewsForAllPresetButtons()
    // 首次布局构建完成后挂一次性 pre-draw 监听，随后台首帧绘制上报启动总耗时。
    AppStartupTracker.reportLayoutLoadedOnce(gamepadLayout)
}

/**
 * 放弃本次排版编辑：布局几何与 ViewModel 中的当前预设都恢复到进入编辑时的快照。
 *
 * 仅调用 [GamepadLayout.discardToSnapshot] 不够：编辑期间修改“全局设置”
 * （例如网格密度）会把当前、可能已重新吸附的几何写回 ViewModel，
 * 退出编辑后再应用 currentPreset 会把错误位置带回来。
 */
internal fun MainActivity.discardLayoutEdits() {
    val snapshot = gamepadLayout.getEditSnapshot()
    gamepadLayout.discardToSnapshot()
    gamepadLayout.exitEditMode()
    viewModel.updateEditMode(false)
    if (snapshot != null) {
        viewModel.updatePresetButtons(snapshot)
    }
    applyPreset(snapshot ?: viewModel.currentPreset.value)
}

fun parseSuffix(id: String): Int? {
    val lastUnderscore = id.lastIndexOf('_')
    if (lastUnderscore < 0) return null
    return try {
        id.substring(lastUnderscore + 1).toInt()
    } catch (e: Exception) {
        null
    }
}

internal fun MainActivity.ensureViewsForAllPresetButtons() {
    val a = this
    // 旧视图即将全部移除，先丢弃它们可能残留的自动保持锁存。
    a.autoHoldController.clear()
    val buttons = a.gamepadLayout.currentButtons
    val triggerBaseIds = setOf("btnLT", "btnRT")

    // Rebuild all views from scratch to ensure correct view types. The settings button is
    // removed and recreated too, otherwise every applyPreset would stack a duplicate
    // settings button (the floating override would then only patch the hidden bottom copy).
    for (i in (a.gamepadLayout.childCount - 1) downTo 0) {
        val child = a.gamepadLayout.getChildAt(i)
        if (child.tag is String) a.gamepadLayout.removeViewAt(i)
    }

    for (pos in buttons) {
        if (pos.id == GamepadLayout.SETTINGS_BUTTON_ID) {
            a.createSettingsButtonView()
            continue
        }
        if (pos.isCustom) {
            a.createCustomButtonView(pos)
        } else {
            a.createStandardControlView(pos)
        }
    }
 a.gamepadLayout.bringSettingsToFront()
    a.updateButtonLabels(a.viewModel.settings.value.displayMode)
    // Compute addCounter from ALL button IDs that have numeric suffixes (not just customKeypad)
    val allSuffixes = a.gamepadLayout.currentButtons
        .mapNotNull { parseSuffix(it.id) }
        .maxOrNull()
    a.addCounter = maxOf(0, (allSuffixes ?: 0) + 1)
}

internal fun MainActivity.createStandardControlView(pos: ButtonPosition) {
    val a = this
    val baseId = pos.id.substringBefore("_")
    val entry = allControls.find { it.baseId == baseId } ?: return
    val mode = a.viewModel.settings.value.displayMode

    val triggerBaseIds = setOf("btnLT", "btnRT")
    val view: View = when {
        pos.linearTriggerEnabled && baseId in triggerBaseIds -> {
            com.zyz4.gkme.view.LinearTriggerView(a).apply {
                id = View.generateViewId(); tag = pos.id
                text = getPreviewText(entry, mode) ?: ""
                this.slideDirection = pos.slideDirection
                this.travelDistance = pos.travelDistance
                this.idleOpacity = pos.idleOpacity
                this.activeOpacity = pos.activeOpacity
                this.prediction = pos.prediction
                onVisualChanged = { fraction, active ->
                    a.gamepadLayout.mirrorLinearTriggerVisual(this, fraction, active)
                }
                onValueChange = { value ->
                    if (baseId == "btnLT") {
                        viewModel.onLeftTrigger(value)
                    } else {
                        viewModel.onRightTrigger(value)
                    }
                }
                onButtonDown = {
                    if (baseId == "btnLT") {
                        viewModel.onButtonDown(GamepadState.LT)
                    } else {
                        viewModel.onButtonDown(GamepadState.RT)
                    }
                }
                onButtonUp = {
                    if (baseId == "btnLT") {
                        viewModel.onButtonUp(GamepadState.LT)
                    } else {
                        viewModel.onButtonUp(GamepadState.RT)
                    }
                }
                onTriggerBottomVibrate = {
                    a.performHaptic(isPress = true)
                }
            }
        }
        entry.useImageButton -> ImageButton(a).apply {
            id = View.generateViewId(); tag = pos.id
            setBackgroundResource(entry.bgRes)
            setImageResource(entry.icon)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        entry.isJoystick -> JoystickView(a).apply {
            id = View.generateViewId(); tag = pos.id
            val isLeft = baseId == "leftJoystick"
            val clickBit = if (isLeft) GamepadState.L3 else GamepadState.R3
            label = if (isLeft) "L" else "R"
            onStickClickDown = { a.viewModel.onButtonDown(clickBit); a.viewModel.triggerHapticPress() }
            onStickClickUp = { a.viewModel.onButtonUp(clickBit); a.viewModel.triggerHapticRelease() }
            onStickMoved = { sx, sy -> if (isLeft) a.viewModel.onLeftStick(sx, sy) else a.viewModel.onRightStick(sx, sy) }
            onVisualChanged = { nx, ny -> a.gamepadLayout.mirrorJoystickVisual(this, nx, ny) }
            val joystickGyroActivate = pos.gyroActivate
            if (joystickGyroActivate) {
                onGyroActivateDown = { a.viewModel.onGyroActivateButtonDown() }
                onGyroActivateUp = { a.viewModel.onGyroActivateButtonUp() }
            }
        }
        entry.isTouchpad -> {
            val tp = FrameLayout(a).apply {
                id = View.generateViewId(); tag = pos.id
                setBackgroundResource(R.drawable.center_rect)
            }
            val label = TextView(a).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
                setTextColor(-0x6699999a); textSize = 11f
                text = a.viewModel.connectionState.value.statusText
            }
            tp.addView(label)
            a.touchpadLabels.add(label)
            a.setupTouchpadView(tp)
            tp
        }
        entry.isMousepad -> {
            val mp = FrameLayout(a).apply {
                id = View.generateViewId(); tag = pos.id
                setBackgroundResource(R.drawable.center_rect)
            }
            val label = TextView(a).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
                setTextColor(-0x6699999a); textSize = 11f
                text = a.viewModel.connectionState.value.statusText
            }
            mp.addView(label)
            a.mousepadLabels.add(label)
            a.setupMousepadView(mp)
            mp
        }
        entry.isDpadPad -> a.createDpadPadView(pos.id)
        entry.isKeypad -> a.createCustomKeypadView(pos.id)
        entry.isKeyboard -> {
            val btn = if (!entry.lockAspect) RotatableButton(a) else Button(a)
            btn.apply {
                id = View.generateViewId(); tag = pos.id
                text = BitNameMapper.getKeyboardPreviewText(entry.keyboardKeyCode, a.viewModel.keyboardShiftActive.value)
                setAllCaps(false)
                setTextColor(-0x333334); textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setBackgroundResource(R.drawable.button_rounded_rect)
                gravity = Gravity.CENTER
                enableAutoFitButtonText(20f)
            }
            btn
        }
        entry.isCustom -> {
            val btn = if (!entry.lockAspect) RotatableButton(a) else Button(a)
            btn.apply {
                id = View.generateViewId(); tag = pos.id
                text = ButtonPosition.CUSTOM_BUTTON_DEFAULT_TEXT
                setAllCaps(false)
                setTextColor(-0x333334); textSize = 20f
                setTypeface(null, Typeface.BOLD)
                setBackgroundResource(entry.bgRes)
                gravity = Gravity.CENTER
                enableAutoFitButtonText(20f)
            }
        }
        baseId.startsWith("btnMouse") -> com.zyz4.gkme.view.RotatableButton(a).apply {
            id = View.generateViewId(); tag = pos.id
            text = pos.customText ?: getString(entry.nameRes)
            setAllCaps(false)
            setTextColor(-0x333334); textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(R.drawable.button_rounded_rect)
            gravity = Gravity.CENTER
            enableAutoFitButtonText(20f)
        }
        !entry.lockAspect -> RotatableButton(a).apply {
            id = View.generateViewId(); tag = pos.id
            setTextColor(-0x333334); textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(entry.bgRes)
            gravity = Gravity.CENTER
            enableAutoFitButtonText(20f)
        }
        else -> Button(a).apply {
            id = View.generateViewId(); tag = pos.id
            setTextColor(-0x333334); textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(entry.bgRes)
            gravity = Gravity.CENTER
            enableAutoFitButtonText(20f)
        }
    }

    if (!entry.isTouchpad && !entry.isMousepad && !entry.isCustom && !entry.isDpadPad && !entry.isKeypad && !entry.isKeyboard) {
        val bit = a.getBitForEntry(entry) ?: 0
        val isTrigger = baseId in triggerBaseIds
        if (pos.linearTriggerEnabled && isTrigger) {
            // LinearTriggerView handles its own touch events
        } else {
            a.setupTouchHandler(view, bit, entry.isDpad, entry.isTrigger && !pos.linearTriggerEnabled, entry.isJoystick)
        }
    } else if (entry.isCustom) {
        a.setupCustomTouchHandler(view)
    } else if (entry.isKeyboard) {
        a.setupKeyboardTouchHandler(view, entry.keyboardKeyCode, pos)
    } else if (pos.linearTriggerEnabled && baseId in triggerBaseIds) {
        // LinearTriggerView handles its own touch events
    }
    a.gamepadLayout.addView(view)
}

internal fun MainActivity.getBitForEntry(entry: CtrlEntry): Int? {
    return when (entry.baseId) {
        "leftJoystick" -> GamepadState.L3
        "rightJoystick" -> GamepadState.R3
        "touchpad" -> GamepadState.TOUCHPAD_CLICK
        "btnShare" -> GamepadState.TOUCHPAD_CLICK
        "btnDpadUp" -> GamepadState.DPAD_BIT_UP
        "btnDpadDown" -> GamepadState.DPAD_BIT_DOWN
        "btnDpadLeft" -> GamepadState.DPAD_BIT_LEFT
        "btnDpadRight" -> GamepadState.DPAD_BIT_RIGHT
        "btnMouseLMB" -> GamepadState.MOUSE_LMB
        "btnMouseRMB" -> GamepadState.MOUSE_RMB
        "btnMouseMMB" -> GamepadState.MOUSE_MMB
        "btnMouseBack" -> GamepadState.MOUSE_BACK
        "btnMouseForward" -> GamepadState.MOUSE_FORWARD
        else -> if (entry.bit != 0) entry.bit else null
    }
}

internal fun MainActivity.showOutputValuePicker(
    currentBits: List<Int>,
    multiSelect: Boolean = false,
    title: String = getString(R.string.i18n_select_mapped_key),
    onResult: (List<Int>) -> Unit,
) {
    val a = this
    a.outputPickerDialog?.dismiss()
    val density = a.resources.displayMetrics.density
    val iconSize = (48f * density).toInt()
    val mode = a.viewModel.settings.value.displayMode
    val gridMetrics = dialogGridMetrics(a)
    val dialogW = gridMetrics.dialogWidth
    val cols = gridMetrics.cols
    val cellW = gridMetrics.cellWidth
    // 多选模式下不关闭对话框，点击只切换选中状态，确认后一次性返回整份列表。
    val workingBits = currentBits.toMutableSet()

    val gamepadBits = allControls.filter { !it.baseId.startsWith("btnMouse") && it.baseId != "mousepad" && it.baseId != "btnCustomCircle" && it.baseId != "btnCustomRect" && it.baseId != "customKeypad" && !it.isJoystick && !it.isTouchpad && !it.isMousepad && !it.isKeyboard }
    val keyboardBits = allControls.filter { it.isKeyboard }
    val mouseBits = listOf("btnMouseLMB", "btnMouseRMB", "btnMouseMMB", "btnMouseBack", "btnMouseForward")
    val customBitsControls = allControls.filter { it.baseId == "btnCustomCircle" || it.baseId == "btnCustomRect" }

    fun getBit(entry: CtrlEntry): Int? {
        return a.getBitForEntry(entry)
    }

    fun getKeyboardKeyCode(entry: CtrlEntry): Int? {
        return if (entry.isKeyboard && entry.keyboardKeyCode != 0) entry.keyboardKeyCode else null
    }

    fun isKeyboardBit(bit: Int): Boolean = bit < 0

    fun keyboardKeyCodeOfBit(bit: Int): Int? {
        return if (bit < 0) -bit else null
    }

    fun createBitView(entry: CtrlEntry, alreadySelected: Boolean): View {
        val bit = getBit(entry) ?: 0
        val kbCode = getKeyboardKeyCode(entry)
        if (bit == 0 && kbCode == null) return View(a).apply { layoutParams = LinearLayout.LayoutParams(0, 0) }
        val effectiveBit = if (kbCode != null) -kbCode else bit
        val wrapper = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setOnClickListener {
                if (multiSelect) {
                    val nowSelected = if (effectiveBit in workingBits) {
                        workingBits.remove(effectiveBit)
                        false
                    } else {
                        workingBits.add(effectiveBit)
                        true
                    }
                    setBackgroundResource(if (nowSelected) R.drawable.bg_chip_selected else R.drawable.bg_chip)
                } else {
                    a.outputPickerDialog?.dismiss()
                    val newBits = if (alreadySelected) currentBits else currentBits + effectiveBit
                    onResult(newBits)
                }
            }
            isClickable = true
            isFocusable = true
            setPadding((6f * density).toInt(), (6f * density).toInt(), (6f * density).toInt(), (6f * density).toInt())
        }
        if (alreadySelected) {
            wrapper.setBackgroundResource(R.drawable.bg_chip_selected)
        }
val labelText = getString(entry.nameRes)
        val displayText = if (entry.isKeyboard && kbCode != null) {
            BitNameMapper.getKeyboardPreviewText(kbCode)
        } else {
            a.getPreviewText(entry, mode)
        }
        if (displayText != null) {
            if (entry.baseId in listOf("btnLS", "btnRS")) {
                val fl = FrameLayout(a).apply {
                    setBackgroundResource(R.drawable.button_circle)
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
                }
                val iconId = if (entry.baseId == "btnLS") R.drawable.ic_ls else R.drawable.ic_rs
                ImageView(a).apply {
                    setImageResource(iconId)
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    )
                }.also { fl.addView(it) }
                TextView(a).apply {
                    this.text = displayText
                    setTextColor(-0x333334)
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER
                    )
                }.also { fl.addView(it) }
                wrapper.addView(fl)
            } else {
                val btn = Button(a).apply {
                    this.text = displayText
                    setTextColor(-0x333334)
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setBackgroundResource(R.drawable.button_rounded_rect)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
                    isClickable = false
                }
                wrapper.addView(btn)
            }
        } else if (entry.baseId.startsWith("btnMouse")) {
 val btn = Button(a).apply {
                    this.text = ""
                    setTextColor(-0x333334)
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setBackgroundResource(R.drawable.button_rounded_rect)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
                    isClickable = false
                }
            wrapper.addView(btn)
        } else {
            val iv = ImageView(a).apply {
                setImageResource(a.getPreviewIcon(entry, mode))
                setBackgroundResource(R.drawable.button_circle)
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            }
            wrapper.addView(iv)
        }
        val label = TextView(a)
        label.text = labelText
        label.setTextColor(-0x333334)
        label.textSize = 10f
        label.gravity = Gravity.CENTER
        wrapper.addView(label)
        return wrapper
    }

    fun buildBitGrid(controls: List<CtrlEntry>, selectedBits: List<Int>): View {
        val grid = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12f * density).toInt(), (12f * density).toInt(), (12f * density).toInt(), (12f * density).toInt())
        }
        controls.chunked(cols).forEach { rowItems ->
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            rowItems.forEach { entry ->
                val bit = getBit(entry)
                val kbCode = getKeyboardKeyCode(entry)
                if (bit == null && kbCode == null) return@forEach
                val effectiveBit = if (kbCode != null) -kbCode else bit!!
                val alreadySelected = effectiveBit in selectedBits
                row.addView(createBitView(entry, alreadySelected), LinearLayout.LayoutParams(cellW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (rowItems.indexOf(entry) < rowItems.lastIndex) rightMargin = (6f * density).toInt()
                })
            }
            grid.addView(row)
        }
        return grid
    }

    val content = NestedScrollView(a)
    val contentLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((12f * density).toInt(), 0, (12f * density).toInt(), (12f * density).toInt())
    }

    val tabRow = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        gravity = Gravity.CENTER
    }

    var selectedIndex = 0
    val tabLabels = arrayOf(getString(R.string.i18n_gamepad), getString(R.string.i18n_mouse), getString(R.string.i18n_keyboard))

    // Page container - defined before updateTabs so the lambda can reference it
    val pageContainer = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
    }

    // Pre-build pages first
    val mouseControls = listOfNotNull(
        allControls.find { it.baseId == "btnMouseLMB" },
        allControls.find { it.baseId == "btnMouseRMB" },
        allControls.find { it.baseId == "btnMouseMMB" },
        allControls.find { it.baseId == "btnMouseBack" },
        allControls.find { it.baseId == "btnMouseForward" },
        allControls.find { it.baseId == "mousepad" }
    )
    val actualDatas = arrayOf(gamepadBits, mouseControls, keyboardBits)
    val pageViews = arrayOfNulls<View>(3)
    for (i in actualDatas.indices) {
        pageViews[i] = buildBitGrid(actualDatas[i], currentBits)
    }
    pageViews[0]?.let { pageContainer.addView(it) }

    fun updateTabs() {
        tabRow.removeAllViews()
        for (i in tabLabels.indices) {
            val tab = TextView(a).apply {
                text = tabLabels[i]
                setTextColor(if (i == selectedIndex) -0x1 else -0x666667)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setBackgroundResource(if (i == selectedIndex) R.drawable.bg_chip_selected else R.drawable.bg_chip)
                setPadding((16f * density).toInt(), (6f * density).toInt(), (16f * density).toInt(), (6f * density).toInt())
                setOnClickListener {
                    if (it != this) return@setOnClickListener
                    selectedIndex = i
                    pageContainer.removeAllViews()
                    pageViews[i]?.let { pageContainer.addView(it) }
                    // Re-render tabs to update selected style
                    updateTabs()
                }
            }
            tabRow.addView(tab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i < tabLabels.lastIndex) rightMargin = (8f * density).toInt()
            })
        }
    }

    updateTabs()
    contentLayout.addView(tabRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = (8f * density).toInt()
        bottomMargin = (8f * density).toInt()
    })

    contentLayout.addView(pageContainer)
    content.addView(contentLayout)

    a.outputPickerDialog = CustomDialog.showCustomView(
        a,
        title,
        content,
        dialogW,
        negativeText = getString(R.string.i18n_cancel),
        positiveText = if (multiSelect) getString(R.string.i18n_ok) else null,
        onPositive = { if (multiSelect) onResult(workingBits.toList()) },
        scrollable = true,
    )
}

internal fun MainActivity.recreateViewForButton(buttonId: String, pos: ButtonPosition) {
    val a = this
    var viewIndex = -1
    var existingView: View? = null
    for (i in 0 until a.gamepadLayout.childCount) {
        val child = a.gamepadLayout.getChildAt(i)
        if (child.tag as? String == buttonId) {
            viewIndex = i
            existingView = child
            break
        }
    }
    if (existingView == null) return
    a.autoHoldController.forget(buttonId)
    a.viewModel.clearKeyBlock("custom:$buttonId")
    a.gamepadLayout.removeViewAt(viewIndex)

    val mode = a.viewModel.settings.value.displayMode
    val entry = allControls.find { it.baseId == pos.id.substringBefore("_") }
    val isTriggerBase = setOf("btnLT", "btnRT").contains(pos.id.substringBefore("_"))
    val newView: View = if (pos.linearTriggerEnabled && isTriggerBase) {
        com.zyz4.gkme.view.LinearTriggerView(a).apply {
            id = View.generateViewId()
            tag = buttonId
            val baseId = pos.id.substringBefore("_")
            text = entry?.let { getPreviewText(it, mode) } ?: ""
            setTextColor(-0x333334)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            slideDirection = pos.slideDirection
            travelDistance = pos.travelDistance
            idleOpacity = pos.idleOpacity
            activeOpacity = pos.activeOpacity
            prediction = pos.prediction
            onVisualChanged = { fraction, active ->
                a.gamepadLayout.mirrorLinearTriggerVisual(this, fraction, active)
            }
            onValueChange = { value ->
                if (baseId == "btnLT") {
                    viewModel.onLeftTrigger(value)
                } else {
                    viewModel.onRightTrigger(value)
                }
            }
            onButtonDown = {
                if (baseId == "btnLT") {
                    viewModel.onButtonDown(GamepadState.LT)
                } else {
                    viewModel.onButtonDown(GamepadState.RT)
                }
            }
            onButtonUp = {
                if (baseId == "btnLT") {
                    viewModel.onButtonUp(GamepadState.LT)
                } else {
                    viewModel.onButtonUp(GamepadState.RT)
                }
            }
            onTriggerBottomVibrate = {
                a.performHaptic(isPress = true)
            }
        }
    } else {
        val lockAspect = entry?.lockAspect ?: true
        val customText = pos.customText
        val buttonText = if (entry?.isKeyboard == true) {
            BitNameMapper.getKeyboardPreviewText(entry.keyboardKeyCode, a.viewModel.keyboardShiftActive.value)
        } else if (entry?.baseId?.startsWith("btnMouse") == true) {
            when (entry.baseId) {
                "btnMouseLMB" -> "LMB"
                "btnMouseRMB" -> "RMB"
                "btnMouseMMB" -> "MMB"
                "btnMouseBack" -> "BACK"
                "btnMouseForward" -> "FWD"
                else -> customText ?: getString(R.string.i18n_button)
            }
        } else {
            customText ?: entry?.let { getString(it.nameRes) } ?: getString(R.string.i18n_button)
        }
        val buttonView = if (!lockAspect) RotatableButton(a) else Button(a)
        buttonView.apply {
            id = View.generateViewId()
            tag = buttonId
            setTextColor(-0x333334)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(entry?.bgRes ?: R.drawable.button_circle)
            gravity = Gravity.CENTER
            enableAutoFitButtonText(20f)
            text = buttonText
        }
        val bit = entry?.bit ?: 0
        val isDpad = entry?.isDpad ?: false
        val isTrigger = entry?.isTrigger ?: false
        val isJoystick = entry?.isJoystick ?: false
        a.setupTouchHandler(buttonView, bit, isDpad, isTrigger, isJoystick)
        buttonView
    }

    a.gamepadLayout.addView(newView, viewIndex)
    a.gamepadLayout.applyAppearance(a.viewModel.settings.value)
    a.updateButtonLabels(mode)
}
