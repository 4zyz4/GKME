package com.zyz4.gkme

import com.zyz4.gkme.R
import com.zyz4.gkme.i18n.AppLocale
import com.zyz4.gkme.i18n.AppText

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.provider.Settings
import android.view.DragEvent
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewAnimationUtils
import android.view.ViewGroup
import android.view.ViewStub
import android.view.ViewTreeObserver
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.zyz4.gkme.haptic.RichTapFrequency
import com.zyz4.gkme.service.KeepAliveGrants
import com.zyz4.gkme.service.SessionKeepAliveService
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.zyz4.gkme.model.AudioDevice
import com.zyz4.gkme.model.AudioDeviceType
import com.zyz4.gkme.model.AdaptiveTriggerDevice
import com.zyz4.gkme.model.AdaptiveTriggerTargetType
import com.zyz4.gkme.model.BluetoothTransport
import com.zyz4.gkme.model.ConnectionMode
import com.zyz4.gkme.model.ControlType
import com.zyz4.gkme.model.UsbTransport
import com.zyz4.gkme.model.isBluetoothGkme
import com.zyz4.gkme.model.isBluetoothHid
import com.zyz4.gkme.model.SettingsButtonAction
import com.zyz4.gkme.model.SettingsButtonDirection
import com.zyz4.gkme.model.VirtualGamepadType
import com.zyz4.gkme.controlled.ControlledActivity
import com.zyz4.gkme.controlled.GamepadInjector
import com.zyz4.gkme.controlled.HapticInjector
import com.zyz4.gkme.controlled.ShizukuServiceBinding
import com.zyz4.gkme.haptic.PhoneHdHaptics
import com.zyz4.gkme.model.DisplayMode
import com.zyz4.gkme.model.GyroOrientation
import com.zyz4.gkme.model.GyroSource
import com.zyz4.gkme.model.GyroSourceType
import com.zyz4.gkme.model.gameVibrationDeviceFor
import com.zyz4.gkme.model.voiceCoilDeviceFor
import com.zyz4.gkme.model.adaptiveTriggerDeviceFor
import com.zyz4.gkme.model.gyroSourceFor
import com.zyz4.gkme.model.gyroControllerIndexFor
import com.zyz4.gkme.model.HapticEffect
import com.zyz4.gkme.model.LayoutPreset
import com.zyz4.gkme.model.Macro
import com.zyz4.gkme.model.TargetPlatform
import com.zyz4.gkme.model.VibrationDevice
import com.zyz4.gkme.model.VibrationDeviceType
import com.zyz4.gkme.model.VibrationType
import com.zyz4.gkme.input.ControllerInfo
import com.zyz4.gkme.audio.AudioOutput
import com.zyz4.gkme.service.ConnectionPhase
import com.zyz4.gkme.service.KeepAliveSettings
import com.zyz4.gkme.view.CircularRevealLayout
import com.zyz4.gkme.view.GamepadLayout
import com.zyz4.gkme.view.WrapContentGridView
import com.zyz4.gkme.view.PresetPreviewView
import com.zyz4.gkme.view.SidebarItemDrawable
import kotlin.time.Duration.Companion.milliseconds

// ── Settings ─────────────────────────────────────────────

internal const val SETTINGS_OPEN_DURATION = 300L
private const val SETTINGS_CLOSE_DURATION = 300L
internal const val CATEGORY_SWITCH_DURATION = 150L
internal const val PAGE_SWITCH_OFFSET_DP = 24f

private val SETTINGS_PAGES = listOf(
    R.id.pageConnection, R.id.pagePresets, R.id.pageMacros, R.id.pageAppearance,
    R.id.pagePhysicalController, R.id.pageVibration, R.id.pageAudio, R.id.pageGyro,
    R.id.pageMisc, R.id.pageLog, R.id.pageAbout
)

private val SETTINGS_CATEGORY_BUTTONS = listOf(
    R.id.btnCategoryConnection, R.id.btnCategoryPresets, R.id.btnCategoryMacros,
    R.id.btnCategoryAppearance, R.id.btnCategoryPhysicalController, R.id.btnCategoryVibration,
    R.id.btnCategoryAudio, R.id.btnCategoryGyro, R.id.btnCategoryMisc, R.id.btnCategoryLog,
    R.id.btnCategoryAbout
)

internal fun easeOutQuint(): Interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)


/** Built-in preset names are persisted as stable Chinese ids; localize them for display. */
internal fun android.content.Context.localizedPresetName(name: String): String = when (name) {
    "完整控制器" -> getString(R.string.i18n_full_controller)
    "鼠标" -> getString(R.string.i18n_mouse)
    "键盘" -> getString(R.string.i18n_keyboard)
    else -> name
}

internal fun MainActivity.settingsButtonView(): View? {
    val a = this
    for (i in 0 until a.gamepadLayout.childCount) {
        val child = a.gamepadLayout.getChildAt(i)
        if (child.tag == GamepadLayout.SETTINGS_BUTTON_ID) return child
    }
    return null
}

/** Inflates the settings panel on first use and wires up its listeners. Safe to call
 *  repeatedly; the expensive inflation happens only once. */
internal fun MainActivity.ensureSettingsInflated() {
    val a = this
    if (a.settingsInflated) return
    (a.findViewById<ViewStub>(R.id.settingsStub))?.inflate()
    a.settingsInflated = true
    a.setupSettings()
}

internal fun MainActivity.showSettings() {
    val a = this
    if (a.isScreenOff) return
    if (a.gamepadLayout.isEditModeActive()) return
    a.ensureSettingsInflated()
    a.inSettings = true
    a.viewModel.externalKeyboard.releaseAll()
    a.externalMouseController.updateCapture()
    val gamepad = a.findViewById<View>(R.id.gamepadPanel)
    val panel = a.findViewById<View>(R.id.settingsPanel)
    a.settingsRevealAnimator?.cancel()
    gamepad.visibility = View.VISIBLE
    panel.animate().cancel()
    panel.translationX = 0f
    panel.alpha = 1f
    panel.visibility = View.VISIBLE
    a.selectSettingsCategory(0, animate = false)
    a.syncSettingsUI()
    a.animateSettingsOpen(panel, gamepad)
}

internal fun MainActivity.hideSettings() {
    val a = this
    if (!a.inSettings) return
    a.inSettings = false
    a.vibrationPollingJob?.cancel()
    a.stopShizukuPolling()
    a.stopLogPageUpdates()
    val gamepad = a.findViewById<View>(R.id.gamepadPanel)
    val panel = a.findViewById<View>(R.id.settingsPanel)
    a.settingsRevealAnimator?.end()
    a.settingsRevealAnimator = null
    gamepad.visibility = View.VISIBLE
    panel.animate().cancel()
    panel.translationX = 0f
    panel.alpha = 1f
    panel.visibility = View.VISIBLE
    a.animateSettingsClose(panel) {
        panel.visibility = View.GONE
        a.externalMouseController.updateCapture()
    }
    if (a.currentSettingsCategory == 3) {
        val gl = a.gamepadLayout
        val vto = gl.viewTreeObserver
        if (vto.isAlive) {
            vto.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    gl.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    if (gl.width > 0 && gl.height > 0) a.renderAppearancePreview()
                }
            })
        }
    }
}

/** Center of the reveal, in the panel's coordinate space, and the radius needed to cover it. */
private fun MainActivity.settingsRevealGeometry(panel: View): Triple<Float, Float, Float> {
    val panelLoc = IntArray(2)
    panel.getLocationInWindow(panelLoc)
    var cx = panel.width / 2f
    var cy = panel.height / 2f
    val button = settingsButtonView()
    if (button != null && button.width > 0 && button.height > 0) {
        val btnLoc = IntArray(2)
        button.getLocationInWindow(btnLoc)
        cx = btnLoc[0] - panelLoc[0] + button.width / 2f
        cy = btnLoc[1] - panelLoc[1] + button.height / 2f
    }
    val maxRadius = kotlin.math.hypot(
        maxOf(cx, panel.width - cx),
        maxOf(cy, panel.height - cy)
    )
    return Triple(cx, cy, maxRadius)
}

/** Expands the settings panel from the settings button as a circular reveal. */
internal fun MainActivity.animateSettingsOpen(panel: View, gamepad: View) {
    val a = this
    val global = panel.viewTreeObserver
    if (!global.isAlive) {
        gamepad.visibility = View.INVISIBLE
        return
    }
    global.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (global.isAlive) global.removeOnPreDrawListener(this)
            if (!a.inSettings || panel.width == 0 || panel.height == 0) {
                gamepad.visibility = View.INVISIBLE
                return true
            }
            val (cx, cy, maxRadius) = a.settingsRevealGeometry(panel)
            val reveal = ViewAnimationUtils.createCircularReveal(
                panel, cx.toInt(), cy.toInt(), 0f, maxRadius
            )
            reveal.duration = SETTINGS_OPEN_DURATION
            reveal.interpolator = easeOutQuint()
            reveal.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (a.settingsRevealAnimator === animation) a.settingsRevealAnimator = null
                    if (a.inSettings) gamepad.visibility = View.INVISIBLE
                }
            })
            a.settingsRevealAnimator = reveal
            reveal.start()
            return true
        }
    })
}

/** Erases the settings panel outward from the settings button as a growing circular hole. */
internal fun MainActivity.animateSettingsClose(panel: View, onEnd: () -> Unit) {
    val a = this
    if (panel !is CircularRevealLayout || !panel.isAttachedToWindow ||
        panel.width == 0 || panel.height == 0
    ) {
        if (panel is CircularRevealLayout) panel.clearHole()
        onEnd()
        return
    }
    val (cx, cy, maxRadius) = a.settingsRevealGeometry(panel)
    val animator = ValueAnimator.ofFloat(0f, maxRadius).apply {
        addUpdateListener { anim -> panel.setHole(cx, cy, anim.animatedValue as Float) }
    }
    animator.duration = SETTINGS_CLOSE_DURATION
    animator.interpolator = easeOutQuint()
    animator.addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            if (a.settingsRevealAnimator === animation) a.settingsRevealAnimator = null
            panel.clearHole()
            onEnd()
        }
    })
    a.settingsRevealAnimator = animator
    animator.start()
}

internal fun MainActivity.selectSettingsCategory(index: Int, animate: Boolean = true) {
    val a = this
    a.audioPollingJob?.cancel()
    a.audioPollingJob = null
    val previous = a.currentSettingsCategory
    a.currentSettingsCategory = index
    val pages = SETTINGS_PAGES.map { a.findViewById<View>(it) }
    val buttons = SETTINGS_CATEGORY_BUTTONS.map { a.findViewById<Button>(it) }
    val newPage = pages[index]
    if (animate && previous != index) {
        a.animatePageSwitch(pages, pages.getOrNull(previous), newPage)
    } else {
        pages.forEach { p ->
            p.animate().cancel()
            p.translationY = 0f
            p.alpha = 1f
            p.visibility = if (p === newPage) View.VISIBLE else View.GONE
        }
    }
    buttons.forEachIndexed { i, btn ->
        btn.isSelected = i == index
        a.animateSidebarItem(btn, i == index, animate && previous != index)
    }
    a.vibrationPollingJob?.cancel()
    if (index == 3) {
        a.findViewById<View>(R.id.previewContainer).post {
            a.updateAppearancePreview()
        }
    }
    if (index == 5) {
        a.vibrationPollingJob = a.lifecycleScope.launch {
            while (true) {
                delay(500.milliseconds)
                if (a.settingsInflated) a.updateHdVibrationUI()
            }
        }
    }
    if (index == MACRO_SETTINGS_INDEX) {
        a.refreshMacroList()
    }
    if (index == 8) {
        // 用户可能刚从系统设置返回，保活状态需要按最新权限重绘。
        a.renderKeepAliveSettingsUI()
    }
    if (index == LOG_SETTINGS_INDEX) a.startLogPageUpdates() else a.stopLogPageUpdates()
    if (index == 6) {
        // Re-read the phone sound-device list so hotplugged outputs show up.
        a.syncVoiceCoilUI()
        a.syncControllerAudioUI()
        a.audioPollingJob = a.lifecycleScope.launch {
            while (true) {
                delay(50.milliseconds)
                a.refreshAudioVCIndicators()
            }
        }
    }
}

/** Slides the old page up while fading it out, and the new page up while fading it in. */
private fun MainActivity.animatePageSwitch(pages: List<View>, oldPage: View?, newPage: View) {
    val a = this
    val offset = PAGE_SWITCH_OFFSET_DP * a.resources.displayMetrics.density
    pages.forEach { it.animate().cancel() }
    pages.forEach { p ->
        if (p !== oldPage && p !== newPage) {
            p.visibility = View.GONE
            p.translationY = 0f
            p.alpha = 1f
        }
    }
    if (oldPage != null && oldPage !== newPage && oldPage.isVisible) {
        oldPage.animate()
            .translationY(-offset)
            .alpha(0f)
            .setDuration(CATEGORY_SWITCH_DURATION)
            .setInterpolator(easeOutQuint())
            .withEndAction {
                oldPage.visibility = View.GONE
                oldPage.translationY = 0f
                oldPage.alpha = 1f
            }
            .start()
    }
    newPage.visibility = View.VISIBLE
    newPage.translationY = offset
    newPage.alpha = 0f
    newPage.animate()
        .translationY(0f)
        .alpha(1f)
        .setDuration(CATEGORY_SWITCH_DURATION)
        .setInterpolator(easeOutQuint())
        .start()
}

