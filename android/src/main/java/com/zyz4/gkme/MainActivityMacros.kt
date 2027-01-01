package com.zyz4.gkme

import android.annotation.SuppressLint
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.model.Macro
import com.zyz4.gkme.model.MacroEvent
import com.zyz4.gkme.model.MacroEventType
import androidx.core.content.ContextCompat
import com.zyz4.gkme.view.FlowLayout
import com.zyz4.gkme.view.GamepadLayout
import com.zyz4.gkme.view.MacroPreviewView
import com.zyz4.gkme.view.SidebarItemDrawable
import com.zyz4.gkme.view.setControlPressed
import java.util.Locale

internal const val MACRO_SETTINGS_INDEX = 2
private const val MACRO_MIN_DURATION_MS = 80
private const val MACRO_RECORD_BUTTON_TINT = 0x33FF3B30
private const val MACRO_DETAIL_PAGE_PREVIEW = 0
private const val MACRO_DETAIL_PAGE_TRIM = 1

private val MACRO_DETAIL_PAGES = listOf(
    R.string.i18n_macro_page_preview,
    R.string.i18n_macro_page_trim,
)

private fun Context.macroDp(value: Float): Int =
    (value * resources.displayMetrics.density).toInt()

private fun formatMacroTime(ms: Int): String {
    val safe = ms.coerceAtLeast(0)
    val minutes = safe / 60000
    val seconds = (safe / 1000) % 60
    val centiseconds = (safe % 1000) / 10
    return String.format(Locale.US, "%02d:%02d.%02d", minutes, seconds, centiseconds)
}

private fun formatMacroDuration(ms: Int): String =
    String.format(Locale.US, "%.2f s", ms.coerceAtLeast(0) / 1000f)

// ── 宏设置页 ─────────────────────────────────────────────

internal fun MainActivity.setupMacrosPage() {
    val a = this
    a.findViewById<Button>(R.id.btnMacroRecord).setOnClickListener {
        a.startMacroRecordingFlow()
    }
    a.findViewById<Button>(R.id.btnMacroImport).setOnClickListener {
        a.importMacroLauncher.launch(arrayOf("application/json", "*/*"))
    }
    a.refreshMacroList()
}

@SuppressLint("SetTextI18n")
internal fun MainActivity.refreshMacroList() {
    val a = this
    val container = a.findViewById<LinearLayout>(R.id.macroListContainer) ?: return
    container.removeAllViews()
    val macros = a.viewModel.macros.value
    if (macros.isEmpty()) {
        container.addView(TextView(a).apply {
            text = a.getString(R.string.i18n_no_macros)
            setTextColor(a.getColor(R.color.text_secondary))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, a.macroDp(24f), 0, a.macroDp(24f))
        })
        return
    }
    macros.forEach { macro ->
        container.addView(a.buildMacroRow(macro))
    }
}

@SuppressLint("SetTextI18n")
private fun MainActivity.buildMacroRow(macro: Macro): View {
    val a = this
    val row = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(a.getColor(R.color.bg_surface))
        setPadding(a.macroDp(12f), a.macroDp(10f), a.macroDp(12f), a.macroDp(10f))
        isClickable = true
        setOnClickListener { a.showMacroDetail(macro) }
    }
    row.layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { bottomMargin = a.macroDp(8f) }

    val name = TextView(a).apply {
        text = macro.name
        setTextColor(a.getColor(R.color.text_primary))
        textSize = 14f
        setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
    }
    row.addView(name)

    val info = TextView(a).apply {
        text = a.getString(
            R.string.i18n_macro_duration_events,
            formatMacroDuration(macro.durationMs),
            macro.eventCount,
        )
        setTextColor(a.getColor(R.color.text_secondary))
        textSize = 12f
        setPadding(0, a.macroDp(3f), 0, a.macroDp(8f))
    }
    row.addView(info)

    val actions = FlowLayout(a)
    fun action(textRes: Int, onClick: () -> Unit): Button =
        Button(a, null, 0, R.style.GamepadChip).apply {
            text = a.getString(textRes)
            setOnClickListener { onClick() }
        }
    actions.addView(action(R.string.i18n_macro_preview) { a.showMacroDetail(macro) }, actionParams(a))
    actions.addView(action(R.string.i18n_rename) { a.showRenameMacroDialog(macro) }, actionParams(a))
    actions.addView(action(R.string.i18n_export) {
        a.pendingMacroExport = macro
        a.exportMacroLauncher.launch(a.safeMacroFileName(macro.name) + ".json")
    }, actionParams(a))
    actions.addView(action(R.string.i18n_delete) { a.confirmDeleteMacro(macro) }, actionParams(a))
    row.addView(actions, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ))
    return row
}

private fun actionParams(context: Context): ViewGroup.LayoutParams =
    ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        (36f * context.resources.displayMetrics.density).toInt(),
    )

private fun MainActivity.confirmDeleteMacro(macro: Macro) {
    CustomDialog.showConfirm(
        this,
        getString(R.string.i18n_delete_macro),
        getString(R.string.i18n_delete_macro_confirm, macro.name),
        positiveText = getString(R.string.i18n_delete),
        onPositive = {
            viewModel.deleteMacro(macro.id)
            refreshMacroList()
        },
    )
}

private fun MainActivity.showRenameMacroDialog(macro: Macro) {
    CustomDialog.showInput(
        this,
        getString(R.string.i18n_rename_macro),
        prefill = macro.name,
        positiveText = getString(R.string.i18n_ok),
        onPositive = { name ->
            if (name.isNotEmpty() && name != macro.name) {
                viewModel.renameMacro(macro.id, name)
                refreshMacroList()
            }
        },
    )
}

internal fun MainActivity.safeMacroFileName(name: String): String =
    name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "macro" }

internal fun MainActivity.importMacroFromUri(uri: Uri) {
    try {
        val json = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: return
        val macro = viewModel.importMacro(json)
        refreshMacroList()
        showToast(getString(R.string.i18n_macro_imported, macro.name))
    } catch (e: Exception) {
        showToast(getString(R.string.i18n_macro_import_failed, e.message ?: ""))
    }
}

internal fun MainActivity.exportMacroToUri(uri: Uri) {
    val macro = pendingMacroExport ?: return
    try {
        contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(macro.toJson()) }
        showToast(getString(R.string.i18n_macro_exported))
    } catch (e: Exception) {
        showToast(getString(R.string.i18n_macro_export_failed, e.message ?: ""))
    } finally {
        pendingMacroExport = null
    }
}

// ── 录制 ─────────────────────────────────────────────────

internal fun MainActivity.startMacroRecordingFlow() {
    val a = this
    if (a.macroRecordingMode) return
    a.hideSettings()
    Handler(Looper.getMainLooper()).postDelayed({
        if (a.isFinishing || a.isDestroyed) return@postDelayed
        a.enterMacroRecordingMode()
    }, 320L)
}

/**
 * 进入录制模式：不创建独立浮钮，而是把游戏界面的设置按钮改成录制按钮：
 * 显示红色圆点，点按开始/结束录制，按住可拖动。
 */
@SuppressLint("ClickableViewAccessibility")
private fun MainActivity.enterMacroRecordingMode() {
    val a = this
    val button = a.macroRecordingSettingsButton()
    if (button == null) {
        a.showSettings()
        return
    }
    a.macroRecordingMode = true
    a.macroRecordingActive = false
    button.setOnClickListener(null)
    button.backgroundTintList = null
    if (button is ImageButton) {
        button.setImageResource(R.drawable.ic_record_dot)
        button.contentDescription = a.getString(R.string.i18n_record_macro)
    }

    val slop = ViewConfiguration.get(a).scaledTouchSlop
    var downRawX = 0f
    var downRawY = 0f
    var startTranslationX = 0f
    var startTranslationY = 0f
    var moved = false

    fun toggleRecording() {
        if (!a.macroRecordingActive) {
            if (!a.viewModel.startMacroRecording()) return
            a.macroRecordingActive = true
            button.backgroundTintList = ColorStateList.valueOf(MACRO_RECORD_BUTTON_TINT)
        } else {
            a.finishMacroRecording()
        }
    }

    button.setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startTranslationX = v.translationX
                startTranslationY = v.translationY
                moved = false
                v.isPressed = true
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!moved && dx * dx + dy * dy > slop * slop) moved = true
                if (moved) {
                    val minTx = -v.left.toFloat()
                    val maxTx = (a.gamepadLayout.width - v.width - v.left)
                        .toFloat().coerceAtLeast(minTx)
                    val minTy = -v.top.toFloat()
                    val maxTy = (a.gamepadLayout.height - v.height - v.top)
                        .toFloat().coerceAtLeast(minTy)
                    v.translationX = (startTranslationX + dx).coerceIn(minTx, maxTx)
                    v.translationY = (startTranslationY + dy).coerceIn(minTy, maxTy)
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                v.isPressed = false
                if (!moved) toggleRecording()
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                v.isPressed = false
                true
            }
            else -> false
        }
    }

    a.showToast(a.getString(R.string.i18n_macro_record_hint))
}