/** Wipes the sidebar item highlight from left to right while cross-fading its text color. */
private fun MainActivity.animateSidebarItem(button: Button, selected: Boolean, animate: Boolean) {
    val a = this
    val drawable = a.sidebarItemDrawables[button.id] ?: return
    val targetFill = if (selected) 1f else 0f
    val targetColor = if (selected) 0xFFFFFFFF.toInt() else 0xFF888888.toInt()
    a.sidebarAnimators.remove(button.id)?.cancel()
    if (!animate) {
        drawable.fill = targetFill
        drawable.invalidateSelf()
        button.setTextColor(targetColor)
        return
    }
    val fillAnimator = ValueAnimator.ofFloat(drawable.fill, targetFill).apply {
        addUpdateListener { anim ->
            drawable.fill = anim.animatedValue as Float
            drawable.invalidateSelf()
        }
    }
    val colorAnimator = ValueAnimator.ofArgb(button.currentTextColor, targetColor).apply {
        addUpdateListener { anim -> button.setTextColor(anim.animatedValue as Int) }
    }
    val set = AnimatorSet()
    set.playTogether(fillAnimator, colorAnimator)
    set.duration = CATEGORY_SWITCH_DURATION
    set.interpolator = easeOutQuint()
    set.start()
    a.sidebarAnimators[button.id] = set
}

internal fun MainActivity.setupSettings() {
    val a = this
    if (BuildConfig.DEBUG) {
        a.findViewById<TextView>(R.id.tvConnectionStatus).setOnLongClickListener {
            val diagnostics = a.externalKeyboardDiagnostics.render() +
                "mode=${a.viewModel.settings.value.connectionMode} connected=${a.viewModel.connectionState.value.connected} " +
                "canForward=${a.viewModel.connectionManager.canForwardExternalInput}\n" +
                a.viewModel.externalKeyboardTransportDiagnostics() + "\n" +
                a.externalMouseController.renderDiagnostics() + "\n" +
                a.physicalControllerDiagnostics.render(a.physicalControllerHandler)
            val clipboard = a.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("GKME input diagnostics", diagnostics))
            a.showToast("已复制键盘、鼠标和手柄诊断信息")
            true
        }
    }
    a.findViewById<Button>(R.id.btnSettingsBack).setOnClickListener { a.hideSettings() }

    // Category switching
    a.findViewById<Button>(R.id.btnCategoryConnection).setOnClickListener { a.selectSettingsCategory(0) }
    a.findViewById<Button>(R.id.btnCategoryPresets).setOnClickListener { a.selectSettingsCategory(1) }
    a.findViewById<Button>(R.id.btnCategoryMacros).setOnClickListener { a.selectSettingsCategory(MACRO_SETTINGS_INDEX) }
    a.findViewById<Button>(R.id.btnCategoryAppearance).setOnClickListener { a.selectSettingsCategory(3) }
    a.findViewById<Button>(R.id.btnCategoryPhysicalController).setOnClickListener { a.selectSettingsCategory(4) }
    a.findViewById<Button>(R.id.btnCategoryVibration).setOnClickListener { a.selectSettingsCategory(5) }
    a.findViewById<Button>(R.id.btnCategoryAudio).setOnClickListener { a.selectSettingsCategory(6) }
    a.findViewById<Button>(R.id.btnCategoryGyro).setOnClickListener { a.selectSettingsCategory(7) }
    a.findViewById<Button>(R.id.btnCategoryMisc).setOnClickListener { a.selectSettingsCategory(8) }
    a.findViewById<Button>(R.id.btnCategoryLog).setOnClickListener { a.selectSettingsCategory(LOG_SETTINGS_INDEX) }
    a.findViewById<Button>(R.id.btnCategoryAbout).setOnClickListener { a.selectSettingsCategory(ABOUT_SETTINGS_INDEX) }

    a.setupMacrosPage()
    a.setupLogPage()

    // Sliding sidebar highlight
    SETTINGS_CATEGORY_BUTTONS.forEach { id ->
        a.sidebarItemDrawables[id] = SidebarItemDrawable()
        a.findViewById<Button>(id).background = a.sidebarItemDrawables[id]
    }

    // Sidebar scrollbar
    a.findViewById<ScrollView>(R.id.scrollSidebar).apply {
        val aboutBtn = a.findViewById<View>(R.id.btnCategoryAbout) ?: return@apply
        viewTreeObserver.addOnGlobalLayoutListener {
            val aboutHeight = aboutBtn.height.coerceAtLeast(1)
            val visibleTop = maxOf(0, aboutBtn.top - scrollY)
            val visibleBottom = minOf(height, aboutBtn.bottom - scrollY)
            val visibleRatio = maxOf(0, visibleBottom - visibleTop).toFloat() / aboutHeight
            isVerticalScrollBarEnabled = visibleRatio < 0.5f
        }
    }

    // ── Presets page ──
    a.findViewById<Button>(R.id.switchEditMode).setOnClickListener {
        a.viewModel.updateEditMode(true)
        a.hideSettings()
        a.applyPreset(a.viewModel.currentPreset.value)
        a.gamepadLayout.enterEditMode()
    }

    // 恢复默认：将当前内置预设还原为出厂内置内容（弹窗确认后执行）
    a.findViewById<Button>(R.id.btnPresetRestoreDefault).setOnClickListener {
        val name = a.viewModel.settings.value.currentPresetName
        CustomDialog.showConfirm(
            a, getString(R.string.i18n_restore_defaults),
            getString(R.string.i18n_restore_built_in_layout_0_to_defaults, localizedPresetName(name)),
            positiveText = getString(R.string.i18n_restore_defaults), onPositive = {
                val preset = a.viewModel.restoreBuiltInPreset(name)
                if (preset != null) {
                    a.applyPreset(preset)
                    a.refreshPresetList()
                    a.showToast(getString(R.string.i18n_restored_0_to_defaults, localizedPresetName(name)))
                }
            })
    }

    val gridView = a.findViewById<WrapContentGridView>(R.id.gridPresets)
    gridView.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
        val infos = a.viewModel.presetInfos.value
        val info = infos.getOrNull(position) ?: return@OnItemClickListener
        a.loadPresetByName(info.name)
    }
    // 长按布局卡片后进入拖拽排序；松手时把新顺序写回仓库。
    // 注意：必须使用 GridView 的 item 长按回调，不能给卡片子 View 设置长按监听，
    // 否则子 View 会消费触摸事件，导致 GridView 的普通点击项回调失效。
    gridView.onItemLongClickListener = AdapterView.OnItemLongClickListener { _, view, position, _ ->
        val adapter = gridView.adapter as? PresetGridAdapter ?: return@OnItemLongClickListener false
        val name = adapter.nameAt(position) ?: return@OnItemLongClickListener false
        if (!adapter.beginDrag(name)) return@OnItemLongClickListener false
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val started = view.startDragAndDrop(
            ClipData.newPlainText("preset", name),
            View.DragShadowBuilder(view),
            null,
            0,
        )
        if (!started) adapter.cancelDragIfActive()
        started
    }
    gridView.setOnDragListener { _, event ->
        val adapter = gridView.adapter as? PresetGridAdapter
        if (adapter == null) return@setOnDragListener false
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> adapter.hasActiveDrag()
            DragEvent.ACTION_DRAG_LOCATION -> {
                val position = gridView.pointToPosition(
                    event.x.roundToInt(),
                    event.y.roundToInt(),
                )
                if (position != AdapterView.INVALID_POSITION) adapter.moveTo(position)
                true
            }
            DragEvent.ACTION_DROP -> {
                adapter.finishDrag()?.let { a.viewModel.reorderPresets(it) }
                true
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                // 拖到网格外释放时 ACTION_DROP 不会触发，此时恢复原顺序。
                adapter.cancelDragIfActive()
                true
            }
            else -> true
        }
    }

    a.findViewById<Button>(R.id.btnPresetNew).setOnClickListener { a.showNewPresetDialog() }
    a.findViewById<Button>(R.id.btnPresetImport).setOnClickListener {
        a.importPresetLauncher.launch(arrayOf("application/json", "*/*"))
    }
    a.findViewById<Button>(R.id.btnPresetExport).setOnClickListener {
        val name = a.viewModel.settings.value.currentPresetName
        a.exportPresetLauncher.launch("$name.json")
    }
    a.findViewById<Button>(R.id.btnPresetCopy).setOnClickListener {
        val current = a.viewModel.settings.value.currentPresetName
        a.showCopyPresetDialog(current)
    }
    a.findViewById<Button>(R.id.btnPresetRename).setOnClickListener {
        val infos = a.viewModel.presetInfos.value
        val current = a.viewModel.settings.value.currentPresetName
        val idx = infos.indexOfFirst { it.name == current }
        val name = if (idx >= 0) infos[idx].name else infos.firstOrNull()?.name ?: return@setOnClickListener
        if (a.viewModel.isBuiltInPreset(name)) { a.showToast(getString(R.string.i18n_built_in_layouts_cannot_be_renamed)); return@setOnClickListener }
        a.showRenameDialog(name)
    }

    a.findViewById<Button>(R.id.btnPresetDelete).setOnClickListener {
        val infos = a.viewModel.presetInfos.value
        val current = a.viewModel.settings.value.currentPresetName
        val idx = infos.indexOfFirst { it.name == current }
        val selected = if (idx >= 0) infos[idx].name else infos.firstOrNull()?.name ?: return@setOnClickListener
        if (a.viewModel.isBuiltInPreset(selected)) { a.showToast(getString(R.string.i18n_built_in_layouts_cannot_be_deleted)); return@setOnClickListener }
        CustomDialog.showConfirm(a, getString(R.string.i18n_delete_preset), getString(R.string.i18n_delete_0, selected),
            positiveText = getString(R.string.i18n_delete), onPositive = { a.viewModel.deletePreset(selected); a.refreshPresetList() })
    }

    // ── Controller page ──
    listOf(R.id.btnDisplayXbox to 0, R.id.btnDisplayPlaystation to 1, R.id.btnDisplaySwitch to 2)
        .forEach { (id, idx) ->
            a.findViewById<Button>(id).setOnClickListener {
                a.selectChipGroup(listOf(R.id.btnDisplayXbox, R.id.btnDisplayPlaystation, R.id.btnDisplaySwitch), idx)
                a.viewModel.updateDisplayMode(DisplayMode.entries[idx])
            }
        }

    // ── Audio page ──
    a.findViewById<Spinner>(R.id.spinnerVoiceCoil).apply {
        setOnTouchListener { _, _ ->
            a.voiceCoilUserSelecting = true
            false
        }
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!a.voiceCoilUserSelecting) return
                a.voiceCoilUserSelecting = false
                val device = a.voiceCoilDeviceEntries.getOrNull(pos) ?: return
                if (a.effectiveVoiceCoilDevice() != device) {
                    a.viewModel.updateVoiceCoilDevice(device)
                }
                a.updateVoiceCoilSwapUI(device)
                a.audioPlaybackService.resumeIfStopped()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {
                a.voiceCoilUserSelecting = false
            }
        }
    }
    a.findViewById<Switch>(R.id.switchSwapVoiceCoilMotors).setOnCheckedChangeListener { _, isChecked ->
        a.viewModel.updateSwapVoiceCoilMotors(isChecked)
        a.audioPlaybackService.resumeIfStopped()
    }
    a.bindForwardMicrophoneSwitch()
    a.setupControllerAudioSpinner(buildControllerAudioDeviceEntries()) { device ->
        a.viewModel.updateControllerAudioDevice(device)
        a.audioPlaybackService.resumeIfStopped()
    }

    // Audio VC indicator polling will be started in selectSettingsCategory when index == 6

    val connectionChipIds = listOf(R.id.btnConnWifi, R.id.btnConnBluetooth, R.id.btnConnUsb, R.id.btnConnLocal)
    listOf(R.id.btnConnWifi to 0, R.id.btnConnBluetooth to 1, R.id.btnConnUsb to 2, R.id.btnConnLocal to 3).forEach { (id, idx) ->
        a.findViewById<Button>(id).setOnClickListener {
            if (a.viewModel.connectionState.value.phase != ConnectionPhase.IDLE) {
                a.showToast(getString(R.string.i18n_stop_the_service_first))
                return@setOnClickListener
            }
            a.selectChipGroup(connectionChipIds, idx)
            val mode = ConnectionMode.entries[idx]
            a.viewModel.updateConnectionMode(mode)
            a.updateSettingsVisibility(mode)
        }
    }

    usbTransportChipIds.forEachIndexed { idx, id ->
        a.findViewById<Button>(id).setOnClickListener {
            if (a.viewModel.connectionState.value.phase != ConnectionPhase.IDLE) {
                a.showToast(getString(R.string.i18n_stop_the_service_first))
                return@setOnClickListener
            }
            a.selectChipGroup(usbTransportChipIds, idx)
            a.viewModel.updateUsbTransport(usbTransportUiOrder[idx])
        }
    }

    bluetoothTransportChipIds.forEachIndexed { idx, id ->
        a.findViewById<Button>(id).setOnClickListener {
            if (a.viewModel.connectionState.value.phase != ConnectionPhase.IDLE) {
                a.showToast(getString(R.string.i18n_stop_the_service_first))
                return@setOnClickListener
            }
            a.selectChipGroup(bluetoothTransportChipIds, idx)
            a.viewModel.updateBluetoothTransport(bluetoothTransportUiOrder[idx])
            a.updateSettingsVisibility(ConnectionMode.BLUETOOTH)
        }
    }

    val controlTypeChipIds = listOf(R.id.btnControlTypeController, R.id.btnControlTypeControlled)
    listOf(R.id.btnControlTypeController to 0, R.id.btnControlTypeControlled to 1).forEach { (id, idx) ->
        a.findViewById<Button>(id).setOnClickListener {
            if (a.viewModel.connectionState.value.phase != ConnectionPhase.IDLE) {
                a.showToast(getString(R.string.i18n_stop_the_service_first))
                return@setOnClickListener
            }
            a.selectChipGroup(controlTypeChipIds, idx)
            a.viewModel.updateControlType(ControlType.entries[idx])
        }
    }

    val targetChipIds = listOf(
        R.id.btnTargetWindows, R.id.btnTargetAndroid, R.id.btnTargetLinux,
        R.id.btnTargetAndroidGamepad, R.id.btnTargetUniversalKm, R.id.btnTargetWindowsGamepad
    )
    targetChipIds.forEachIndexed { idx, id ->
        a.findViewById<Button>(id).setOnClickListener {
            val platform = TargetPlatform.entries[idx]
            if (platform == a.viewModel.settings.value.targetPlatform) return@setOnClickListener
            CustomDialog.showConfirm(a, getString(R.string.i18n_switch_target_platform),
                getString(R.string.i18n_the_saved_paired_device_will_be_removed),
                positiveText = getString(R.string.i18n_ok), onPositive = {
                    a.selectChipGroup(targetChipIds, idx)
                    a.viewModel.switchTargetPlatform(platform)
                })
        }
    }

    val vgTypeChipIds = listOf(R.id.btnVgXbox, R.id.btnVgDs4, R.id.btnVgDualsense, R.id.btnVgSwitch)
    vgTypeChipIds.forEachIndexed { idx, id ->
        a.findViewById<Button>(id).setOnClickListener {
            a.selectChipGroup(vgTypeChipIds, idx)
            a.viewModel.updateVirtualGamepadType(VirtualGamepadType.entries[idx])
        }
    }

    // ── Vibration page ──
    a.findViewById<Spinner>(R.id.spinnerGameVibrationDevice).apply {
        setOnTouchListener { _, _ ->
            a.gameVibrationUserSelecting = true
            false
        }
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!a.gameVibrationUserSelecting) return
                a.gameVibrationUserSelecting = false
                val device = a.gameVibrationDeviceEntries.getOrNull(pos) ?: return
                if (a.effectiveGameVibrationDevice() != device) {
                    a.viewModel.updateGameVibrationDevice(device)
                }
                a.updateSwapMotorsUI(device)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {
                a.gameVibrationUserSelecting = false
            }
        }
    }
    a.findViewById<Switch>(R.id.switchSwapMotors).setOnCheckedChangeListener { _, isChecked ->
        when (a.effectiveGameVibrationDevice().type) {
            VibrationDeviceType.PHONE -> a.viewModel.updateSwapPhoneMotors(isChecked)
            VibrationDeviceType.CONTROLLER -> a.viewModel.updateSwapControllerMotors(isChecked)
            VibrationDeviceType.NONE -> {}
        }
    }

    a.setupHdVibrationEntry()

    a.findViewById<Spinner>(R.id.spinnerAdaptiveTriggerDevice).apply {
        setOnTouchListener { _, _ ->
            a.adaptiveTriggerUserSelecting = true
            false
        }
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!a.adaptiveTriggerUserSelecting) return
                a.adaptiveTriggerUserSelecting = false
                val device = a.adaptiveTriggerDeviceEntries.getOrNull(pos) ?: return
                if (a.effectiveAdaptiveTriggerDevice() != device) {
                    a.viewModel.updateAdaptiveTriggerDevice(device)
                }
                a.updateSwapAdaptiveTriggersUI(device)
                a.applyAdaptiveTriggerSettings()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {
                a.adaptiveTriggerUserSelecting = false
            }
        }
    }
    a.findViewById<Switch>(R.id.switchSwapAdaptiveTriggers).setOnCheckedChangeListener { _, isChecked ->
        a.viewModel.updateSwapAdaptiveTriggers(isChecked)
        a.applyAdaptiveTriggerSettings()
    }

    val pressTypeIds = listOf(
        R.id.btnVibPressTypeNone to VibrationType.NONE,
        R.id.btnVibPressTypeView to VibrationType.VIEW,
        R.id.btnVibPressTypeEffect to VibrationType.VIBRATION_EFFECT,
    )
    pressTypeIds.forEach { (id, type) ->
        a.findViewById<Button>(id).setOnClickListener {
            a.viewModel.updateVibrationPressType(type)
            a.updateVibrationUI()
        }
    }
    val releaseTypeIds = listOf(
        R.id.btnVibReleaseTypeNone to VibrationType.NONE,
        R.id.btnVibReleaseTypeView to VibrationType.VIEW,
        R.id.btnVibReleaseTypeEffect to VibrationType.VIBRATION_EFFECT,
    )
    releaseTypeIds.forEach { (id, type) ->
        a.findViewById<Button>(id).setOnClickListener {
            a.viewModel.updateVibrationReleaseType(type)
            a.updateVibrationUI()
        }
    }

    a.setupEffectSpinner(R.id.spinnerPressEffect, isPress = true)
    a.setupEffectSpinner(R.id.spinnerReleaseEffect, isPress = false)

    a.findViewById<SeekBar>(R.id.seekPressDuration).setOnSeekBarChangeListener(
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (progress < 1) { sb.progress = 1; return }
                a.viewModel.updateVibrationPressDuration(progress)
                a.findViewById<TextView>(R.id.tvPressDuration).text = getString(R.string.i18n_duration_0_ms, progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }
    )
    a.findViewById<SeekBar>(R.id.seekPressIntensity).setOnSeekBarChangeListener(
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                a.viewModel.updateVibrationPressIntensity(progress)
                a.findViewById<TextView>(R.id.tvPressIntensity).text = getString(R.string.i18n_intensity_0, progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }
    )

    a.findViewById<SeekBar>(R.id.seekPressFrequency).setOnSeekBarChangeListener(
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                a.viewModel.updateVibrationPressFrequency(progress)
                a.findViewById<TextView>(R.id.tvPressFrequency).text = frequencyLabel(progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }
    )

    a.findViewById<SeekBar>(R.id.seekReleaseDuration).setOnSeekBarChangeListener(
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (progress < 1) { sb.progress = 1; return }
                a.viewModel.updateVibrationReleaseDuration(progress)
                a.findViewById<TextView>(R.id.tvReleaseDuration).text = getString(R.string.i18n_duration_0_ms, progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }
    )
    a.findViewById<SeekBar>(R.id.seekReleaseIntensity).setOnSeekBarChangeListener(
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                a.viewModel.updateVibrationReleaseIntensity(progress)
                a.findViewById<TextView>(R.id.tvReleaseIntensity).text = getString(R.string.i18n_intensity_0, progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }
    )
    a.findViewById<SeekBar>(R.id.seekReleaseFrequency).setOnSeekBarChangeListener(
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                a.viewModel.updateVibrationReleaseFrequency(progress)
                a.findViewById<TextView>(R.id.tvReleaseFrequency).text = frequencyLabel(progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }
    )

    // Test button
    a.findViewById<Button>(R.id.btnTestVibration).setOnTouchListener { v, event ->
        when (event.action) {
            MotionEvent.ACTION_DOWN -> { v.performClick(); a.testHaptic(isPress = true); true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { a.testHaptic(isPress = false); true }
            else -> false
        }
    }

    // ── Gyro page ──
    a.findViewById<Spinner>(R.id.spinnerGyroSource).apply {
        setOnTouchListener { _, _ ->
            a.gyroSourceUserSelecting = true
            false
        }
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!a.gyroSourceUserSelecting) return
                a.gyroSourceUserSelecting = false
                val source = a.gyroSourceEntries.getOrNull(pos) ?: return
                if (source == a.currentGyroSource()) return
                a.applyGyroSource(source)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {
                a.gyroSourceUserSelecting = false
            }
        }
    }

    listOf(
        R.id.btnGyroOriLandscape to GyroOrientation.LANDSCAPE,
        R.id.btnGyroOriPortrait to GyroOrientation.PORTRAIT,
        R.id.btnGyroOriPortraitInverted to GyroOrientation.PORTRAIT_INVERTED,
    ).forEach { (id, orientation) ->
        a.findViewById<Button>(id).setOnClickListener {
            val locked = a.viewModel.currentPreset.value.gyroOrientation
            if (locked != null) {
                val name = a.viewModel.settings.value.currentPresetName
                a.showToast(getString(R.string.i18n_motion_orientation_is_locked_by_layout_0, localizedPresetName(name)))
                return@setOnClickListener
            }
            a.selectChipGroup(
                listOf(R.id.btnGyroOriLandscape, R.id.btnGyroOriPortrait, R.id.btnGyroOriPortraitInverted),
                orientation.ordinal
            )
            a.viewModel.updateGyroOrientation(orientation)
        }
    }

    a.findViewById<SeekBar>(R.id.seekGyroSensitivityX).apply {
        min = -3000
        isEnabled = false
        setOnTouchListener { _, _ -> true }
    }
    a.findViewById<SeekBar>(R.id.seekGyroSensitivityY).apply {
        min = -3000
        isEnabled = false
        setOnTouchListener { _, _ -> true }
    }
    a.findViewById<SeekBar>(R.id.seekGyroSensitivityZ).apply {
        min = -3000
        isEnabled = false
        setOnTouchListener { _, _ -> true }
    }

    // Controller gyro real-time display (read-only)
    listOf(R.id.seekControllerGyroX, R.id.seekControllerGyroY, R.id.seekControllerGyroZ).forEach { id ->
        a.findViewById<SeekBar>(id).apply {
            min = -3000
            isEnabled = false
            setOnTouchListener { _, _ -> true }
        }
    }

    // ── Physical Controller page ──
    a.findViewById<Spinner>(R.id.spinnerControllerDriver).apply {
        setOnTouchListener { _, _ ->
            a.controllerDriverUserSelecting = true
            false
        }
        val names = a.controllerDriverEntries.map { a.getString(it.displayNameRes) }.toTypedArray()
        adapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, names).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!a.controllerDriverUserSelecting) return
                a.controllerDriverUserSelecting = false
                val driver = a.controllerDriverEntries.getOrNull(pos) ?: return
                if (driver == a.viewModel.settings.value.controllerDriver) return
                a.viewModel.updateControllerDriver(driver)
                a.physicalControllerHandler.setDriver(driver)
                if (driver == com.zyz4.gkme.model.ControllerDriver.JOY_CON_PAIR) {
                    a.requestJoyConLightPermission()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {
                a.controllerDriverUserSelecting = false
            }
        }
    }

    a.findViewById<Button>(R.id.btnRedetectController).setOnClickListener {
        if (BuildConfig.DEBUG) a.physicalControllerDiagnostics.record("manual controller redetect")
        a.physicalControllerHandler.reconnect()
        if (a.physicalControllerHandler.driver == com.zyz4.gkme.model.ControllerDriver.JOY_CON_PAIR) {
            a.requestJoyConLightPermission()
        }
    }

    a.findViewById<Spinner>(R.id.spinnerPhysicalController).apply {
        setOnTouchListener { _, _ ->
            a.inputControllerUserSelecting = true
            false
        }
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!a.inputControllerUserSelecting) return
                a.inputControllerUserSelecting = false
                val index = a.inputControllerIndices.getOrNull(pos) ?: return
                if (a.viewModel.settings.value.inputControllerIndex != index) {
                    a.viewModel.updateInputControllerIndex(index)
                }
                a.physicalControllerHandler.inputControllerIndex = index
                a.syncPhysicalControllerState()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {
                a.inputControllerUserSelecting = false
            }
        }
    }

    // ── Misc page ──
    a.setupMiscPage()

    // ── Appearance page ──
    a.setupAppearancePage()

    // ── About page ──
    a.setupAboutPage()

    // ── Connection page ──
    a.setupConnectionPage()
    a.setupUnpairButton()

    a.viewModel.connectionManager.onRumbleRequest = { large, small ->
        a.physicalControllerHandler.rumble(large, small)
    }
    a.viewModel.connectionManager.onControllerVibrationRequest = { controllerIndex, leftAmp, rightAmp ->
        a.physicalControllerHandler.setControllerMotorsVibration(controllerIndex, leftAmp, rightAmp)
    }
    a.viewModel.connectionManager.onVoiceCoilMotorOutputUpdate = { leftAmp, rightAmp ->
        a.physicalControllerHandler.setVoiceCoilMotorOutput(leftAmp, rightAmp)
    }
    a.viewModel.connectionManager.onTriggerEffectsRequest = { leftEffect: ByteArray?, rightEffect: ByteArray? ->
        a.adaptiveTriggerHandler.onEffects(leftEffect, rightEffect)
    }
    a.viewModel.connectionManager.onTriggerRumbleRequest = { left: Int, right: Int ->
        a.adaptiveTriggerHandler.onTriggerRumble(left, right)
    }
}