/** 找到游戏布局中最上层的设置按钮。 */
private fun MainActivity.macroRecordingSettingsButton(): View? {
    for (i in gamepadLayout.childCount - 1 downTo 0) {
        val child = gamepadLayout.getChildAt(i)
        if (child.tag == GamepadLayout.SETTINGS_BUTTON_ID) return child
    }
    return null
}

/** 退出录制模式，恢复设置按钮的图标、点击行为与轮盘手势。 */
private fun MainActivity.exitMacroRecordingMode() {
    macroRecordingMode = false
    macroRecordingActive = false
    val button = macroRecordingSettingsButton() ?: return
    button.setOnTouchListener(null)
    button.setOnClickListener { showSettings() }
    attachSettingsButtonWheel(button)
    button.backgroundTintList = null
    button.translationX = 0f
    button.translationY = 0f
    button.isPressed = false
    if (button is ImageButton) {
        button.setImageResource(R.drawable.ic_settings)
        button.contentDescription = "Settings"
    }
}

internal fun MainActivity.cancelMacroRecordingFlow() {
    macroRecordingActive = false
    viewModel.cancelMacroRecording()
    exitMacroRecordingMode()
    showSettings()
    selectMacroSettingsPageAfterOpen()
}

internal fun MainActivity.finishMacroRecording() {
    val a = this
    val macro = a.viewModel.stopMacroRecording()
    a.exitMacroRecordingMode()
    a.showSettings()
    a.selectMacroSettingsPageAfterOpen()
    if (macro == null || macro.durationMs < MACRO_MIN_DURATION_MS) {
        a.showToast(a.getString(R.string.i18n_macro_too_short))
        return
    }
    Handler(Looper.getMainLooper()).postDelayed({
        if (a.isFinishing || a.isDestroyed || !a.inSettings ||
            a.currentSettingsCategory != MACRO_SETTINGS_INDEX) return@postDelayed
        a.showMacroSaveDialog(macro)
    }, 360L)
}

/** 从其它入口直接打开「宏」设置页（设置按钮轮盘等）。 */
internal fun MainActivity.openMacroSettingsPage() {
    if (inSettings) {
        selectSettingsCategory(MACRO_SETTINGS_INDEX)
        return
    }
    showSettings()
    selectMacroSettingsPageAfterOpen()
}

private fun MainActivity.selectMacroSettingsPageAfterOpen() {
    Handler(Looper.getMainLooper()).postDelayed({
        if (isFinishing || isDestroyed) return@postDelayed
        if (inSettings) selectSettingsCategory(MACRO_SETTINGS_INDEX)
    }, 320L)
}

@SuppressLint("SetTextI18n")
private fun MainActivity.showMacroSaveDialog(draft: Macro) {
    val a = this
    val root = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
    }
    val hint = TextView(a).apply {
        text = a.getString(R.string.i18n_macro_save_hint)
        setTextColor(a.getColor(R.color.text_secondary))
        textSize = 13f
        setPadding(0, 0, 0, a.macroDp(12f))
    }
    root.addView(hint)
    val defaultName = a.uniqueMacroName(a.getString(R.string.i18n_macro_default_name, a.viewModel.macros.value.size + 1))
    val input = EditText(a).apply {
        setText(defaultName)
        setSelectAllOnFocus(true)
        setTextColor(a.getColor(R.color.text_primary))
        textSize = 15f
        setBackgroundColor(0xFF2A2A2A.toInt())
        setPadding(a.macroDp(10f), a.macroDp(8f), a.macroDp(10f), a.macroDp(8f))
    }
    root.addView(input, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { bottomMargin = a.macroDp(16f) })

    val buttonRow = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
    }
    var dialog: Dialog? = null
    fun dialogButton(textRes: Int, onClick: () -> Unit): Button = Button(a).apply {
        text = a.getString(textRes)
        setAllCaps(false)
        textSize = 12f
        setTextColor(a.getColor(R.color.text_primary))
        setBackgroundResource(R.drawable.button_flat)
        stateListAnimator = null
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = a.macroDp(36f)
        setPadding(a.macroDp(12f), 0, a.macroDp(12f), 0)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = a.macroDp(6f) }
        setOnClickListener {
            dialog?.dismiss()
            onClick()
        }
    }
    buttonRow.addView(dialogButton(R.string.i18n_re_record) {
        a.startMacroRecordingFlow()
    })
    buttonRow.addView(dialogButton(R.string.i18n_discard) {
        a.refreshMacroList()
    })
    buttonRow.addView(dialogButton(R.string.i18n_save) {
        val name = a.uniqueMacroName(
            input.text.toString().trim().ifBlank { defaultName }
        )
        a.viewModel.saveMacro(draft.copy(name = name))
        a.refreshMacroList()
        a.showToast(a.getString(R.string.i18n_macro_saved, name))
    })
    root.addView(buttonRow)
    dialog = CustomDialog.showCustomView(
        a,
        a.getString(R.string.i18n_macro_save_title),
        root,
        cancelable = false,
    )
}