internal fun MainActivity.setupEffectSpinner(spinnerId: Int, isPress: Boolean) {
    val a = this
    val spinner = a.findViewById<Spinner>(spinnerId)
    val names = HapticEffect.entries.map { a.getString(it.displayNameRes) }.toTypedArray()
    val adapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, names)
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    spinner.adapter = adapter
    spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
            val effect = HapticEffect.entries[pos]
            if (isPress) a.viewModel.updateVibrationPressViewEffect(effect)
            else a.viewModel.updateVibrationReleaseViewEffect(effect)
        }
        override fun onNothingSelected(parent: AdapterView<*>?) {}
    }
}

internal fun MainActivity.phoneMotorCount(): Int {
    val a = this
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        try {
            val vm = a.getSystemService(android.content.Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager
            vm?.vibratorIds?.size ?: 0
        } catch (_: Exception) { 0 }
    } else { 0 }
}

internal fun MainActivity.buildGameVibrationDeviceEntries(): List<VibrationDevice> {
    val a = this
    val entries = mutableListOf<VibrationDevice>()
    entries.add(VibrationDevice.PHONE)
    a.physicalControllerHandler.connectedControllers.value.forEachIndexed { index, _ ->
        entries.add(VibrationDevice.controller(index))
    }
    entries.add(VibrationDevice.NONE)
    return entries
}

internal fun MainActivity.updateGameVibrationDeviceAdapter(spinner: Spinner, entries: List<VibrationDevice>) {
    val a = this
    val names = entries.map { device ->
        when (device.type) {
            VibrationDeviceType.PHONE -> getString(R.string.i18n_phone_motor)
            VibrationDeviceType.NONE -> getString(R.string.i18n_none)
            VibrationDeviceType.CONTROLLER -> {
                val info = a.physicalControllerHandler.connectedControllers.value.getOrNull(device.controllerIndex)
                info?.name?.takeIf { it.isNotBlank() } ?: getString(R.string.i18n_gamepad_0, device.controllerIndex + 1)
            }
        }
    }.toTypedArray()
    val adapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, names)
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    spinner.adapter = adapter
}

internal fun MainActivity.selectedDeviceMotorCount(device: VibrationDevice): Int {
    val a = this
    return when (device.type) {
        VibrationDeviceType.PHONE -> a.phoneMotorCount()
        VibrationDeviceType.CONTROLLER ->
            a.physicalControllerHandler.connectedControllers.value.getOrNull(device.controllerIndex)?.motorCount ?: 0
        VibrationDeviceType.NONE -> 0
    }
}

internal fun MainActivity.updateSwapMotorsUI(device: VibrationDevice) {
    val a = this
    val s = a.viewModel.settings.value
    val showSwap = a.selectedDeviceMotorCount(device) >= 2
    a.findViewById<View>(R.id.layoutSwapMotors).visibility = if (showSwap) View.VISIBLE else View.GONE
    val sw = a.findViewById<Switch>(R.id.switchSwapMotors)
    sw.isChecked = when (device.type) {
        VibrationDeviceType.PHONE -> s.swapPhoneMotors
        VibrationDeviceType.CONTROLLER -> s.swapControllerMotors
        VibrationDeviceType.NONE -> false
    }
}

internal fun MainActivity.syncGameVibrationUI() {
    val a = this
    if (!a.settingsInflated) return
    val entries = a.buildGameVibrationDeviceEntries()
    a.gameVibrationDeviceEntries = entries
    val spinner = a.findViewById<Spinner>(R.id.spinnerGameVibrationDevice)
    a.updateGameVibrationDeviceAdapter(spinner, entries)

    val connectedCount = a.physicalControllerHandler.connectedControllers.value.size
    var selected = a.effectiveGameVibrationDevice()
    if (selected.type == VibrationDeviceType.CONTROLLER && selected.controllerIndex >= connectedCount) {
        selected = VibrationDevice.PHONE
    }
    val pos = entries.indexOf(selected).let { if (it >= 0) it else 0 }
    spinner.setSelection(pos)
    a.updateSwapMotorsUI(entries.getOrElse(pos) { VibrationDevice.PHONE })
}

// ── Adaptive trigger ─────────────────────────────────────

internal fun MainActivity.buildAdaptiveTriggerDeviceEntries(): List<AdaptiveTriggerDevice> {
    val a = this
    val entries = mutableListOf<AdaptiveTriggerDevice>()
    entries.add(AdaptiveTriggerDevice.PHONE_MOTOR)
    a.physicalControllerHandler.connectedControllers.value.forEachIndexed { index, info ->
        if (info.motorCount > 0) entries.add(AdaptiveTriggerDevice.controllerMotor(index))
        if (info.hasTriggerRumble || info.hasAdaptiveTrigger) {
            entries.add(AdaptiveTriggerDevice.controllerTrigger(index))
        }
    }
    entries.add(AdaptiveTriggerDevice.NONE)
    return entries
}

internal fun MainActivity.adaptiveTriggerDeviceName(device: AdaptiveTriggerDevice): String {
    val a = this
    val info = a.physicalControllerHandler.connectedControllers.value.getOrNull(device.controllerIndex)
    val controllerName = info?.name?.takeIf { it.isNotBlank() } ?: getString(R.string.i18n_gamepad_0, device.controllerIndex + 1)
    return when (device.type) {
        AdaptiveTriggerTargetType.PHONE_MOTOR -> getString(R.string.i18n_phone_motor)
        AdaptiveTriggerTargetType.CONTROLLER_MOTOR -> getString(R.string.i18n_0_motor, controllerName)
        AdaptiveTriggerTargetType.CONTROLLER_TRIGGER -> getString(R.string.i18n_0_trigger, controllerName)
        AdaptiveTriggerTargetType.NONE -> getString(R.string.i18n_none)
    }
}

internal fun MainActivity.updateAdaptiveTriggerDeviceAdapter(
    spinner: Spinner, entries: List<AdaptiveTriggerDevice>,
) {
    val a = this
    val names = entries.map { a.adaptiveTriggerDeviceName(it) }.toTypedArray()
    val adapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, names)
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    spinner.adapter = adapter
}

/** Left/right output channels available for the selected adaptive-trigger target. A controller
 *  trigger target always has two triggers; motor targets need two motors to swap. */
internal fun MainActivity.selectedAdaptiveTriggerMotorCount(device: AdaptiveTriggerDevice): Int {
    val a = this
    return when (device.type) {
        AdaptiveTriggerTargetType.PHONE_MOTOR -> a.phoneMotorCount()
        AdaptiveTriggerTargetType.CONTROLLER_MOTOR ->
            a.physicalControllerHandler.connectedControllers.value.getOrNull(device.controllerIndex)?.motorCount ?: 0
        AdaptiveTriggerTargetType.CONTROLLER_TRIGGER -> 2
        AdaptiveTriggerTargetType.NONE -> 0
    }
}

internal fun MainActivity.updateSwapAdaptiveTriggersUI(device: AdaptiveTriggerDevice) {
    val a = this
    val showSwap = a.selectedAdaptiveTriggerMotorCount(device) >= 2
    a.findViewById<View>(R.id.layoutSwapAdaptiveTriggers).visibility = if (showSwap) View.VISIBLE else View.GONE
    a.findViewById<Switch>(R.id.switchSwapAdaptiveTriggers).isChecked =
        a.viewModel.settings.value.swapAdaptiveTriggers
}

internal fun MainActivity.syncAdaptiveTriggerUI() {
    val a = this
    if (!a.settingsInflated) return
    val entries = a.buildAdaptiveTriggerDeviceEntries()
    a.adaptiveTriggerDeviceEntries = entries
    val spinner = a.findViewById<Spinner>(R.id.spinnerAdaptiveTriggerDevice)
    a.updateAdaptiveTriggerDeviceAdapter(spinner, entries)

    val connectedCount = a.physicalControllerHandler.connectedControllers.value.size
    var selected = a.effectiveAdaptiveTriggerDevice()
    val missingController = selected.type != AdaptiveTriggerTargetType.PHONE_MOTOR &&
        selected.type != AdaptiveTriggerTargetType.NONE &&
        (selected.controllerIndex >= connectedCount || selected !in entries)
    if (missingController) {
        selected = AdaptiveTriggerDevice.NONE
    }
    val pos = entries.indexOf(selected).let { if (it >= 0) it else entries.size - 1 }
    spinner.setSelection(pos)
    a.updateSwapAdaptiveTriggersUI(entries.getOrElse(pos) { AdaptiveTriggerDevice.NONE })
    a.applyAdaptiveTriggerSettings()
}

/** The adaptive-trigger target of the active set (connected vs disconnected). */
internal fun MainActivity.effectiveAdaptiveTriggerDevice(): AdaptiveTriggerDevice =
    viewModel.settings.value.adaptiveTriggerDeviceFor(physicalControllerHandler.isConnected.value)

/** Pushes the selected adaptive-trigger target into the adaptive-trigger handler. */
internal fun MainActivity.applyAdaptiveTriggerSettings() {
    val a = this
    val s = a.viewModel.settings.value
    a.adaptiveTriggerHandler.setTarget(
        s.adaptiveTriggerDeviceFor(a.physicalControllerHandler.isConnected.value),
        s.swapAdaptiveTriggers,
    )
}

/** The game-rumble target of the active set (connected vs disconnected). */
internal fun MainActivity.effectiveGameVibrationDevice(): VibrationDevice =
    viewModel.settings.value.gameVibrationDeviceFor(physicalControllerHandler.isConnected.value)

/** The voice-coil target of the active set (connected vs disconnected). */
internal fun MainActivity.effectiveVoiceCoilDevice(): AudioDevice =
    viewModel.settings.value.voiceCoilDeviceFor(physicalControllerHandler.isConnected.value)

/**
 * Pushes the settings of the active (connected vs disconnected) set into the physical
 * controller handler: game rumble target, gyro source index and controller-gyro flag.
 */
internal fun MainActivity.applyEffectivePhysicalControllerSettings() {
    val a = this
    val s = a.viewModel.settings.value
    val connected = a.physicalControllerHandler.isConnected.value
    a.physicalControllerHandler.gameVibrationDevice = s.gameVibrationDeviceFor(connected)
    a.physicalControllerHandler.gyroControllerIndex = s.gyroControllerIndexFor(connected)
    a.physicalControllerHandler.onControllerGyroSettingChanged(
        s.gyroSourceFor(connected).type == GyroSourceType.CONTROLLER
    )
    a.applyAdaptiveTriggerSettings()
}

internal fun MainActivity.buildInputControllerIndices(): List<Int> {
    val a = this
    val indices = mutableListOf<Int>()
    a.physicalControllerHandler.connectedControllers.value.forEachIndexed { index, _ -> indices.add(index) }
    indices.add(-1)
    return indices
}

internal fun MainActivity.updateInputControllerAdapter(spinner: Spinner, indices: List<Int>) {
    val a = this
    val names = indices.map { index ->
        if (index < 0) {
            getString(R.string.i18n_no_gamepad)
        } else {
            a.physicalControllerHandler.connectedControllers.value.getOrNull(index)?.name
                ?.takeIf { it.isNotBlank() } ?: getString(R.string.i18n_gamepad_0, index + 1)
        }
    }.toTypedArray()
    val adapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, names)
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    spinner.adapter = adapter
}

internal fun MainActivity.syncControllerDriverUI() {
    val a = this
    if (!a.settingsInflated) return
    val spinner = a.findViewById<Spinner>(R.id.spinnerControllerDriver)
    val pos = a.controllerDriverEntries.indexOf(a.viewModel.settings.value.controllerDriver)
        .let { if (it >= 0) it else 0 }
    spinner.setSelection(pos)
}

internal fun MainActivity.syncPhysicalControllerUI() {
    val a = this
    if (!a.settingsInflated) return
    a.syncControllerDriverUI()
    val indices = a.buildInputControllerIndices()
    a.inputControllerIndices = indices
    val controllerCount = indices.size - 1
    val setting = a.viewModel.settings.value.inputControllerIndex
    var effective = setting
    if (effective !in 0 until controllerCount) {
        effective = if (controllerCount > 0) 0 else -1
        if (controllerCount > 0 && setting != effective) {
            a.viewModel.updateInputControllerIndex(effective)
        }
    }
    val spinner = a.findViewById<Spinner>(R.id.spinnerPhysicalController)
    val pos = indices.indexOf(effective).let { if (it >= 0) it else indices.size - 1 }
    a.updateInputControllerAdapter(spinner, indices)
    spinner.setSelection(pos)
    a.syncControllerDetailUI()
}

/** The controller currently selected as the input source, or null when none is active. */
internal fun MainActivity.currentInputControllerInfo(): ControllerInfo? {
    val a = this
    val index = a.viewModel.settings.value.inputControllerIndex
    if (index < 0) return null
    return a.physicalControllerHandler.connectedControllers.value.getOrNull(index)
}

internal fun MainActivity.controllerDetailVibrationText(info: ControllerInfo?): String = when {
    info == null -> getString(R.string.i18n_disconnected_7f3a55)
    info.motorCount <= 0 -> getString(R.string.i18n_unsupported)
    else -> getString(R.string.i18n_0_motors, info.motorCount)
}

internal fun MainActivity.controllerDetailGyroText(info: ControllerInfo?): String =
    when {
        info == null -> getString(R.string.i18n_disconnected_7f3a55)
        info.hasGyro -> getString(R.string.i18n_supported)
        else -> getString(R.string.i18n_unsupported)
    }

internal fun MainActivity.controllerDetailTouchpadText(info: ControllerInfo?): String =
    when {
        info == null -> getString(R.string.i18n_disconnected_7f3a55)
        info.hasTouchpad -> getString(R.string.i18n_supported)
        else -> getString(R.string.i18n_unsupported)
    }

internal fun MainActivity.controllerDetailTriggerText(info: ControllerInfo?): String = when {
    info == null -> getString(R.string.i18n_disconnected_7f3a55)
    info.hasAdaptiveTrigger -> getString(R.string.i18n_adaptive_trigger)
    info.hasTriggerRumble -> getString(R.string.i18n_linear_trigger_with_vibration)
    info.hasAnalogTrigger -> getString(R.string.i18n_linear_trigger)
    else -> getString(R.string.i18n_non_linear_trigger)
}

/** Refreshes the read-only detail card for the controller selected as the input source. */
internal fun MainActivity.syncControllerDetailUI() {
    val a = this
    if (!a.settingsInflated) return
    val info = a.currentInputControllerInfo()
    a.findViewById<TextView>(R.id.tvControllerDetailDriver).text =
        if (info == null) getString(R.string.i18n_disconnected_7f3a55) else a.getString(a.physicalControllerHandler.activeDriver.value.displayNameRes)
    a.findViewById<TextView>(R.id.tvControllerDetailVibration).text =
        a.controllerDetailVibrationText(info)
    a.findViewById<TextView>(R.id.tvControllerDetailGyro).text =
        a.controllerDetailGyroText(info)
    a.findViewById<TextView>(R.id.tvControllerDetailTouchpad).text =
        a.controllerDetailTouchpadText(info)
    a.findViewById<TextView>(R.id.tvControllerDetailTrigger).text =
        a.controllerDetailTriggerText(info)
}

internal fun MainActivity.currentGyroSource(): GyroSource {
    val a = this
    val connected = a.physicalControllerHandler.isConnected.value
    return a.viewModel.settings.value.gyroSourceFor(connected)
}

internal fun MainActivity.applyGyroSource(source: GyroSource) {
    val a = this
    val connected = a.physicalControllerHandler.isConnected.value
    a.viewModel.updateGyroSource(source)
    a.physicalControllerHandler.gyroControllerIndex =
        a.viewModel.settings.value.gyroControllerIndexFor(connected)
    a.physicalControllerHandler.onControllerGyroSettingChanged(source.type == GyroSourceType.CONTROLLER)
    a.updateGyroSourceVisibility(source)
}

internal fun MainActivity.gyroSourceDisplayName(source: GyroSource): String {
    val controllers = physicalControllerHandler.connectedControllers.value
    return when (source.type) {
        GyroSourceType.CONTROLLER ->
            controllers.getOrNull(source.controllerIndex)?.name?.takeIf { it.isNotBlank() }
                ?: getString(R.string.i18n_gamepad_0, source.controllerIndex + 1)
        GyroSourceType.PHONE -> getString(R.string.i18n_phone_gyro)
        GyroSourceType.NONE -> getString(R.string.i18n_no_motion)
    }
}