private fun MainActivity.uniqueMacroName(baseName: String): String {
    val existing = viewModel.macros.value.map { it.name }.toSet()
    val base = baseName.trim().ifBlank { "Macro" }
    if (base !in existing) return base
    var index = 2
    while ("$base ($index)" in existing) index++
    return "$base ($index)"
}

// ── 预览 / 裁切页 ───────────────────────────────────────

internal fun MainActivity.showMacroDetail(macro: Macro) {
    val a = this
    if (a.macroDetailRoot == null) a.buildMacroDetail()
    a.macroDetailDraft = macro.normalized()
    a.macroDetailPage = MACRO_DETAIL_PAGE_PREVIEW
    a.refreshMacroDetail()
    val root = a.macroDetailRoot ?: return
    val shell = a.macroDetailShell
    val offset = PAGE_SWITCH_OFFSET_DP * resources.displayMetrics.density
    root.animate().cancel()
    root.alpha = 0f
    root.visibility = View.VISIBLE
    root.bringToFront()
    // 背景淡入的同时，侧栏 + 内容从下方轻微上滑，和设置页翻页动画保持同一节奏。
    shell?.animate()?.cancel()
    shell?.translationY = offset
    shell?.animate()
        ?.translationY(0f)
        ?.setDuration(200L)
        ?.setInterpolator(easeOutQuint())
        ?.start()
    root.animate()
        .alpha(1f)
        .setDuration(200L)
        .setInterpolator(easeOutQuint())
        .start()
}

internal fun MainActivity.hideMacroDetail() {
    val draft = macroDetailDraft
    val root = macroDetailRoot ?: return
    val shell = macroDetailShell
    val offset = PAGE_SWITCH_OFFSET_DP * resources.displayMetrics.density
    macroDetailDraft = null
    if (draft != null) {
        viewModel.saveMacro(draft)
        refreshMacroList()
    }
    root.animate().cancel()
    shell?.animate()?.cancel()
    // 退场：内容向上滑出并随背景一起淡出。
    shell?.animate()
        ?.translationY(-offset)
        ?.setDuration(150L)
        ?.setInterpolator(easeOutQuint())
        ?.start()
    root.animate()
        .alpha(0f)
        .setDuration(150L)
        .setInterpolator(easeOutQuint())
        .withEndAction {
            root.visibility = View.GONE
            root.alpha = 1f
            shell?.translationY = 0f
        }
        .start()
}