internal fun MainActivity.updateGyroSourceVisibility(source: GyroSource) {
    val a = this
    val isPhone = source.type == GyroSourceType.PHONE
    val isController = source.type == GyroSourceType.CONTROLLER
    a.findViewById<View>(R.id.layoutGyroOrientation).visibility =
        if (isPhone) View.VISIBLE else View.GONE
    a.findViewById<TextView>(R.id.tvControllerGyroNote).visibility =
        if (isController) View.VISIBLE else View.GONE

    // Column titles follow the actual selected source (controller name, not a fixed label).
    val ctrlSource = if (isController) source
        else GyroSource.controller(
            a.viewModel.settings.value.gyroControllerIndexFor(a.physicalControllerHandler.isConnected.value)
        )
    a.findViewById<TextView>(R.id.tvPhoneGyroTitle).text = a.gyroSourceDisplayName(GyroSource.PHONE)
    a.findViewById<TextView>(R.id.tvControllerGyroTitle).text = a.gyroSourceDisplayName(ctrlSource)

    val phoneCol = a.findViewById<View>(R.id.layoutPhoneGyroDisplay)
    val ctrlCol = a.findViewById<View>(R.id.layoutControllerGyroDisplay)
    phoneCol.visibility = if (isPhone) View.VISIBLE else View.GONE
    ctrlCol.visibility = if (isController) View.VISIBLE else View.GONE
    (phoneCol.layoutParams as? LinearLayout.LayoutParams)?.weight = if (isPhone && !isController) 2f else 1f
    (ctrlCol.layoutParams as? LinearLayout.LayoutParams)?.weight = if (isController && !isPhone) 2f else 1f
}

internal fun MainActivity.buildGyroSourceEntries(): List<GyroSource> {
    val a = this
    val entries = mutableListOf<GyroSource>()
    a.physicalControllerHandler.connectedControllers.value.forEachIndexed { index, _ ->
        entries.add(GyroSource.controller(index))
    }
    entries.add(GyroSource.PHONE)
    entries.add(GyroSource.NONE)
    return entries
}

internal fun MainActivity.updateGyroSourceAdapter(spinner: Spinner, entries: List<GyroSource>) {
    val a = this
    val names = entries.map { a.gyroSourceDisplayName(it) }.toTypedArray()
    val adapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, names)
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    spinner.adapter = adapter
}

internal fun MainActivity.syncGyroSourceUI() {
    val a = this
    if (!a.settingsInflated) return
    val entries = a.buildGyroSourceEntries()
    a.gyroSourceEntries = entries
    val spinner = a.findViewById<Spinner>(R.id.spinnerGyroSource)
    a.updateGyroSourceAdapter(spinner, entries)
    var source = a.currentGyroSource()
    if (source.type == GyroSourceType.CONTROLLER &&
        source.controllerIndex >= a.physicalControllerHandler.connectedControllers.value.size
    ) {
        source = GyroSource.PHONE
    }
    val pos = entries.indexOf(source).let { if (it >= 0) it else entries.size - 1 }
    spinner.setSelection(pos)
    a.updateGyroSourceVisibility(entries.getOrElse(pos) { GyroSource.PHONE })
}

internal fun MainActivity.buildControllerAudioDeviceEntries(): List<AudioDevice> {
    val a = this
    val entries = mutableListOf<AudioDevice>()
    // Sound devices come first so the "first enumerated device" default is index 0.
    AudioOutput.devices().forEach { device ->
        entries.add(AudioDevice.soundDevice(device.id, device.name))
    }
    a.physicalControllerHandler.connectedControllers.value.forEachIndexed { index, _ ->
        if (a.physicalControllerHandler.controllerSupportsAudio(index)) {
            entries.add(AudioDevice.controller(index))
        }
    }
    entries.add(AudioDevice.NONE)
    return entries
}

internal fun MainActivity.buildVoiceCoilDeviceEntries(): List<AudioDevice> {
    val a = this
    val entries = mutableListOf<AudioDevice>()
    a.physicalControllerHandler.connectedControllers.value.forEachIndexed { index, _ ->
        entries.add(AudioDevice.controller(index))
    }
    entries.add(AudioDevice.PHONE_MOTOR)
    // AudioManager enumerates the system's sound devices, including the phone speaker
    // as a regular device (built-in speaker, USB, Bluetooth...).
    AudioOutput.devices().forEach { device ->
        entries.add(AudioDevice.soundDevice(device.id, device.name))
    }
    entries.add(AudioDevice.NONE)
    return entries
}

internal fun MainActivity.updateVoiceCoilDeviceAdapter(spinner: Spinner, entries: List<AudioDevice>) {
    val a = this
    val controllers = a.physicalControllerHandler.connectedControllers.value
    val names = entries.map { device ->
        when (device.type) {
            AudioDeviceType.CONTROLLER ->
                controllers.getOrNull(device.controllerIndex)?.name?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.i18n_gamepad_0, device.controllerIndex + 1)
            AudioDeviceType.PHONE_MOTOR -> getString(R.string.i18n_phone_motor)
            AudioDeviceType.PHONE_SPEAKER -> getString(R.string.i18n_phone_speaker)
            AudioDeviceType.SOUND_DEVICE -> {
                val name = device.deviceName
                if (device.deviceId == AudioDevice.AUTO_SOUND_DEVICE_ID || name.isBlank() || name == "默认设备") {
                    getString(R.string.i18n_default_device)
                } else name
            }
            AudioDeviceType.NONE -> getString(R.string.i18n_none)
        }
    }.toTypedArray()
    val adapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, names)
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    spinner.adapter = adapter
}

internal fun MainActivity.selectedVoiceCoilMotorCount(device: AudioDevice): Int {
    val a = this
    return when (device.type) {
        AudioDeviceType.PHONE_MOTOR -> a.phoneMotorCount()
        AudioDeviceType.CONTROLLER ->
            a.physicalControllerHandler.connectedControllers.value.getOrNull(device.controllerIndex)?.motorCount ?: 0
        else -> 0
    }
}

internal fun MainActivity.updateVoiceCoilSwapUI(device: AudioDevice) {
    val a = this
    val showSwap = a.selectedVoiceCoilMotorCount(device) >= 2
    a.findViewById<View>(R.id.layoutSwapVoiceCoilMotors).visibility = if (showSwap) View.VISIBLE else View.GONE
    a.findViewById<Switch>(R.id.switchSwapVoiceCoilMotors).isChecked = a.viewModel.settings.value.swapVoiceCoilMotors
}

internal fun MainActivity.syncVoiceCoilUI() {
    val a = this
    if (!a.settingsInflated) return
    val entries = a.buildVoiceCoilDeviceEntries()
    a.voiceCoilDeviceEntries = entries
    val spinner = a.findViewById<Spinner>(R.id.spinnerVoiceCoil)
    a.updateVoiceCoilDeviceAdapter(spinner, entries)
    val connectedCount = a.physicalControllerHandler.connectedControllers.value.size
    var selected = a.effectiveVoiceCoilDevice()
    if (selected.type == AudioDeviceType.CONTROLLER && selected.controllerIndex >= connectedCount) {
        selected = AudioDevice.PHONE_MOTOR
    }
    if (selected.type == AudioDeviceType.SOUND_DEVICE &&
        selected.deviceId != AudioDevice.AUTO_SOUND_DEVICE_ID &&
        entries.none { it.type == AudioDeviceType.SOUND_DEVICE && it.deviceId == selected.deviceId }
    ) {
        // The saved device is gone (unplugged / id changed): fall back to the default.
        selected = AudioDevice.PHONE_MOTOR
    }
    val autoDevice = selected.deviceId == AudioDevice.AUTO_SOUND_DEVICE_ID
    val pos = entries.indexOfFirst {
        when (selected.type) {
            AudioDeviceType.SOUND_DEVICE ->
                it.type == AudioDeviceType.SOUND_DEVICE &&
                    (autoDevice || it.deviceId == selected.deviceId)
            else -> it.type == selected.type && it.controllerIndex == selected.controllerIndex
        }
    }.let { index ->
        if (index >= 0) index
        else entries.indexOfFirst { it.type == AudioDeviceType.PHONE_MOTOR }.coerceAtLeast(0)
    }
    spinner.setSelection(pos)
    a.updateVoiceCoilSwapUI(entries.getOrElse(pos) { AudioDevice.PHONE_MOTOR })
}

internal fun MainActivity.setupControllerAudioSpinner(
    entries: List<AudioDevice>,
    onChanged: (AudioDevice) -> Unit,
) {
    val a = this
    val spinner = a.findViewById<Spinner>(R.id.spinnerControllerAudio)
    spinner.setOnTouchListener { _, _ ->
        a.controllerAudioUserSelecting = true
        false
    }
    a.audioControllerDeviceEntries = entries
    a.updateControllerAudioAdapter(spinner)
    spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
            if (!a.controllerAudioUserSelecting) return
            a.controllerAudioUserSelecting = false
            if (pos < a.audioControllerDeviceEntries.size) onChanged(a.audioControllerDeviceEntries[pos])
        }
        override fun onNothingSelected(parent: AdapterView<*>?) {
            a.controllerAudioUserSelecting = false
        }
    }
}

/** Rebuilds the controller-audio list (sound devices + controller USB speakers) and syncs it. */
internal fun MainActivity.syncControllerAudioUI() {
    val a = this
    if (!a.settingsInflated) return
    val entries = a.buildControllerAudioDeviceEntries()
    a.audioControllerDeviceEntries = entries
    val spinner = a.findViewById<Spinner>(R.id.spinnerControllerAudio)
    a.updateControllerAudioAdapter(spinner)
    val selected = a.viewModel.settings.value.controllerAudioDevice
    val autoDevice = selected.type == AudioDeviceType.SOUND_DEVICE &&
        selected.deviceId == AudioDevice.AUTO_SOUND_DEVICE_ID
    val pos = entries.indexOfFirst {
        when (selected.type) {
            AudioDeviceType.SOUND_DEVICE ->
                it.type == AudioDeviceType.SOUND_DEVICE &&
                    (autoDevice || it.deviceId == selected.deviceId)
            AudioDeviceType.CONTROLLER ->
                it.type == AudioDeviceType.CONTROLLER && it.controllerIndex == selected.controllerIndex
            else -> it.type == selected.type
        }
    }.let { if (it >= 0) it else 0 }
    spinner.setSelection(pos)
}

internal fun MainActivity.updateControllerAudioAdapter(spinner: Spinner) {
    val a = this
    val controllers = a.physicalControllerHandler.connectedControllers.value
    val names = a.audioControllerDeviceEntries.map { device ->
        when (device.type) {
            AudioDeviceType.CONTROLLER ->
                controllers.getOrNull(device.controllerIndex)?.name?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.i18n_gamepad_0, device.controllerIndex + 1)
            AudioDeviceType.SOUND_DEVICE -> {
                val name = device.deviceName
                if (device.deviceId == AudioDevice.AUTO_SOUND_DEVICE_ID || name.isBlank() || name == "默认设备") {
                    getString(R.string.i18n_default_device)
                } else name
            }
            AudioDeviceType.PHONE_MOTOR,
            AudioDeviceType.PHONE_SPEAKER -> getString(R.string.i18n_phone_motor)
            AudioDeviceType.NONE -> getString(R.string.i18n_none)
        }
    }.toTypedArray()
    val adapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, names)
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    spinner.adapter = adapter
}

@SuppressLint("SetTextI18n")
internal fun MainActivity.refreshAudioVCIndicators() {
    val a = this
    val info = a.audioPlaybackService.trackInfo.value
    a.findViewById<ProgressBar>(R.id.progressLeftVC)?.progress = info.leftVoiceCoilAmplitude
    a.findViewById<ProgressBar>(R.id.progressRightVC)?.progress = info.rightVoiceCoilAmplitude
    a.findViewById<TextView>(R.id.tvLeftVCValue)?.text = info.leftVoiceCoilAmplitude.toString()
    a.findViewById<TextView>(R.id.tvRightVCValue)?.text = info.rightVoiceCoilAmplitude.toString()
    val controllerAmp = info.controllerAudioAmplitude
    a.findViewById<ProgressBar>(R.id.progressControllerAudio)?.progress = controllerAmp
    a.findViewById<TextView>(R.id.tvControllerAudioValue)?.text = controllerAmp.toString()
    val microphoneAmp = a.viewModel.microphoneAmplitude
    a.findViewById<ProgressBar>(R.id.progressMicrophone)?.progress = microphoneAmp
    a.findViewById<TextView>(R.id.tvMicrophoneValue)?.text = microphoneAmp.toString()
}

private fun MainActivity.frequencyLabel(he: Int): String =
    getString(R.string.i18n_frequency_0_1_hz, he, RichTapFrequency.heToHz(he).roundToInt())