private fun MainActivity.buildMacroDetail() {
    val a = this
    val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return
    val root = FrameLayout(a).apply {
        setBackgroundColor(0xCC000000.toInt())
        isClickable = true
        visibility = View.GONE
    }

    val shell = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    a.macroDetailShell = shell

    // 左侧栏：与「全局设置」和内层设置页保持一致。
    val sidebar = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(0xCC121212.toInt())
        setPadding(0, a.macroDp(16f), 0, 0)
    }
    shell.addView(sidebar, LinearLayout.LayoutParams(a.macroDp(120f), ViewGroup.LayoutParams.MATCH_PARENT))

    val backRipple = TypedValue()
    a.theme.resolveAttribute(android.R.attr.selectableItemBackground, backRipple, true)
    val btnBack = Button(a).apply {
        text = a.getString(R.string.i18n_back)
        gravity = Gravity.CENTER
        setTextColor(a.getColor(R.color.text_primary))
        textSize = 13f
        isAllCaps = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP)
        setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_back, 0, 0, 0)
        setPadding(a.macroDp(8f), 0, a.macroDp(8f), 0)
        background = if (backRipple.resourceId != 0) {
            ContextCompat.getDrawable(a, backRipple.resourceId)
        } else {
            ContextCompat.getDrawable(a, R.drawable.bg_sidebar_item)
        }
        stateListAnimator = null
        setOnClickListener { a.hideMacroDetail() }
    }
    sidebar.addView(btnBack, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.macroDp(44f)))
    sidebar.addView(View(a).apply {
        setBackgroundColor(a.getColor(R.color.bg_surface_light))
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.macroDp(1f)).apply {
        topMargin = a.macroDp(8f)
        bottomMargin = a.macroDp(8f)
    })

    a.macroDetailChips = mutableListOf()
    a.macroDetailChipDrawables = mutableListOf()
    a.macroDetailChipAnimators = mutableListOf()
    MACRO_DETAIL_PAGES.forEachIndexed { index, labelRes ->
        val chipDrawable = SidebarItemDrawable()
        val chip = Button(a).apply {
            text = a.getString(labelRes)
            gravity = Gravity.CENTER
            setTextColor(a.getColor(R.color.text_secondary))
            textSize = 13f
            isAllCaps = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP)
            background = chipDrawable
            stateListAnimator = null
            setOnClickListener {
                if (a.macroDetailPage == index) return@setOnClickListener
                a.macroDetailPage = index
                a.refreshMacroDetail(animate = true)
            }
        }
        sidebar.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.macroDp(48f)))
        a.macroDetailChips.add(chip)
        a.macroDetailChipDrawables.add(chipDrawable)
        a.macroDetailChipAnimators.add(null)
    }

    val contentHost = FrameLayout(a).apply {
        setPadding(a.macroDp(16f), a.macroDp(16f), a.macroDp(16f), a.macroDp(12f))
    }
    shell.addView(contentHost, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

    val page = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
    }
    val title = TextView(a).apply {
        setTextColor(a.getColor(R.color.text_primary))
        textSize = 18f
        setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    page.addView(title, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { bottomMargin = a.macroDp(10f) })
    a.macroDetailTitle = title
    page.addView(View(a).apply {
        setBackgroundColor(a.getColor(R.color.bg_surface_light))
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.macroDp(1f)).apply {
        bottomMargin = a.macroDp(10f)
    })

    val scroll = ScrollView(a).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
    }
    val host = FrameLayout(a)
    scroll.addView(host, ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ))
    page.addView(scroll, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        0,
        1f,
    ))
    contentHost.addView(page, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    ))

    root.addView(shell, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    ))
    content.addView(root, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    ))
    a.macroDetailRoot = root
    a.macroDetailList = host
}

@SuppressLint("SetTextI18n")
private fun MainActivity.refreshMacroDetail(animate: Boolean = false) {
    val a = this
    val draft = a.macroDetailDraft ?: return
    val host = a.macroDetailList ?: return
    a.macroDetailTitle?.text = a.getString(
        R.string.i18n_macro_detail_title,
        draft.name,
        formatMacroDuration(draft.durationMs),
    )
    a.macroDetailChips.forEachIndexed { index, chip ->
        val selected = index == a.macroDetailPage
        chip.isSelected = selected
        a.animateMacroDetailChip(index, selected, animate)
    }

    // 清除快速切换留下的残影，只保留当前稳定内容。
    val current = a.macroDetailContent
    for (i in host.childCount - 1 downTo 0) {
        val child = host.getChildAt(i)
        if (child !== current) {
            child.animate().cancel()
            host.removeView(child)
        }
    }

    val content = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, 0, 0, a.macroDp(20f))
    }
    if (a.macroDetailPage == MACRO_DETAIL_PAGE_TRIM) {
        a.addMacroTrimSections(content, draft)
    } else {
        a.addMacroPreviewSections(content, draft)
    }
    a.swapMacroDetailContent(host, current, content, animate)
    a.macroDetailContent = content
}

/** 侧栏选中项从左侧刷出填充，与设置页的分类按钮动画一致。 */
private fun MainActivity.animateMacroDetailChip(index: Int, selected: Boolean, animate: Boolean) {
    val chip = macroDetailChips.getOrNull(index) ?: return
    val drawable = macroDetailChipDrawables.getOrNull(index) ?: return
    val targetFill = if (selected) 1f else 0f
    val targetColor = getColor(if (selected) R.color.text_primary else R.color.text_secondary)
    if (index !in macroDetailChipAnimators.indices) return
    macroDetailChipAnimators[index]?.cancel()
    macroDetailChipAnimators[index] = null
    if (!animate) {
        drawable.fill = targetFill
        drawable.invalidateSelf()
        chip.setTextColor(targetColor)
        return
    }
    val fillAnimator = ValueAnimator.ofFloat(drawable.fill, targetFill).apply {
        addUpdateListener {
            drawable.fill = it.animatedValue as Float
            drawable.invalidateSelf()
        }
    }
    val colorAnimator = ValueAnimator.ofArgb(chip.currentTextColor, targetColor).apply {
        addUpdateListener { chip.setTextColor(it.animatedValue as Int) }
    }
    val set = AnimatorSet()
    set.playTogether(fillAnimator, colorAnimator)
    set.duration = CATEGORY_SWITCH_DURATION
    set.interpolator = easeOutQuint()
    set.start()
    macroDetailChipAnimators[index] = set
}

/** 预览 / 裁切页切换：旧内容上移淡出，新内容从下方上移淡入，与设置页一致。 */
private fun MainActivity.swapMacroDetailContent(
    host: FrameLayout,
    old: View?,
    fresh: View,
    animate: Boolean,
) {
    val lp = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    )
    if (!animate || old == null || old.parent !== host) {
        host.removeAllViews()
        host.addView(fresh, lp)
        return
    }
    val offset = PAGE_SWITCH_OFFSET_DP * resources.displayMetrics.density
    old.animate().cancel()
    fresh.animate().cancel()
    host.addView(fresh, lp)
    old.animate()
        .translationY(-offset)
        .alpha(0f)
        .setDuration(CATEGORY_SWITCH_DURATION)
        .setInterpolator(easeOutQuint())
        .withEndAction {
            old.translationY = 0f
            old.alpha = 1f
            host.removeView(old)
        }
        .start()
    fresh.translationY = offset
    fresh.alpha = 0f
    fresh.animate()
        .translationY(0f)
        .alpha(1f)
        .setDuration(CATEGORY_SWITCH_DURATION)
        .setInterpolator(easeOutQuint())
        .start()
}

/** 预览页：整条宏的曲线/按键行预览 + 只读内容摘要。 */
@SuppressLint("SetTextI18n")
private fun MainActivity.addMacroPreviewSections(list: LinearLayout, draft: Macro) {
    val a = this
    val card = a.macroCard()
    card.addView(a.macroCardTitle(a.getString(R.string.i18n_macro_page_preview)))

    val preview = MacroPreviewView(a)
    preview.setMacro(draft, trimEnabled = false)
    card.addView(preview, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = a.macroDp(6f) })
    card.addView(a.macroHint(a.getString(R.string.i18n_macro_legend_curve)))
    card.addView(a.macroHint(a.getString(R.string.i18n_macro_legend_point)))
    card.addView(a.macroHint(a.getString(R.string.i18n_macro_view_hint)))
    list.addView(card)

    val summary = a.macroCard()
    summary.addView(a.macroCardTitle(a.getString(R.string.i18n_macro_contents)))
    val analogRows = a.macroAnalogRows(draft)
    val digitalRows = a.macroDigitalRows(draft)
    if (analogRows.isEmpty() && digitalRows.isEmpty()) {
        summary.addView(a.macroHint(a.getString(R.string.i18n_no_events)))
    } else {
        if (analogRows.isNotEmpty()) {
            summary.addView(a.macroHint(a.getString(R.string.i18n_macro_analog_channels)))
            analogRows.forEach { (label, count) ->
                summary.addView(a.macroSummaryRow(
                    label,
                    a.getString(R.string.i18n_macro_frames, count),
                ))
            }
        }
        if (digitalRows.isNotEmpty()) {
            summary.addView(a.macroHint(a.getString(R.string.i18n_macro_digital_channels)))
            digitalRows.forEach { (label, count) ->
                summary.addView(a.macroSummaryRow(
                    label,
                    a.getString(R.string.i18n_macro_occurrences, count),
                ))
            }
        }
    }
    list.addView(summary)
}