@SuppressLint("SetTextI18n")
internal fun MainActivity.updateVibrationUI() {
    val a = this
    val s = a.viewModel.settings.value

    a.selectChipGroup(listOf(R.id.btnVibPressTypeNone, R.id.btnVibPressTypeView, R.id.btnVibPressTypeEffect),
        s.vibrationPressType.ordinal)
    a.findViewById<View>(R.id.layoutPressViewEffects).visibility =
        if (s.vibrationPressType == VibrationType.VIEW) View.VISIBLE else View.GONE
    a.findViewById<View>(R.id.layoutPressVibEffect).visibility =
        if (s.vibrationPressType == VibrationType.VIBRATION_EFFECT) View.VISIBLE else View.GONE
    a.findViewById<Spinner>(R.id.spinnerPressEffect).setSelection(s.vibrationPressViewEffect.ordinal)
    a.findViewById<TextView>(R.id.tvPressDuration).text = getString(R.string.i18n_duration_0_ms, s.vibrationPressDuration)
    a.findViewById<TextView>(R.id.tvPressIntensity).text = getString(R.string.i18n_intensity_0, s.vibrationPressIntensity)
    a.findViewById<SeekBar>(R.id.seekPressDuration).progress = s.vibrationPressDuration
    a.findViewById<SeekBar>(R.id.seekPressIntensity).progress = s.vibrationPressIntensity
    a.findViewById<TextView>(R.id.tvPressFrequency).text = frequencyLabel(s.vibrationPressFrequency)
    a.findViewById<SeekBar>(R.id.seekPressFrequency).progress = s.vibrationPressFrequency

    a.selectChipGroup(listOf(R.id.btnVibReleaseTypeNone, R.id.btnVibReleaseTypeView, R.id.btnVibReleaseTypeEffect),
        s.vibrationReleaseType.ordinal)
    a.findViewById<View>(R.id.layoutReleaseViewEffects).visibility =
        if (s.vibrationReleaseType == VibrationType.VIEW) View.VISIBLE else View.GONE
    a.findViewById<View>(R.id.layoutReleaseVibEffect).visibility =
        if (s.vibrationReleaseType == VibrationType.VIBRATION_EFFECT) View.VISIBLE else View.GONE
    a.findViewById<Spinner>(R.id.spinnerReleaseEffect).setSelection(s.vibrationReleaseViewEffect.ordinal)
    a.findViewById<TextView>(R.id.tvReleaseDuration).text = getString(R.string.i18n_duration_0_ms, s.vibrationReleaseDuration)
    a.findViewById<TextView>(R.id.tvReleaseIntensity).text = getString(R.string.i18n_intensity_0, s.vibrationReleaseIntensity)
    a.findViewById<SeekBar>(R.id.seekReleaseDuration).progress = s.vibrationReleaseDuration
    a.findViewById<SeekBar>(R.id.seekReleaseIntensity).progress = s.vibrationReleaseIntensity
    a.findViewById<TextView>(R.id.tvReleaseFrequency).text = frequencyLabel(s.vibrationReleaseFrequency)
    a.findViewById<SeekBar>(R.id.seekReleaseFrequency).progress = s.vibrationReleaseFrequency
}

internal fun MainActivity.testHaptic(isPress: Boolean) {
    val a = this
    val s = a.viewModel.settings.value
    val type = if (isPress) s.vibrationPressType else s.vibrationReleaseType
    when (type) {
        VibrationType.NONE -> return
        VibrationType.VIEW -> {
            val e = if (isPress) s.vibrationPressViewEffect else s.vibrationReleaseViewEffect
            // 同 performHaptic：高清震动下系统效果会被 RichTap 抢占，改用预置效果替换。
            if (PhoneHdHaptics.playPrebaked(e.prebakedId)) return
            a.gamepadLayout.performHapticFeedback(a.hapticEffectToConstant(e))
        }
        VibrationType.VIBRATION_EFFECT -> {
            val dur = (if (isPress) s.vibrationPressDuration else s.vibrationReleaseDuration).coerceAtLeast(1)
            val amp = if (isPress) s.vibrationPressIntensity else s.vibrationReleaseIntensity
            val freq = if (isPress) s.vibrationPressFrequency else s.vibrationReleaseFrequency
            if (PhoneHdHaptics.playEffect(amp, dur, freq)) return
            a.vibrator.cancel()
            a.vibrator.vibrate(VibrationEffect.createOneShot(dur.toLong(), amp.coerceIn(0, 255)))
        }
    }
}

internal fun MainActivity.setupUnpairButton() {
    val a = this
    val nameView = a.findViewById<TextView>(R.id.tvPairedDeviceName)
    a.findViewById<Button>(R.id.btnUnpairDevice).setOnClickListener {
        val deviceName = nameView.text.toString()
        CustomDialog.showConfirm(a, getString(R.string.i18n_unpair),
            getString(R.string.i18n_unpair_from_0_you_will_need_to_pair_agai, deviceName),
            positiveText = getString(R.string.i18n_unpair), onPositive = { a.viewModel.unpairDevice() })
    }
}

internal fun MainActivity.setupMiscPage() {
    val a = this
    val languages = AppLocale.availableLanguages(a)
    val languageSpinner = a.findViewById<Spinner>(R.id.spinnerLanguage)
    val languageAdapter = ArrayAdapter(
        a, android.R.layout.simple_spinner_item, languages.map { it.label }
    )
    languageAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    languageSpinner.adapter = languageAdapter
    languageSpinner.setSelection(languages.indexOfFirst { it.code == AppLocale.storedLanguage(a) }.coerceAtLeast(0))
    languageSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            val code = languages.getOrNull(position)?.code ?: return
            if (code != AppLocale.storedLanguage(a) && AppLocale.setLanguage(a, code)) {
                a.recreate()
            }
        }

        override fun onNothingSelected(parent: AdapterView<*>?) {}
    }

    a.findViewById<Switch>(R.id.switchKeepScreenOn).setOnCheckedChangeListener { _, isChecked ->
        a.viewModel.updateKeepScreenOn(isChecked)
        if (isChecked) {
            a.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            a.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    listOf(R.id.rowScreenOff, R.id.btnScreenOff).forEach { id ->
        a.findViewById<View>(id).setOnClickListener { a.enterScreenOffMode() }
    }

    // ── Settings button wheel actions ──
    a.setupSettingsButtonWheelSection()
    a.syncSettingsButtonWheelUI(a.viewModel.settings.value)
    a.findViewById<Button>(R.id.btnWheelFourWay).setOnClickListener {
        a.viewModel.updateSettingsButtonFourWay(true)
        a.syncSettingsButtonWheelUI(a.viewModel.settings.value)
    }
    a.findViewById<Button>(R.id.btnWheelEightWay).setOnClickListener {
        a.viewModel.updateSettingsButtonFourWay(false)
        a.syncSettingsButtonWheelUI(a.viewModel.settings.value)
    }

    a.findViewById<SeekBar>(R.id.seekFloatingOpacity).setOnSeekBarChangeListener(
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                a.findViewById<TextView>(R.id.tvFloatingOpacity).text =
                    a.getString(R.string.i18n_0_percent, progress)
                if (fromUser) a.viewModel.updateFloatingOpacity(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }
    )

    listOf(R.id.rowFloatingMode, R.id.btnFloatingMode).forEach { id ->
        a.findViewById<View>(id).setOnClickListener { a.enterFloatingMode() }
    }

    // ── Background keep-alive ──
    listOf(R.id.rowKeepAlive, R.id.btnKeepAliveAction).forEach { id ->
        a.findViewById<View>(id).setOnClickListener { a.openKeepAliveSettings() }
    }
    a.renderKeepAliveSettingsUI()
}

/** 刷新「杂项 → 后台保活」的状态与按钮文案（悬浮窗 / 电池白名单 / 应用详情）。 */
internal fun MainActivity.renderKeepAliveSettingsUI() {
    val a = this
    if (!a.settingsInflated) return
    a.findViewById<TextView>(R.id.tvKeepAliveStatus).text = KeepAliveSettings.statusText(a)
    a.findViewById<Button>(R.id.btnKeepAliveAction).apply {
        text = KeepAliveSettings.actionText(a)
        isEnabled = !KeepAliveSettings.isOptimized(a)
    }
}

/** 按当前缺失项走「Shizuku 直接授权 → 系统设置」的流程。 */
internal fun MainActivity.openKeepAliveSettings() {
    val a = this
    if (KeepAliveSettings.isOptimized(a)) return
    if (a.keepAliveGrantInFlight) return
    a.keepAliveGrantInFlight = true
    KeepAliveGrants.grantMissingAsync(a.lifecycleScope, a) { granted ->
        a.keepAliveGrantInFlight = false
        if (a.isFinishing || a.isDestroyed) return@grantMissingAsync
        a.renderKeepAliveSettingsUI()
        if (granted) {
            SessionKeepAliveService.ensureOverlay(a)
            a.showToast(a.getString(R.string.i18n_keepalive_granted_by_shizuku))
        } else {
            a.openKeepAliveSystemSettingsFallback()
        }
    }
}

/**
 * 会话开始时静默尝试用 Shizuku 直接授予悬浮窗 / 电池白名单。
 *
 * 失败不打扰用户（可能只是 Shizuku 未运行），保留「设置 → 杂项 → 后台保活」入口。
 */
internal fun MainActivity.ensureKeepAliveGranted() {
    val a = this
    if (KeepAliveSettings.isOptimized(a)) return
    if (a.keepAliveGrantInFlight) return
    a.keepAliveGrantInFlight = true
    KeepAliveGrants.grantMissingAsync(a.lifecycleScope, a) { granted ->
        a.keepAliveGrantInFlight = false
        if (a.isFinishing || a.isDestroyed) return@grantMissingAsync
        if (granted) {
            // 授权成功后给已在运行的会话保活服务补挂悬浮窗。
            a.renderKeepAliveSettingsUI()
            SessionKeepAliveService.ensureOverlay(a)
        }
    }
}

/** Shizuku 不可用时的回退：按缺失项依次打开系统设置页。 */
private fun MainActivity.openKeepAliveSystemSettingsFallback() {
    val a = this
    val action = KeepAliveSettings.currentAction(a) ?: return
    if (openKeepAliveSystemPage(a, KeepAliveSettings.intentFor(a, action))) return
    if (action == KeepAliveSettings.Action.BATTERY &&
        openKeepAliveSystemPage(a, KeepAliveSettings.batterySettingsIntent())
    ) {
        return
    }
    a.showToast(a.getString(R.string.i18n_keepalive_open_settings_failed))
}

private fun openKeepAliveSystemPage(activity: MainActivity, intent: Intent): Boolean = try {
    activity.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: Throwable) {
    false
}

/**
 * 在杂项页里生成 8 个方向的动作下拉框。4 方向模式下斜向行会被隐藏，但绑定仍保留，
 * 方便切回 8 方向时恢复。
 */
internal fun MainActivity.setupSettingsButtonWheelSection() {
    val a = this
    val container = a.findViewById<LinearLayout>(R.id.layoutSettingsButtonActions) ?: return
    container.removeAllViews()
    a.settingsButtonActionRows.clear()
    a.settingsButtonActionSpinners.clear()

    val density = a.resources.displayMetrics.density
    fun dp(value: Int): Int = (value * density).toInt()
    val actions = SettingsButtonAction.entries
    val actionLabels = actions.map { a.getString(it.displayNameRes) }

    SettingsButtonDirection.entries.forEach { direction ->
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.color.bg_surface)
            setPadding(dp(12), 0, dp(12), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48),
            ).apply { bottomMargin = dp(8) }
        }
        val label = TextView(a).apply {
            text = a.getString(direction.labelRes)
            setTextColor(ContextCompat.getColor(a, R.color.text_primary))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
        }
        val spinner = Spinner(a).apply {
            id = View.generateViewId()
            minimumWidth = dp(170)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT,
            )
        }
        val adapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, actionLabels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        val current = a.viewModel.settings.value.settingsButtonActions[direction]
            ?: SettingsButtonAction.NONE
        spinner.setSelection(current.ordinal, false)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) {
                if (a.settingsButtonActionsSyncing) return
                val action = SettingsButtonAction.entries.getOrNull(position) ?: return
                a.viewModel.updateSettingsButtonAction(direction, action)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        row.addView(label)
        row.addView(spinner)
        container.addView(row)
        a.settingsButtonActionRows[direction] = row
        a.settingsButtonActionSpinners[direction] = spinner
    }
}

internal fun MainActivity.syncSettingsButtonWheelUI(s: com.zyz4.gkme.model.AppSettings) {
    val a = this
    a.settingsButtonActionsSyncing = true
    try {
        a.selectChipGroup(
            listOf(R.id.btnWheelFourWay, R.id.btnWheelEightWay),
            if (s.settingsButtonFourWay) 0 else 1,
        )
        SettingsButtonDirection.entries.forEach { direction ->
            a.settingsButtonActionSpinners[direction]?.setSelection(
                (s.settingsButtonActions[direction] ?: SettingsButtonAction.NONE).ordinal,
                false,
            )
            a.settingsButtonActionRows[direction]?.visibility =
                if (s.settingsButtonFourWay && direction.diagonal) View.GONE else View.VISIBLE
        }
    } finally {
        a.settingsButtonActionsSyncing = false
    }
}

internal fun MainActivity.setupConnectionPage() {
    val a = this
    a.findViewById<Button>(R.id.btnConnectAction).setOnClickListener {
        a.toggleService()
    }

    a.findViewById<Switch>(R.id.switchAutoStart).setOnCheckedChangeListener { _, isChecked ->
        a.viewModel.updateAutoStartEnabled(isChecked)
    }

    a.findViewById<Switch>(R.id.switchAutoEnterFloating).setOnCheckedChangeListener { _, isChecked ->
        a.viewModel.updateAutoEnterFloating(isChecked)
    }

    // Polling Rate Spinner
    val pollingRateOptions = listOf(30, 45, 60, 90, 100, 120, 200, 250, 300, 500, 750, 1000)
    val pollingRateNames = pollingRateOptions.map { "$it Hz" }.toTypedArray()
    val pollingRateAdapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, pollingRateNames)
    pollingRateAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    a.findViewById<Spinner>(R.id.spinnerPollingRate).adapter = pollingRateAdapter
    a.findViewById<Spinner>(R.id.spinnerPollingRate).onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            a.viewModel.updatePollingRate(pollingRateOptions[position])
        }
        override fun onNothingSelected(parent: AdapterView<*>?) {}
    }

    a.setupShizukuEntry()
}

/** 本机模式：在当前设备创建虚拟手柄，随后进入悬浮模式。 */
internal fun MainActivity.startLocalMode() {
    val a = this
    GamepadInjector.init(a)
    GamepadInjector.ensureBound()
    a.localStartPending = true
    a.updateShizukuEntry()
    if (a.tryStartLocalVirtualDevice()) return
    a.startShizukuPolling()
}

/**
 * 尝试创建虚拟设备并进入悬浮模式。Shizuku 尚未运行/未授权/用户服务未就绪时返回
 * false，由 [startShizukuPolling] 在就绪后自动继续。
 */