/** 裁切页：带把手的预览 + 保留区间信息 + 裁切/重置。 */
@SuppressLint("SetTextI18n")
private fun MainActivity.addMacroTrimSections(list: LinearLayout, draft: Macro) {
    val a = this
    val card = a.macroCard()
    card.addView(a.macroCardTitle(a.getString(R.string.i18n_macro_page_trim)))
    card.addView(a.macroHint(a.getString(R.string.i18n_macro_trim_hint)))

    val preview = MacroPreviewView(a)
    preview.setMacro(draft, trimEnabled = true)
    card.addView(preview, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = a.macroDp(6f) })
    card.addView(a.macroHint(a.getString(R.string.i18n_macro_view_hint)))

    val range = TextView(a).apply {
        setTextColor(a.getColor(R.color.text_primary))
        textSize = 12f
        typeface = Typeface.MONOSPACE
        setPadding(0, a.macroDp(8f), 0, 0)
    }
    card.addView(range, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ))

    fun updateRange(startMs: Int, endMs: Int) {
        range.text = a.getString(
            R.string.i18n_macro_trim_range,
            formatMacroTime(startMs),
            formatMacroTime(endMs),
            formatMacroDuration(endMs - startMs),
        )
    }
    preview.onTrimChanged = { startMs, endMs -> updateRange(startMs, endMs) }
    updateRange(preview.trimStartMs, preview.trimEndMs)

    val actions = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
    }
    val applyButton = Button(a, null, 0, R.style.GamepadChip).apply {
        text = a.getString(R.string.i18n_macro_trim_apply)
        setOnClickListener {
            val start = preview.trimStartMs
            val end = preview.trimEndMs
            val minDuration = minOf(MACRO_MIN_DURATION_MS, draft.durationMs.coerceAtLeast(1))
            if (end - start < minDuration) {
                a.showToast(a.getString(R.string.i18n_macro_too_short))
                return@setOnClickListener
            }
            val trimmed = draft.trimmed(start, end)
            a.macroDetailDraft = trimmed
            a.refreshMacroDetail()
            a.showToast(a.getString(
                R.string.i18n_macro_trim_applied,
                formatMacroDuration(trimmed.durationMs),
            ))
        }
    }
    val resetButton = Button(a, null, 0, R.style.GamepadChip).apply {
        text = a.getString(R.string.i18n_macro_trim_reset)
        setOnClickListener { preview.resetTrim() }
    }
    actions.addView(resetButton, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        a.macroDp(36f),
    ))
    actions.addView(applyButton, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        a.macroDp(36f),
    ).apply { leftMargin = a.macroDp(8f) })
    card.addView(actions, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = a.macroDp(10f) })
    card.addView(a.macroHint(a.getString(R.string.i18n_macro_trim_note)))
    list.addView(card)
}

private fun MainActivity.macroCard(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setBackgroundColor(getColor(R.color.bg_surface))
    setPadding(macroDp(12f), macroDp(10f), macroDp(12f), macroDp(10f))
    layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { bottomMargin = macroDp(8f) }
}

private fun MainActivity.macroCardTitle(text: String): TextView = TextView(this).apply {
    this.text = text
    setTextColor(getColor(R.color.text_primary))
    textSize = 14f
    setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
}

private fun MainActivity.macroHint(text: String): TextView = TextView(this).apply {
    this.text = text
    setTextColor(getColor(R.color.text_secondary))
    textSize = 11f
    setLineSpacing(macroDp(2f).toFloat(), 1f)
    setPadding(0, macroDp(4f), 0, 0)
}