internal fun MainActivity.tryStartLocalVirtualDevice(): Boolean {
    val a = this
    if (!a.localStartPending) return false
    // 本机模式：FF 数据照常读回（是否真正驱动振动器由系统设置与 HD 通路决定）；
    // 虚拟鼠标照常创建：实体手柄映射到鼠标后可正常使用，屏幕触摸板仍不注入鼠标
    //（sendMouseReport 的 LOCAL 分支为空）以避免与屏幕触摸冲突。
    if (!GamepadInjector.ensureReady(rumble = true, mouse = true)) {
        a.updateShizukuEntry()
        if (GamepadInjector.permissionDenied) {
            // 授权只自动尝试一次；被拒绝后停止轮询并把失败显示在服务状态上，避免反复弹窗。
            a.localStartPending = false
            a.stopShizukuPolling()
            a.updateShizukuEntry()
            a.viewModel.setLocalModeStatus(AppText.Res(R.string.i18n_shizuku_authorization_failed_grant_permi))
        } else if (GamepadInjector.bindFailed) {
            // 已授权但用户服务始终连不上（疑似 Shizuku 存在重复实例），停止轮询并提示重启。
            a.localStartPending = false
            a.stopShizukuPolling()
            a.updateShizukuEntry()
            a.viewModel.setLocalModeStatus(AppText.Res(R.string.i18n_shizuku_service_is_in_an_unexpected_stat))
        }
        return false
    }
    a.localStartPending = false
    a.stopShizukuPolling()
    a.viewModel.startServer()
    if (a.viewModel.settings.value.autoEnterFloating) {
        a.enterFloatingMode()
    }
    return true
}

/** 轮询 Shizuku 状态：刷新授权条目，并在用户已点击启动服务后自动完成启动。 */
internal fun MainActivity.startShizukuPolling() {
    val a = this
    if (a.shizukuPollingJob != null) return
    a.updateShizukuEntry()
    a.shizukuPollingJob = a.lifecycleScope.launch {
        while (true) {
            delay(500.milliseconds)
            if (!a.settingsInflated) continue
            a.updateShizukuEntry()
            if (a.tryStartLocalVirtualDevice()) break
        }
    }
}

internal fun MainActivity.stopShizukuPolling() {
    val a = this
    a.shizukuPollingJob?.cancel()
    a.shizukuPollingJob = null
}

internal fun MainActivity.setupShizukuEntry() {
    val a = this
    a.findViewById<Button>(R.id.btnShizukuEntry).setOnClickListener { a.onShizukuEntryAction() }
    a.updateShizukuEntry()
}

internal fun MainActivity.onShizukuEntryAction() {
    val a = this
    when (GamepadInjector.requiredAction(a)) {
        GamepadInjector.Action.DOWNLOAD -> GamepadInjector.openDownloadPage(a)
        GamepadInjector.Action.OPEN -> GamepadInjector.openShizuku(a)
        GamepadInjector.Action.REQUEST_PERMISSION -> {
            GamepadInjector.requestPermission(force = true)
        }
        GamepadInjector.Action.NONE -> Unit
    }
}

internal fun MainActivity.updateShizukuEntry() {
    val a = this
    if (!a.settingsInflated) return
    val btn = a.findViewById<Button>(R.id.btnShizukuEntry) ?: return
    btn.isEnabled = true
    when (GamepadInjector.requiredAction(a)) {
        GamepadInjector.Action.DOWNLOAD -> btn.text = getString(R.string.i18n_download_shizuku)
        GamepadInjector.Action.OPEN -> btn.text = getString(R.string.i18n_open_shizuku)
        GamepadInjector.Action.REQUEST_PERMISSION -> btn.text = getString(R.string.i18n_request_permission)
        GamepadInjector.Action.NONE -> {
            btn.text = getString(R.string.i18n_authorized)
            btn.isEnabled = false
        }
    }
}

// ── 高清震动（HD / RichTap）────────────────────────────────

internal fun MainActivity.setupHdVibrationEntry() {
    val a = this
    HapticInjector.init(a)
    a.findViewById<Switch>(R.id.switchHdVibration).setOnCheckedChangeListener { _, isChecked ->
        // updateHdVibrationUI 会按设置值程序化回写开关，也会触发本回调；只有真实用户
        // 操作（新值与当前设置不同）才需要联动保存。
        if (isChecked != a.viewModel.settings.value.hdVibrationEnabled) {
            a.viewModel.updateHdVibrationEnabled(isChecked)
            a.updateHdVibrationUI()
        }
    }
    a.updateHdVibrationUI()
}

internal fun MainActivity.updateHdVibrationUI() {
    val a = this
    if (!a.settingsInflated) return
    val s = a.viewModel.settings.value
    val sw = a.findViewById<Switch>(R.id.switchHdVibration)
    if (sw != null && sw.isChecked != s.hdVibrationEnabled) sw.isChecked = s.hdVibrationEnabled
    a.findViewById<TextView>(R.id.tvHdStatus).text =
        if (s.hdVibrationEnabled) HapticInjector.statusText() else getString(R.string.i18n_hd_disabled)
}

/** 进入“作为被控端”的连接页面（接收远端控制端输入并创建本地虚拟手柄）。 */
internal fun MainActivity.launchControlledMode() {
    val a = this
    a.hideSettings()
    a.startActivity(Intent(a, ControlledActivity::class.java).noUserLeaveHint())
}

@Suppress("DEPRECATION")
internal fun MainActivity.checkBluetoothOnAndStart() {
    val a = this
    val adapter = BluetoothAdapter.getDefaultAdapter()
    if (adapter != null && !adapter.isEnabled) {
        val enableIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
        a.bluetoothEnableLauncher.launch(enableIntent)
    } else {
        a.viewModel.startServer()
    }
}

internal fun MainActivity.autoStartService() {
    val a = this
    // ConnectionManager 异步加载持久化设置：加载完成前 settings 仍是默认值
    // （autoStartEnabled=false），同步读取会误判为未开启，故必须等待加载完成。
    a.lifecycleScope.launch {
        a.viewModel.connectionManager.settingsLoaded.first { it }
        // An AOA attach intent owns this launch: let its handler switch to USB
        // and start the service, instead of auto-starting the saved mode.
        if (a.pendingAoaIntent) return@launch
        // An AOA attach intent may already have brought the service up while
        // settings were still loading; do not restart it underneath that link.
        if (a.viewModel.connectionState.value.phase != ConnectionPhase.IDLE) return@launch
        val s = a.viewModel.settings.value
        if (!s.autoStartEnabled) return@launch
        // 被控端需要用户显式进入连接页面（并完成 Shizuku 授权），不自动启动。
        if (s.connectionMode == ConnectionMode.WIFI && s.controlType == ControlType.CONTROLLED) return@launch
        // 本机模式需要 Shizuku 授权并进入悬浮模式，由用户点击“启动服务”触发。
        if (s.connectionMode == ConnectionMode.LOCAL) return@launch
        if (s.connectionMode == ConnectionMode.BLUETOOTH) {
            // 应用启动时不申请蓝牙权限：未授权则跳过自动启动，等用户点击“启动服务”时再按需申请。
            if (!a.hasBluetoothRuntimePermissions()) return@launch
            a.checkBluetoothOnAndStart()
        } else if (s.connectionMode == ConnectionMode.USB) {
            a.checkUsbAdbAndStart()
        } else {
            a.viewModel.startServer()
        }
    }
}

internal fun MainActivity.loadPresetByName(name: String) {
    val a = this
    // 切换布局时先抓取旧画面，加载完成后从右向左擦除过渡（与其余设置动画同速率）。
    val switching = name != a.viewModel.settings.value.currentPresetName
    val switchSnapshot = if (switching) a.gamepadLayout.capturePresetSwitchSnapshot() else null
    if (!a.viewModel.loadPreset(name)) {
        switchSnapshot?.recycle()
        return
    }
    val preset = a.viewModel.currentPreset.value
    a.applyPreset(preset)
    a.gamepadLayout.playPresetSwitchWipe(switchSnapshot)
    a.showToast(getString(R.string.i18n_loaded_0, localizedPresetName(name)))
    a.refreshPresetList()
}

internal fun MainActivity.showNewPresetDialog() {
    CustomDialog.showInput(this, getString(R.string.i18n_new_layout), hint = getString(R.string.i18n_enter_a_new_preset_name),
        positiveText = getString(R.string.i18n_create), onPositive = { name ->
            if (name.isNotEmpty()) {
                val preset = viewModel.createDefaultLayout()
                viewModel.savePreset(name, preset)
                applyPreset(preset)
                refreshPresetList()
                showToast(getString(R.string.i18n_created_0, name))
            }
        })
}

internal fun MainActivity.importPresetFromUri(uri: Uri) {
    val a = this
    try {
        val json = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return
        val preset = LayoutPreset.fromJson(json)
        val macros = LayoutPreset.macrosFromJson(json)
        CustomDialog.showInput(a, getString(R.string.i18n_import_layout), hint = getString(R.string.i18n_enter_preset_name),
            positiveText = getString(R.string.i18n_save), onPositive = { name ->
                if (name.isNotEmpty()) {
                    if (macros.isEmpty()) {
                        a.saveImportedPreset(name, preset, emptyList())
                    } else {
                        val dialog = CustomDialog.showConfirm(
                            a,
                            getString(R.string.i18n_import_macros),
                            getString(R.string.i18n_import_macros_prompt, macros.size),
                            positiveText = getString(R.string.i18n_import),
                            negativeText = getString(R.string.i18n_skip),
                            onPositive = { a.saveImportedPreset(name, preset, macros) },
                            onNegative = { a.saveImportedPreset(name, preset, emptyList()) },
                        )
                        // 点外部或返回键等同“跳过宏”，避免布局已经命名却什么都没导入。
                        dialog.setOnCancelListener { a.saveImportedPreset(name, preset, emptyList()) }
                    }
                }
            })
    } catch (e: Exception) {
        showToast(getString(R.string.i18n_import_failed_0, e.message))
    }
}

/**
 * 保存导入的布局；[macros] 非空时先导入宏库，并把布局里引用旧 id 的宏按键改到新 id。
 *
 * 已存在同 id 的宏直接复用（例如在本机重复导入自己的导出文件），避免产生重复宏；
 * 其余宏由宏库分配新 id，重名自动追加序号。
 */
private fun MainActivity.saveImportedPreset(name: String, preset: LayoutPreset, macros: List<Macro>) {
    val idMap = HashMap<String, String>()
    for (macro in macros) {
        if (viewModel.macroById(macro.id) != null) continue
        val saved = runCatching { viewModel.importMacro(macro.toJson()) }.getOrNull() ?: continue
        idMap[macro.id] = saved.id
    }
    val imported = if (idMap.isEmpty()) {
        preset
    } else {
        preset.copy(buttons = preset.buttons.map { button ->
            val newId = button.macroId?.let { oldId ->
                if (button.isMacro) idMap[oldId] else null
            }
            if (newId != null) button.copy(macroId = newId) else button
        })
    }
    if (idMap.isNotEmpty()) refreshMacroList()
    viewModel.savePreset(name, imported)
    applyPreset(imported)
    refreshPresetList()
    showToast(getString(R.string.i18n_imported_0, name))
}

internal fun MainActivity.exportPresetToUri(uri: Uri) {
    val a = this
    try {
        val preset = a.viewModel.currentPreset.value
        val macros = preset.referencedMacroIds().mapNotNull { a.viewModel.macroById(it) }
        val json = LayoutPreset.toJsonWithMacros(preset, macros)
        a.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(json) }
        a.showToast(getString(R.string.i18n_export_successful))
    } catch (e: Exception) {
        a.showToast(getString(R.string.i18n_export_failed_0, e.message))
    }
}

internal fun MainActivity.showRenameDialog(oldName: String) {
    CustomDialog.showInput(this, getString(R.string.i18n_rename), prefill = oldName,
        positiveText = getString(R.string.i18n_ok), onPositive = { newName ->
            if (newName.isNotEmpty() && newName != oldName) {
                viewModel.renamePreset(oldName, newName)
                refreshPresetList()
                showToast(getString(R.string.i18n_renamed_to_0, newName))
            }
        })
}

internal fun MainActivity.showCopyPresetDialog(sourceName: String) {
    val candidate = sourceName.replace(Regex("^复制_"), "")
    CustomDialog.showInput(this, getString(R.string.i18n_copy_layout), hint = getString(R.string.i18n_enter_a_new_preset_name), prefill = getString(R.string.i18n_copy_0, candidate),
        positiveText = getString(R.string.i18n_create), onPositive = { name ->
            if (name.isNotEmpty()) {
                val preset = viewModel.currentPreset.value.copy()
                viewModel.savePreset(name, preset)
                applyPreset(preset)
                refreshPresetList()
                showToast(getString(R.string.i18n_copied_as_0, name))
            }
        })
}

@SuppressLint("SetTextI18n")
internal fun MainActivity.refreshPresetList() {
    val a = this
    val gridView = a.findViewById<WrapContentGridView>(R.id.gridPresets) ?: return
    val infos = a.viewModel.presetInfos.value
    val current = a.viewModel.settings.value.currentPresetName
    val isBuiltIn = a.viewModel.isBuiltInPreset(current)
    a.findViewById<TextView>(R.id.tvCurrentPreset).text = getString(R.string.i18n_current_preset_0, localizedPresetName(current))
    a.findViewById<Button>(R.id.btnPresetCopy).visibility = View.VISIBLE
    // 三个内置预设（完整控制器/鼠标/键盘）均可编辑并恢复默认；重命名/删除仍禁用（名称保留）。
    a.findViewById<Button>(R.id.btnPresetRename).visibility = if (isBuiltIn) View.GONE else View.VISIBLE
    a.findViewById<Button>(R.id.btnPresetDelete).visibility = if (isBuiltIn) View.GONE else View.VISIBLE
    a.findViewById<Button>(R.id.switchEditMode).visibility = View.VISIBLE
    // “恢复默认”仅在当前选中内置预设时显示。
    a.findViewById<Button>(R.id.btnPresetRestoreDefault).visibility = if (isBuiltIn) View.VISIBLE else View.GONE
    // Skip rebuilding the grid (inflating cards) when nothing changed, so opening
    // settings repeatedly doesn't re-inflate all preset preview cards.
    if (a.lastPresetInfos == infos && a.lastPresetCurrentName == current &&
        gridView.adapter is PresetGridAdapter
    ) return
    a.lastPresetInfos = infos
    a.lastPresetCurrentName = current
    gridView.adapter = PresetGridAdapter(a, infos, current)
}

internal class PresetGridAdapter(
    private val activity: MainActivity,
    infos: List<GkViewModel.PresetInfo>,
    private val currentPresetName: String
) : android.widget.BaseAdapter() {
    private val items = infos.toMutableList()
    private var dragOriginal: List<GkViewModel.PresetInfo>? = null
    private var dragPosition = -1

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()

    fun hasActiveDrag(): Boolean = dragOriginal != null

    fun nameAt(position: Int): String? = items.getOrNull(position)?.name

    /** 开始拖拽指定布局；返回 false 表示该布局已不在列表中。 */
    fun beginDrag(name: String): Boolean {
        val position = items.indexOfFirst { it.name == name }
        if (position < 0) return false
        dragOriginal = items.toList()
        dragPosition = position
        return true
    }

    /** 拖拽经过新的格子时实时换位，让卡片跟手重排。 */
    fun moveTo(position: Int) {
        if (dragOriginal == null) return
        if (position !in items.indices || position == dragPosition) return
        val moved = items.removeAt(dragPosition)
        items.add(position, moved)
        dragPosition = position
        notifyDataSetChanged()
    }

    /** 松手后返回新顺序并结束拖拽；返回 null 表示当前没有拖拽。 */
    fun finishDrag(): List<String>? {
        if (dragOriginal == null) return null
        val names = items.map { it.name }
        dragOriginal = null
        dragPosition = -1
        return names
    }

    /** 拖拽被取消时恢复开始拖拽前的顺序。 */
    fun cancelDragIfActive() {
        val original = dragOriginal ?: return
        items.clear()
        items.addAll(original)
        dragOriginal = null
        dragPosition = -1
        notifyDataSetChanged()
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val view = convertView ?: LayoutInflater.from(activity)
            .inflate(R.layout.item_preset_card, parent, false)
        val info = items[position]
        view.findViewById<PresetPreviewView>(R.id.presetPreview).setButtons(info.buttons)
        view.findViewById<TextView>(R.id.presetName).text = activity.localizedPresetName(info.name)
        view.findViewById<View>(R.id.cardBackground).setBackgroundResource(
            if (info.name == currentPresetName) R.drawable.bg_chip_selected else R.drawable.bg_chip
        )
        return view
    }
}

// USB transport chips are shown in this UI order (AOA first, matching the
// default); the enum ordinals stay ADB=0/AOA=1 for persisted compatibility.
private val usbTransportUiOrder = listOf(UsbTransport.AOA, UsbTransport.ADB)
private val usbTransportChipIds = listOf(R.id.btnUsbAoa, R.id.btnUsbAdb)

private val bluetoothTransportUiOrder = BluetoothTransport.entries
private val bluetoothTransportChipIds = listOf(R.id.btnBtTransportHid, R.id.btnBtTransportGkme, R.id.btnBtTransportXbox)

internal fun MainActivity.updateSettingsVisibility(mode: ConnectionMode) {
    val a = this
    if (!a.settingsInflated) return
    val isBt = mode == ConnectionMode.BLUETOOTH
    val isWifi = mode == ConnectionMode.WIFI
    val isLocal = mode == ConnectionMode.LOCAL
    val s = a.viewModel.settings.value
    a.findViewById<View>(R.id.sectionBluetoothTransport).visibility = if (isBt) View.VISIBLE else View.GONE
    a.findViewById<TextView>(R.id.tvBluetoothTransportHint).setText(
        if (s.bluetoothTransport == BluetoothTransport.XBOX_BLE) R.string.i18n_bluetooth_xbox_hint
        else R.string.i18n_bluetooth_transport_hint
    )
    a.findViewById<View>(R.id.sectionTargetPlatform).visibility = if (isBt && s.isBluetoothHid) View.VISIBLE else View.GONE
    val connectionHint = a.findViewById<TextView>(R.id.tvConnectionModeHint)
    val connectionHintRes = when (mode) {
        ConnectionMode.WIFI, ConnectionMode.USB -> R.string.i18n_gkme_required_on_target
        // 蓝牙模式的具体说明已由下方的「蓝牙传输方式」提示给出，避免重复。
        ConnectionMode.BLUETOOTH -> null
        else -> null
    }
    if (connectionHintRes != null) {
        connectionHint.setText(connectionHintRes)
        connectionHint.visibility = View.VISIBLE
    } else {
        connectionHint.visibility = View.GONE
    }
    a.findViewById<View>(R.id.sectionUsbTransport).visibility =
        if (mode == ConnectionMode.USB) View.VISIBLE else View.GONE
    a.findViewById<View>(R.id.sectionControlType).visibility = if (isWifi) View.VISIBLE else View.GONE
    a.findViewById<View>(R.id.tvServiceInfoTitle).visibility = if (isWifi) View.VISIBLE else View.GONE
    a.findViewById<View>(R.id.tvServerIp).visibility = if (isWifi) View.VISIBLE else View.GONE
    a.findViewById<View>(R.id.sectionShizuku).visibility = if (isLocal) View.VISIBLE else View.GONE
    // 被控端的手柄类型改到被控 activity 内选择，主设置页仅在本地模式显示。
    a.findViewById<View>(R.id.sectionVirtualGamepad).visibility =
        if (isLocal) View.VISIBLE else View.GONE
    a.findViewById<View>(R.id.sectionAutoFloating).visibility =
        if (isLocal) View.VISIBLE else View.GONE
    if (isLocal) {
        a.startShizukuPolling()
    } else {
        a.localStartPending = false
        a.stopShizukuPolling()
        a.viewModel.setLocalModeStatus(AppText.Res(R.string.i18n_not_started))
    }
    a.updatePairedDeviceVisibility(a.viewModel.pairedDeviceName.value)
}

internal fun MainActivity.updatePairedDeviceVisibility(name: String?) {
    val a = this
    if (!a.settingsInflated) return
    val section = a.findViewById<View>(R.id.sectionPairedDevice)
    val nameView = a.findViewById<TextView>(R.id.tvPairedDeviceName)
    val isBt = a.viewModel.settings.value.isBluetoothHid
    if (name != null && isBt) {
        section.visibility = View.VISIBLE
        @SuppressLint("SetTextI18n")
        nameView.text = getString(R.string.i18n_bluetooth_paired_0, name)
    } else {
        section.visibility = View.GONE
    }
}

internal fun MainActivity.updateGyroChipsLockState(presetGyroOrientation: GyroOrientation?) {
    val a = this
    if (!a.settingsInflated) return
    val orientationChips = listOf(
        R.id.btnGyroOriLandscape, R.id.btnGyroOriPortrait, R.id.btnGyroOriPortraitInverted
    )
    if (presetGyroOrientation != null) {
        a.selectChipGroup(orientationChips, presetGyroOrientation.ordinal)
    }
}

internal fun MainActivity.updateGyroLandscapeInvertedNote(inverted: Boolean) {
    if (!settingsInflated) return
    findViewById<TextView>(R.id.tvGyroLandscapeInvertedNote).visibility =
        if (inverted) View.VISIBLE else View.GONE
}

@SuppressLint("SetTextI18n")
internal fun MainActivity.syncSettingsUI() {
    val a = this
    val s = a.viewModel.settings.value
    a.findViewById<Button>(R.id.switchEditMode).text = getString(R.string.i18n_edit)

    // Re-sync connection status here too: observers may have dropped emissions
    // while the settings panel was not yet inflated.
    val st = a.viewModel.connectionState.value
    a.findViewById<TextView>(R.id.tvConnectionStatus).text = st.statusText
    a.findViewById<Button>(R.id.btnConnectAction).text =
        if (st.phase != ConnectionPhase.IDLE) getString(R.string.i18n_stop_service) else getString(R.string.i18n_start_service)

    a.selectChipGroup(listOf(R.id.btnDisplayXbox, R.id.btnDisplayPlaystation, R.id.btnDisplaySwitch),
        DisplayMode.entries.indexOf(s.displayMode).coerceAtLeast(0))
    a.selectChipGroup(listOf(R.id.btnConnWifi, R.id.btnConnBluetooth, R.id.btnConnUsb, R.id.btnConnLocal),
        ConnectionMode.entries.indexOf(s.connectionMode).coerceAtLeast(0))
    a.selectChipGroup(usbTransportChipIds,
        usbTransportUiOrder.indexOf(s.usbTransport).coerceAtLeast(0))
    a.selectChipGroup(bluetoothTransportChipIds,
        bluetoothTransportUiOrder.indexOf(s.bluetoothTransport).coerceAtLeast(0))
    a.selectChipGroup(listOf(R.id.btnControlTypeController, R.id.btnControlTypeControlled),
        ControlType.entries.indexOf(s.controlType).coerceAtLeast(0))
    a.selectChipGroup(listOf(
        R.id.btnTargetWindows, R.id.btnTargetAndroid, R.id.btnTargetLinux,
        R.id.btnTargetAndroidGamepad, R.id.btnTargetUniversalKm, R.id.btnTargetWindowsGamepad
    ), TargetPlatform.entries.indexOf(s.targetPlatform).coerceAtLeast(0))
    a.selectChipGroup(
        listOf(R.id.btnVgXbox, R.id.btnVgDs4, R.id.btnVgDualsense, R.id.btnVgSwitch),
        VirtualGamepadType.entries.indexOf(s.virtualGamepadType).coerceAtLeast(0)
    )
    val pollingRateOptions = listOf(30, 45, 60, 90, 100, 120, 200, 250, 300, 500, 750, 1000)
    val pollingRateIndex = pollingRateOptions.indexOf(s.pollingRate)
    if (pollingRateIndex >= 0) {
        a.findViewById<Spinner>(R.id.spinnerPollingRate).setSelection(pollingRateIndex)
    }
    a.updateVibrationUI()
    a.syncGameVibrationUI()
    a.updateHdVibrationUI()
    a.syncAdaptiveTriggerUI()
    a.updateSettingsVisibility(s.connectionMode)

    a.findViewById<Switch>(R.id.switchAutoStart).isChecked = s.autoStartEnabled
    a.findViewById<Switch>(R.id.switchAutoEnterFloating).isChecked = s.autoEnterFloating
    a.syncGyroSourceUI()
    val effectiveOrientation = a.viewModel.currentPreset.value.gyroOrientation ?: s.gyroOrientation
    a.selectChipGroup(listOf(R.id.btnGyroOriLandscape, R.id.btnGyroOriPortrait, R.id.btnGyroOriPortraitInverted),
        GyroOrientation.entries.indexOf(effectiveOrientation).coerceAtLeast(0))
    a.findViewById<TextView>(R.id.tvGyroSensitivityX).text = "X: 0.00"
    a.findViewById<TextView>(R.id.tvGyroSensitivityY).text = "Y: 0.00"
    a.findViewById<TextView>(R.id.tvGyroSensitivityZ).text = "Z: 0.00"

    a.updateGyroChipsLockState(a.viewModel.currentPreset.value.gyroOrientation)

    @Suppress("DEPRECATION")
    val inverted = a.windowManager.defaultDisplay.getRotation() == android.view.Surface.ROTATION_270
    a.updateGyroLandscapeInvertedNote(inverted)

    a.findViewById<Switch>(R.id.switchKeepScreenOn).isChecked = s.keepScreenOn
    a.syncSettingsButtonWheelUI(s)
    a.findViewById<SeekBar>(R.id.seekFloatingOpacity).progress = s.floatingOpacity
    a.findViewById<TextView>(R.id.tvFloatingOpacity).text = "${s.floatingOpacity}%"

    a.syncAppearanceUI()
    a.applyAppearanceIfChanged(s)

    a.findViewById<TextView>(R.id.tvControllerGyroX).text = "X: 0.00"
    a.findViewById<TextView>(R.id.tvControllerGyroY).text = "Y: 0.00"
    a.findViewById<TextView>(R.id.tvControllerGyroZ).text = "Z: 0.00"
    a.findViewById<SeekBar>(R.id.seekControllerGyroX).progress = 0
    a.findViewById<SeekBar>(R.id.seekControllerGyroY).progress = 0
    a.findViewById<SeekBar>(R.id.seekControllerGyroZ).progress = 0

    a.syncPhysicalControllerUI()

    a.refreshPresetList()
    a.refreshMacroList()
    a.syncAudioUI()
}

@SuppressLint("SetTextI18n")
internal fun MainActivity.syncAudioUI() {
    val a = this

    a.syncVoiceCoilUI()
    a.syncControllerAudioUI()
    a.syncForwardMicrophoneUI()
}

private fun MainActivity.hasRecordAudioPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

/** (Re)binds the microphone switch after a programmatic isChecked change. */
private fun MainActivity.bindForwardMicrophoneSwitch() {
    val a = this
    a.findViewById<Switch>(R.id.switchForwardMicrophone)?.setOnCheckedChangeListener { _, isChecked ->
        if (isChecked && !a.hasRecordAudioPermission()) {
            a.pendingForwardMicrophone = true
            a.microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            a.pendingForwardMicrophone = false
            a.viewModel.updateForwardMicrophone(isChecked)
        }
    }
}

internal fun MainActivity.syncForwardMicrophoneUI() {
    val a = this
    if (!a.settingsInflated) return
    val sw = a.findViewById<Switch>(R.id.switchForwardMicrophone) ?: return
    val checked = a.viewModel.settings.value.forwardMicrophone
    if (sw.isChecked == checked) return
    // Programmatic isChecked fires the listener; do not treat it as a user
    // action (which would re-prompt for permission).
    sw.setOnCheckedChangeListener(null)
    sw.isChecked = checked
    a.bindForwardMicrophoneSwitch()
}