private fun MainActivity.macroSummaryRow(label: String, value: String): View {
    val a = this
    val row = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, a.macroDp(3f), 0, a.macroDp(3f))
    }
    row.addView(TextView(a).apply {
        text = label
        setTextColor(a.getColor(R.color.text_primary))
        textSize = 12f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    row.addView(TextView(a).apply {
        text = value
        setTextColor(a.getColor(R.color.text_secondary))
        textSize = 11f
        typeface = Typeface.MONOSPACE
    })
    return row
}

private fun MainActivity.macroAnalogRows(draft: Macro): List<Pair<String, Int>> {
    val rows = mutableListOf<Pair<String, Int>>()
    fun add(type: MacroEventType, code: Int, nameRes: Int) {
        val count = draft.events.count { it.type == type && it.code == code }
        if (count > 0) rows.add(getString(nameRes) to count)
    }
    add(MacroEventType.STICK, MacroEvent.STICK_LEFT, R.string.i18n_left_stick)
    add(MacroEventType.STICK, MacroEvent.STICK_RIGHT, R.string.i18n_right_stick)
    add(MacroEventType.TRIGGER, MacroEvent.TRIGGER_LEFT, R.string.i18n_left_trigger)
    add(MacroEventType.TRIGGER, MacroEvent.TRIGGER_RIGHT, R.string.i18n_right_trigger)
    return rows
}

private fun MainActivity.macroDigitalRows(draft: Macro): List<Pair<String, Int>> {
    val counts = LinkedHashMap<String, Int>()
    draft.events.forEach { event ->
        val label = when (event.type) {
            MacroEventType.BUTTON -> BitNameMapper.getBitName(event.code)
            MacroEventType.KEY -> BitNameMapper.getBitName(-event.code)
            MacroEventType.MOUSE_BUTTON ->
                BitNameMapper.getBitName(mouseMacroBitToGamepad(event.code))
            MacroEventType.MOUSE_MOVE -> getString(R.string.i18n_mouse_move_short)
            MacroEventType.TOUCHPAD -> getString(R.string.i18n_touchpad)
            else -> null
        } ?: return@forEach
        counts[label] = (counts[label] ?: 0) + 1
    }
    return counts.map { it.key to it.value }
}

private fun mouseMacroBitToGamepad(code: Int): Int = when (code) {
    1 -> GamepadState.MOUSE_LMB
    2 -> GamepadState.MOUSE_RMB
    4 -> GamepadState.MOUSE_MMB
    8 -> GamepadState.MOUSE_BACK
    16 -> GamepadState.MOUSE_FORWARD
    else -> 0
}

// ── 布局编辑器：宏选择器 ─────────────────────────────────

internal fun MainActivity.showMacroPicker(currentMacroId: String?, onResult: (String?) -> Unit) {
    val a = this
    val content = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, a.macroDp(4f), 0, a.macroDp(4f))
    }
    var dialog: Dialog? = null
    fun addChoice(name: String, id: String?) {
        content.addView(TextView(a).apply {
            text = name
            setTextColor(a.getColor(R.color.text_primary))
            textSize = 14f
            setPadding(a.macroDp(12f), a.macroDp(12f), a.macroDp(12f), a.macroDp(12f))
            setBackgroundResource(R.drawable.bg_chip)
            isClickable = true
            setOnClickListener {
                onResult(id)
                dialog?.dismiss()
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = a.macroDp(6f) })
    }
    addChoice(a.getString(R.string.i18n_no_macro_selected), null)
    a.viewModel.macros.value.forEach { macro ->
        addChoice("${macro.name} ${formatMacroDuration(macro.durationMs)}", macro.id)
    }
    // 对话框高度固定（scrollable = true），内容必须放进 ScrollView，否则宏一多
    // 后面的条目会被裁掉且无法滚动。
    val scroll = ScrollView(a).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(
            content,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
    }
    dialog = CustomDialog.showCustomView(
        a,
        a.getString(R.string.i18n_select_macro),
        scroll,
        negativeText = a.getString(R.string.i18n_cancel),
        scrollable = true,
    )
}

// ── 布局中的宏按键触摸 ───────────────────────────────────

@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.setupMacroTouchHandler(view: View) {
    val a = this
    var held = false
    view.setOnTouchListener { v, event ->
        val id = v.tag as? String ?: return@setOnTouchListener false
        val pos = a.gamepadLayout.currentButtons.find { it.id == id }
        val macroId = pos?.macroId
        val sourceKey = "macro:$id"
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.setControlPressed(true)
                held = false
                if (macroId.isNullOrBlank() || a.viewModel.macroById(macroId) == null) {
                    a.showToast(a.getString(R.string.i18n_macro_not_found))
                    return@setOnTouchListener true
                }
                a.viewModel.triggerHapticPress()
                if (pos?.macroLongPress == true) {
                    held = true
                    a.viewModel.playMacro(
                        macroId = macroId,
                        loop = pos.macroLoop,
                        exclusive = pos.macroExclusive,
                        sourceKey = sourceKey,
                    )
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                v.setControlPressed(false)
                a.viewModel.triggerHapticRelease()
                if (held) {
                    held = false
                    a.viewModel.stopMacro(sourceKey)
                } else if (macroId != null) {
                    a.viewModel.playMacro(
                        macroId = macroId,
                        loop = false,
                        exclusive = pos?.macroExclusive == true,
                        sourceKey = sourceKey,
                    )
                }
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                v.setControlPressed(false)
                if (held) {
                    held = false
                    a.viewModel.triggerHapticRelease()
                    a.viewModel.stopMacro(sourceKey)
                }
                true
            }
            else -> false
        }
    }
}
