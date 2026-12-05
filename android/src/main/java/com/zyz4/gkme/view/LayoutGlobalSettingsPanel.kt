package com.zyz4.gkme.view

import android.content.Context
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isEmpty
import androidx.core.view.isVisible
import com.zyz4.gkme.BitNameMapper
import com.zyz4.gkme.CATEGORY_SWITCH_DURATION
import com.zyz4.gkme.PAGE_SWITCH_OFFSET_DP
import com.zyz4.gkme.R
import com.zyz4.gkme.easeOutQuint
import com.zyz4.gkme.input.SensitivityCurve
import com.zyz4.gkme.model.GyroActivateMode
import com.zyz4.gkme.model.GyroBaseDirection
import com.zyz4.gkme.model.GyroCoordinateSystem
import com.zyz4.gkme.model.GyroMode
import com.zyz4.gkme.model.GyroOrientation
import com.zyz4.gkme.model.LayoutPreset
import com.zyz4.gkme.model.MouseGestureAction
import com.zyz4.gkme.model.PhysicalInputs
import com.zyz4.gkme.model.PhysicalStickDirection
import com.zyz4.gkme.model.PhysicalStickDirectionSettings
import com.zyz4.gkme.model.PhysicalStickMode
import com.zyz4.gkme.model.PhysicalStickSettings
import com.zyz4.gkme.model.PhysicalTouchpadMode
import com.zyz4.gkme.model.PhysicalTouchpadSettings

/**
 * Full-screen, per-layout "全局设置" page opened from the layout editor.
 *
 * Mirrors the structure of the app-level settings panel (left category sidebar +
 * right content) but only acts on the layout preset currently being edited. The
 * whole page is rendered at 80% opacity so the gamepad layout stays faintly
 * visible behind it.
 */
class LayoutGlobalSettingsPanel(context: Context) : FrameLayout(context) {

    interface Listener {
        fun onClose()
        fun onGyroOrientationChanged(orientation: GyroOrientation?)
        fun onGyroBaseDirectionChanged(direction: GyroBaseDirection)
        fun onGyroCoordinateSystemChanged(coordinateSystem: GyroCoordinateSystem)
        fun onGyroModeChanged(mode: GyroMode)
        fun onGyroModeSensitivityChanged(value: Int)
        fun onGyroDeadZoneChanged(value: Int)
        fun onGyroReverseDeadZoneChanged(value: Int)
        fun onGyroStickCurveChanged(curve: List<Float>?)
        fun onGyroActivateModeChanged(mode: GyroActivateMode)
        fun onPopulatePhysicalMapping(container: LinearLayout)
        fun onPopulateVolumeMapping(container: LinearLayout)
        fun onPhysicalStickSettingsChanged(left: PhysicalStickSettings, right: PhysicalStickSettings)
        /** 实体手柄触摸板映射（原生 / 鼠标手势）变化。 */
        fun onPhysicalTouchpadSettingsChanged(settings: PhysicalTouchpadSettings)
        /** 打开输出选择器（摇杆方向输出），由 Activity 弹出通用选择对话框。 */
        fun onPickPhysicalStickOutputs(currentBits: List<Int>, onResult: (List<Int>) -> Unit)
        /** 布局级网格设置变化：开关 + 密度（30..240）。 */
        fun onGridSettingsChanged(useGrid: Boolean, density: Int)

        /** 网格密度滑块开始拖动（用于记录缩放基准）。 */
        fun onGridDensityDragStart()

        /** 网格密度滑块结束拖动。 */
        fun onGridDensityDragEnd()
    }

    var listener: Listener? = null

    /** Page opacity: 80% opaque so the layout behind remains faintly visible. */
    private val pageAlpha = 0.8f

    private var gyroOrientation: GyroOrientation? = null
    private var gyroBaseDirection = GyroBaseDirection.VERTICAL
    private var gyroCoordinateSystem = GyroCoordinateSystem.YAW_ROLL
    private var gyroMode = GyroMode.HANDHELD
    private var gyroModeSensitivity = 20
    private var gyroDeadZone = 0
    private var gyroReverseDeadZone = 0
    private var gyroStickCurve: List<Float>? = null
    private var gyroActivateMode = GyroActivateMode.ALWAYS
    private var physicalLeftStick = PhysicalStickSettings()
    private var physicalRightStick = PhysicalStickSettings()
    private var physicalTouchpad = PhysicalTouchpadSettings()

    /** 用户展开的按键分组（按组 key）与展开详情的按键（按输入 key）。 */
    internal val physicalMappingExpandedGroups = mutableSetOf<String>()
    internal val physicalMappingExpandedInputs = mutableSetOf<String>()

    private var contentContainer: LinearLayout? = null
    private var physicalContainer: LinearLayout? = null
    private var volumeContainer: LinearLayout? = null
    private var gyroScroll: ScrollView? = null
    private var physicalScroll: ScrollView? = null
    private var volumeScroll: ScrollView? = null
    private var gridScroll: ScrollView? = null
    private var gridContainer: LinearLayout? = null
    private var gridPreview: GridDensityPreviewView? = null
    private var gridDensityContainer: LinearLayout? = null
    private var gridUseGrid = true
    private var gridDensity = LayoutPreset.DEFAULT_GRID_DENSITY
    private var gridDirty = true
    private var tabButtons: List<Button> = emptyList()
    private val tabButtonDrawables = mutableMapOf<Button, SidebarItemDrawable>()
    private val tabButtonAnimators = mutableMapOf<Button, AnimatorSet>()
    private var currentTab = 0
    /** 侧栏 + 内容外壳，入场/退场时做轻微上滑。 */
    private var shellRoot: View? = null
    private var physicalDirty = true
    private var volumeDirty = true
    private var gyroAdvancedContainer: LinearLayout? = null
    private var gyroModeHintView: TextView? = null
    private var gyroCoordinateSystemSpinner: Spinner? = null
    private var gyroBaseDirectionSpinner: Spinner? = null
    private var gyroBaseDirectionLabel: TextView? = null
    private var gyroStickCurveContainer: LinearLayout? = null
    private var gyroStickCurveView: CurveEditorView? = null
    private var curveZoom: CurveZoomOverlay? = null

    private val baseDirectionValues = listOf(
        GyroBaseDirection.VERTICAL,
        GyroBaseDirection.HORIZONTAL,
    )

    private val coordinateSystemValues = listOf(
        GyroCoordinateSystem.YAW,
        GyroCoordinateSystem.ROLL,
        GyroCoordinateSystem.YAW_ROLL,
        GyroCoordinateSystem.WORLD,
    )

    private val mappingModeValues = listOf(
        GyroMode.HANDHELD,
        GyroMode.MOUSE,
        GyroMode.LEFT_STICK,
        GyroMode.RIGHT_STICK,
        GyroMode.ACCELEROMETER_LEFT_STICK,
        GyroMode.ACCELEROMETER_RIGHT_STICK,
    )

    init {
        visibility = View.GONE
        alpha = 0f
        isClickable = true
        isFocusable = true
        background = ColorUtils.setAlphaComponent(Color.BLACK, (pageAlpha * 255).toInt()).toDrawable()
        buildShell()
        curveZoom = CurveZoomOverlay(context).also {
            addView(it, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    // ── Show / hide ─────────────────────────────────────────

    fun showForPreset(
        preset: LayoutPreset,
        baseDirection: GyroBaseDirection,
        coordinateSystem: GyroCoordinateSystem,
    ) {
        bindFromPreset(preset, baseDirection, coordinateSystem)
        val offset = PAGE_SWITCH_OFFSET_DP * resources.displayMetrics.density
        animate().cancel()
        alpha = 0f
        visibility = View.VISIBLE
        // 背景淡入的同时，侧栏 + 内容从下方轻微上滑，和设置页翻页动画保持同一节奏。
        shellRoot?.animate()?.cancel()
        shellRoot?.translationY = offset
        shellRoot?.animate()
            ?.translationY(0f)
            ?.setDuration(SHOW_DURATION_MS)
            ?.setInterpolator(easeOutQuint())
            ?.start()
        animate()
            .alpha(1f)
            .setDuration(SHOW_DURATION_MS)
            .setInterpolator(easeOutQuint())
            .withEndAction { prebuildMappingTabs() }
            .start()
    }

    /**
     * Builds the two mapping tabs ahead of time (split across frames) so that when the user
     * switches to them the views are already cached and the page-switch animation can run
     * without any view creation blocking it. Runs after the open fade-in to keep that smooth.
     */
    private fun prebuildMappingTabs() {
        if (currentTab != 0) return
        post {
            populateTab(2)
            post { populateTab(3) }
        }
    }

    fun hide(onEnd: (() -> Unit)? = null) {
        val shell = shellRoot
        val offset = PAGE_SWITCH_OFFSET_DP * resources.displayMetrics.density
        animate().cancel()
        shell?.animate()?.cancel()
        // 退场：内容向上滑出并随背景一起淡出。
        shell?.animate()
            ?.translationY(-offset)
            ?.setDuration(HIDE_DURATION_MS)
            ?.setInterpolator(easeOutQuint())
            ?.start()
        animate()
            .alpha(0f)
            .setDuration(HIDE_DURATION_MS)
            .setInterpolator(easeOutQuint())
            .withEndAction {
                visibility = View.GONE
                alpha = 1f
                shell?.translationY = 0f
                onEnd?.invoke()
            }
            .start()
    }

    private fun bindFromPreset(
        preset: LayoutPreset,
        baseDirection: GyroBaseDirection,
        coordinateSystem: GyroCoordinateSystem,
    ) {
        gyroOrientation = preset.gyroOrientation
        gyroBaseDirection = baseDirection
        gyroCoordinateSystem = coordinateSystem
        gyroMode = preset.gyroMode ?: GyroMode.HANDHELD
        gyroModeSensitivity = preset.gyroModeSensitivity ?: 20
        gyroDeadZone = preset.gyroDeadZone ?: 0
        gyroReverseDeadZone = preset.gyroReverseDeadZone ?: 0
        gyroStickCurve = preset.gyroStickCurve
        gyroActivateMode = preset.gyroActivateMode ?: GyroActivateMode.ALWAYS
        physicalLeftStick = preset.leftStickSettings ?: PhysicalStickSettings()
        physicalRightStick = preset.rightStickSettings ?: PhysicalStickSettings()
        physicalTouchpad = preset.touchpadSettings ?: PhysicalTouchpadSettings()
        physicalMappingExpandedGroups.clear()
        physicalMappingExpandedInputs.clear()
        gridUseGrid = preset.useGrid
        gridDensity = preset.gridDensity.coerceIn(
            LayoutPreset.MIN_GRID_DENSITY, LayoutPreset.MAX_GRID_DENSITY,
        )
        gridDirty = true
        hideCurveOverlay()
        physicalContainer?.removeAllViews()
        volumeContainer?.removeAllViews()
        gridContainer?.removeAllViews()
        physicalDirty = true
        volumeDirty = true
        rebuildContent()
        selectTab(0)
    }

    /**
     * Repopulates whichever tab is currently visible (used after external state changes).
     *
     * 只有“物理映射”依赖外部状态（手柄连接列表），因此仅重建该页；
     * 网格页的数据只由 [bindFromPreset] 和本页控件写入，重建它反而可能用旧字段覆盖新状态。
     */
    fun refreshCurrentTab() {
        physicalDirty = true
        volumeDirty = true
        populateTab(currentTab)
    }

    private fun selectTab(index: Int, animate: Boolean = false) {
        val pages = listOfNotNull(gridScroll, gyroScroll, physicalScroll, volumeScroll)
        val oldPage = pages.getOrNull(currentTab)
        val newPage = pages.getOrNull(index)
        currentTab = index
        animateTabHighlights(index, animate)
        if (animate && oldPage != null && newPage != null && oldPage !== newPage) {
            // Animate the switch; building is a no-op when the tab is already cached, otherwise it
            // runs after the animation so view creation never blocks the animation frames.
            animatePageSwitch(pages, oldPage, newPage) { populateTab(index) }
            return
        }
        pages.forEachIndexed { i, page ->
            page.animate().cancel()
            page.translationY = 0f
            page.alpha = 1f
            page.visibility = if (i == index) View.VISIBLE else View.GONE
        }
        populateTab(index)
    }

    /** (Re)builds the mapping list for [index] only when needed, so switching tabs reuses cached views. */
    private fun populateTab(index: Int) {
        when (index) {
            0 -> gridContainer?.let {
                if (gridDirty || it.isEmpty()) {
                    gridDirty = false
                    rebuildGridContent()
                }
            }
            2 -> physicalContainer?.let {
                if (physicalDirty || it.isEmpty()) {
                    physicalDirty = false
                    listener?.onPopulatePhysicalMapping(it)
                }
            }
            3 -> volumeContainer?.let {
                if (volumeDirty || it.isEmpty()) {
                    volumeDirty = false
                    listener?.onPopulateVolumeMapping(it)
                }
            }
        }
    }

    /** Slides the old tab up while fading it out, and the new tab up while fading it in. Mirrors the app settings page switch. */
    private fun animatePageSwitch(pages: List<View>, oldPage: View, newPage: View, onEnd: (() -> Unit)? = null) {
        val offset = PAGE_SWITCH_OFFSET_DP * resources.displayMetrics.density
        pages.forEach { it.animate().cancel() }
        pages.forEach { p ->
            if (p !== oldPage && p !== newPage) {
                p.visibility = View.GONE
                p.translationY = 0f
                p.alpha = 1f
            }
        }
        if (oldPage.isVisible) {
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
            .withEndAction { onEnd?.invoke() }
            .start()
    }

    /** Wipes the tab highlight from left to right while cross-fading its text color. Mirrors the app settings sidebar. */
    private fun animateTabHighlights(selectedIndex: Int, animate: Boolean) {
        tabButtons.forEachIndexed { i, btn ->
            val drawable = tabButtonDrawables[btn] ?: return@forEachIndexed
            val selected = i == selectedIndex
            val targetFill = if (selected) 1f else 0f
            val targetColor = if (selected) 0xFFFFFFFF.toInt() else 0xFF888888.toInt()
            tabButtonAnimators.remove(btn)?.cancel()
            if (!animate) {
                drawable.fill = targetFill
                drawable.invalidateSelf()
                btn.setTextColor(targetColor)
                return@forEachIndexed
            }
            val fillAnimator = ValueAnimator.ofFloat(drawable.fill, targetFill).apply {
                addUpdateListener { anim ->
                    drawable.fill = anim.animatedValue as Float
                    drawable.invalidateSelf()
                }
            }
            val colorAnimator = ValueAnimator.ofArgb(btn.currentTextColor, targetColor).apply {
                addUpdateListener { anim -> btn.setTextColor(anim.animatedValue as Int) }
            }
            val set = AnimatorSet()
            set.playTogether(fillAnimator, colorAnimator)
            set.duration = CATEGORY_SWITCH_DURATION
            set.interpolator = easeOutQuint()
            set.start()
            tabButtonAnimators[btn] = set
        }
    }

    // ── Shell (sidebar + content) ───────────────────────────

    private fun buildShell() {
        val density = resources.displayMetrics.density
        val sidebarWidth = (120f * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        shellRoot = root

        // ── Left sidebar ──
        val sidebar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ColorUtils.setAlphaComponent(
                androidx.core.content.ContextCompat.getColor(context, R.color.bg_surface),
                (pageAlpha * 255).toInt()
            ).toDrawable()
            setPadding(0, (16f * density).toInt(), 0, 0)
        }
        root.addView(sidebar, LinearLayout.LayoutParams(sidebarWidth, ViewGroup.LayoutParams.MATCH_PARENT))

        val btnBack = Button(context).apply {
            text = context.getString(R.string.i18n_back)
            gravity = Gravity.CENTER
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_primary))
            textSize = 13f
            isAllCaps = false
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_back, 0, 0, 0)
            compoundDrawablePadding = (4f * density).toInt()
            background = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.bg_sidebar_item)
            stateListAnimator = null
            isSelected = false
            setOnClickListener { listener?.onClose() }
        }
        sidebar.addView(btnBack, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (44f * density).toInt()))

        sidebar.addView(View(context).apply {
            setBackgroundColor(androidx.core.content.ContextCompat.getColor(context, R.color.bg_surface_light))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1f * density).toInt()).apply {
            topMargin = (8f * density).toInt()
            bottomMargin = (8f * density).toInt()
        })

        fun tabButton(label: String): Button = Button(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_secondary))
            textSize = 13f
            isAllCaps = false
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP)
            val drawable = SidebarItemDrawable()
            tabButtonDrawables[this] = drawable
            background = drawable
            stateListAnimator = null
        }

        val btnGrid = tabButton(context.getString(R.string.i18n_grid))
        val btnGyro = tabButton(context.getString(R.string.i18n_gyro))
        val btnPhysical = tabButton(context.getString(R.string.i18n_physical_gamepad))
        val btnVolume = tabButton(context.getString(R.string.i18n_volume_keys))
        tabButtons = listOf(btnGrid, btnGyro, btnPhysical, btnVolume)
        tabButtons.forEach { btn ->
            sidebar.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (48f * density).toInt()))
        }
        btnGrid.setOnClickListener { selectTab(0, animate = true) }
        btnGyro.setOnClickListener { selectTab(1, animate = true) }
        btnPhysical.setOnClickListener { selectTab(2, animate = true) }
        btnVolume.setOnClickListener { selectTab(3, animate = true) }

        // ── Right content ──
        val contentHost = FrameLayout(context).apply {
            setPadding((16f * density).toInt(), (16f * density).toInt(), (16f * density).toInt(), (16f * density).toInt())
        }
        root.addView(contentHost, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        fun page(): LinearLayout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        fun scroll(content: LinearLayout): ScrollView = ScrollView(context).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            isFillViewport = true
            addView(content)
        }

        contentContainer = page()
        physicalContainer = page()
        volumeContainer = page()
        gridContainer = page()
        gyroScroll = scroll(contentContainer!!)
        physicalScroll = scroll(physicalContainer!!)
        volumeScroll = scroll(volumeContainer!!)
        gridScroll = scroll(gridContainer!!)
        contentHost.addView(gridScroll)
        contentHost.addView(gyroScroll)
        contentHost.addView(physicalScroll)
        contentHost.addView(volumeScroll)
        gyroScroll?.visibility = View.GONE
        physicalScroll?.visibility = View.GONE
        volumeScroll?.visibility = View.GONE

        addView(root)
    }

    private fun rebuildContent() {
        val container = contentContainer ?: return
        container.removeAllViews()
        gyroAdvancedContainer = null
        gyroModeHintView = null
        gyroCoordinateSystemSpinner = null
        gyroBaseDirectionSpinner = null
        gyroBaseDirectionLabel = null
        gyroStickCurveContainer = null
        gyroStickCurveView = null

        val density = resources.displayMetrics.density

        // ── Gyro orientation ──
        buildGyroSelector(density, container)

        container.addView(View(context).apply {
            background = GradientDrawable().apply { setColor(-0x444445) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1f * density).toInt()).apply {
            topMargin = (4f * density).toInt()
            bottomMargin = (8f * density).toInt()
        })

        // ── Gyro activation mode ──
        container.addView(sectionLabel(context.getString(R.string.i18n_gyro_activation), density))
        container.addView(hintLabel(context.getString(R.string.i18n_gyro_activation_hint), density))

        val gyroActivateItems = listOf(context.getString(R.string.i18n_always_on), context.getString(R.string.i18n_enable_while_a_specific_button_is_held))
        val gyroActivateSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, gyroActivateItems).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(gyroActivateMode.ordinal)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    val mode = if (pos == 1) GyroActivateMode.BUTTON else GyroActivateMode.ALWAYS
                    if (mode != gyroActivateMode) {
                        gyroActivateMode = mode
                        listener?.onGyroActivateModeChanged(mode)
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        container.addView(gyroActivateSpinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (4f * density).toInt()
            bottomMargin = (12f * density).toInt()
        })

        // ── Gyro mapping mode ──
        container.addView(sectionLabel(context.getString(R.string.i18n_gyro_behavior), density))
        container.addView(hintLabel(context.getString(R.string.i18n_gyro_behavior_hint), density))

        val modeSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, gyroModeItems).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(mappingModeValues.indexOf(gyroMode).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    val mode = mappingModeValues.getOrNull(pos) ?: GyroMode.HANDHELD
                    if (mode != gyroMode) {
                        gyroMode = mode
                        listener?.onGyroModeChanged(mode)
                    }
                    updateGyroModeVisibility()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        container.addView(modeSpinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (4f * density).toInt()
            bottomMargin = (4f * density).toInt()
        })
        gyroModeHintView = hintLabel("", density)
        container.addView(gyroModeHintView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = (12f * density).toInt()
        })

        // ── Advanced settings (hidden for 手柄陀螺仪) ──
        gyroAdvancedContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val advanced = gyroAdvancedContainer!!

        // Gyro base direction
        gyroBaseDirectionLabel = sectionLabel(context.getString(R.string.i18n_base_direction), density)
        advanced.addView(gyroBaseDirectionLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (4f * density).toInt()
            bottomMargin = (2f * density).toInt()
        })

        val baseDirectionItems = listOf(context.getString(R.string.i18n_vertical), context.getString(R.string.i18n_flat))
        gyroBaseDirectionSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, baseDirectionItems).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(baseDirectionValues.indexOf(gyroBaseDirection).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    val direction = baseDirectionValues.getOrNull(pos) ?: GyroBaseDirection.VERTICAL
                    if (direction != gyroBaseDirection) {
                        gyroBaseDirection = direction
                        listener?.onGyroBaseDirectionChanged(direction)
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        advanced.addView(gyroBaseDirectionSpinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (4f * density).toInt()
            bottomMargin = (12f * density).toInt()
        })

        // Gyro coordinate system
        advanced.addView(sectionLabel(context.getString(R.string.i18n_coordinate_system), density))

        val gyroCoordinateSystemItems = listOf(context.getString(R.string.i18n_yaw), context.getString(R.string.i18n_roll), context.getString(R.string.i18n_yaw_roll), context.getString(R.string.i18n_world_space))
        gyroCoordinateSystemSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, gyroCoordinateSystemItems).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(coordinateSystemValues.indexOf(gyroCoordinateSystem).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    val coordinateSystem = coordinateSystemValues.getOrNull(pos) ?: GyroCoordinateSystem.YAW_ROLL
                    if (coordinateSystem != gyroCoordinateSystem) {
                        gyroCoordinateSystem = coordinateSystem
                        listener?.onGyroCoordinateSystemChanged(coordinateSystem)
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        advanced.addView(gyroCoordinateSystemSpinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (4f * density).toInt()
            bottomMargin = (12f * density).toInt()
        })

        // Sensitivity / dead zones
        addSeekbar(advanced, context.getString(R.string.i18n_sensitivity), gyroModeSensitivity, 1, 100) {
            gyroModeSensitivity = it
            listener?.onGyroModeSensitivityChanged(it)
        }

        // Shared sensitivity curve for the gyro / accel -> stick modes.
        gyroStickCurveContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        gyroStickCurveView = buildCurveSection(
            gyroStickCurveContainer!!,
            density,
            gyroStickCurve,
            onChanged = { applyCurve(it, fromOverlay = false) },
            onOverlayChanged = { applyCurve(it, fromOverlay = true) },
        )
        advanced.addView(gyroStickCurveContainer!!)

        addSeekbar(advanced, context.getString(R.string.i18n_gyro_dead_zone), gyroDeadZone, 0, 100) {
            gyroDeadZone = it
            listener?.onGyroDeadZoneChanged(it)
        }
        addSeekbar(advanced, context.getString(R.string.i18n_gyro_anti_dead_zone), gyroReverseDeadZone, 0, 100) {
            gyroReverseDeadZone = it
            listener?.onGyroReverseDeadZoneChanged(it)
        }

        container.addView(advanced)
        updateGyroModeVisibility()
    }

    /** 构建“网格”标签页：开关、密度滑块与可视化预览。 */
    private fun rebuildGridContent() {
        val container = gridContainer ?: return
        container.removeAllViews()
        val density = resources.displayMetrics.density

        container.addView(sectionLabel(context.getString(R.string.i18n_grid), density))

        val toggle = CheckBox(context).apply {
            text = context.getString(R.string.i18n_use_grid)
            setTextColor(-0x444445)
            textSize = 14f
            isChecked = gridUseGrid
            setPadding(0, (8f * density).toInt(), 0, (4f * density).toInt())
            setOnCheckedChangeListener { _, checked ->
                if (checked == gridUseGrid) return@setOnCheckedChangeListener
                gridUseGrid = checked
                gridDensityContainer?.visibility = if (checked) View.VISIBLE else View.GONE
                gridPreview?.setState(gridUseGrid, gridDensity)
                listener?.onGridSettingsChanged(gridUseGrid, gridDensity)
            }
        }
        container.addView(toggle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        container.addView(hintLabel(context.getString(R.string.i18n_grid_hint), density))

        gridPreview = GridDensityPreviewView(context).apply {
            setState(gridUseGrid, gridDensity)
        }
        container.addView(gridPreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (150f * density).toInt(),
        ).apply {
            topMargin = (8f * density).toInt()
            bottomMargin = (4f * density).toInt()
        })

        gridDensityContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        addSeekbar(
            gridDensityContainer!!,
            context.getString(R.string.i18n_grid_density),
            gridDensity,
            LayoutPreset.MIN_GRID_DENSITY,
            LayoutPreset.MAX_GRID_DENSITY,
            onStartTracking = { listener?.onGridDensityDragStart() },
            onStopTracking = { listener?.onGridDensityDragEnd() },
            onChange = { value ->
                gridDensity = value
                gridPreview?.setState(gridUseGrid, value)
                listener?.onGridSettingsChanged(gridUseGrid, value)
            },
        )
        gridDensityContainer?.visibility = if (gridUseGrid) View.VISIBLE else View.GONE
        container.addView(gridDensityContainer)
    }

    private val gyroModeItems = listOf(
        context.getString(R.string.i18n_gamepad_gyro), context.getString(R.string.i18n_gyro_to_mouse), context.getString(R.string.i18n_gyro_to_left_stick_view), context.getString(R.string.i18n_gyro_to_right_stick_view),
        context.getString(R.string.i18n_gyro_to_left_stick_direction), context.getString(R.string.i18n_gyro_to_right_stick_direction),
    )

    private fun sectionLabel(text: String, density: Float): TextView = TextView(context).apply {
        this.text = text
        setTextColor(-0x1)
        textSize = 15f
        setPadding(0, (8f * density).toInt(), 0, 0)
    }

    /** Small secondary-color explanation shown under an ambiguous setting. */
    private fun hintLabel(text: String, density: Float): TextView = TextView(context).apply {
        this.text = text
        setTextColor(-0x444445)
        textSize = 12f
        setPadding(0, (2f * density).toInt(), 0, (4f * density).toInt())
        setLineSpacing(2f * density, 1f)
    }

    private fun buildGyroSelector(density: Float, container: LinearLayout) {
        val tv = TextView(context).apply {
            text = context.getString(R.string.i18n_motion_orientation)
            setTextColor(-0x1)
            textSize = 14f
        }
        container.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = (6f * density).toInt()
        })

        val items = listOf(context.getString(R.string.i18n_unspecified), context.getString(R.string.i18n_landscape), context.getString(R.string.i18n_portrait), context.getString(R.string.i18n_inverted_portrait))
        val spinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, items).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection((gyroOrientation?.ordinal?.plus(1)) ?: 0)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    val orientation = when (pos) {
                        1 -> GyroOrientation.LANDSCAPE
                        2 -> GyroOrientation.PORTRAIT
                        3 -> GyroOrientation.PORTRAIT_INVERTED
                        else -> null
                    }
                    if (orientation != gyroOrientation) {
                        gyroOrientation = orientation
                        listener?.onGyroOrientationChanged(orientation)
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        container.addView(spinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = (8f * density).toInt()
        })
    }

    private fun updateGyroModeVisibility() {
        val vis = if (gyroMode != GyroMode.HANDHELD) View.VISIBLE else View.GONE
        gyroAdvancedContainer?.visibility = vis

        val needCoordSystem = gyroMode == GyroMode.MOUSE ||
            gyroMode == GyroMode.LEFT_STICK ||
            gyroMode == GyroMode.RIGHT_STICK
        gyroCoordinateSystemSpinner?.visibility = if (needCoordSystem) View.VISIBLE else View.GONE

        val needBaseDirection = gyroMode == GyroMode.ACCELEROMETER_LEFT_STICK ||
            gyroMode == GyroMode.ACCELEROMETER_RIGHT_STICK
        gyroBaseDirectionSpinner?.visibility = if (needBaseDirection) View.VISIBLE else View.GONE
        gyroBaseDirectionLabel?.visibility = if (needBaseDirection) View.VISIBLE else View.GONE

        // 转鼠标与转摇杆（含加速度计转向）共用同一条灵敏度曲线。
        val needStickCurve = gyroMode == GyroMode.MOUSE ||
            gyroMode == GyroMode.LEFT_STICK ||
            gyroMode == GyroMode.RIGHT_STICK ||
            gyroMode == GyroMode.ACCELEROMETER_LEFT_STICK ||
            gyroMode == GyroMode.ACCELEROMETER_RIGHT_STICK
        gyroStickCurveContainer?.visibility = if (needStickCurve) View.VISIBLE else View.GONE
        updateGyroModeHint()
    }

    private fun updateGyroModeHint() {
        val hintRes = when (gyroMode) {
            GyroMode.MOUSE -> R.string.i18n_gyro_mode_mouse_hint
            GyroMode.LEFT_STICK, GyroMode.RIGHT_STICK -> R.string.i18n_gyro_mode_view_hint
            GyroMode.ACCELEROMETER_LEFT_STICK, GyroMode.ACCELEROMETER_RIGHT_STICK ->
                R.string.i18n_gyro_mode_direction_hint
            GyroMode.HANDHELD, GyroMode.NONE -> R.string.i18n_gyro_mode_handheld_hint
        }
        gyroModeHintView?.setText(hintRes)
    }

    /** Routes a curve edit from either the inline editor or the enlarged overlay to both views. */
    private fun applyCurve(list: List<Float>?, fromOverlay: Boolean) {
        gyroStickCurve = list
        listener?.onGyroStickCurveChanged(list)
        if (fromOverlay) gyroStickCurveView?.setFromFlatList(list) else curveZoom?.setCurve(list)
    }

    /**
     * Builds the standard "灵敏度曲线" editor (preset spinner + inline editor + delete/reset/enlarge
     * buttons) into [container]. [onChanged] receives every edit; when the enlarged overlay edits
     * the curve the inline editor is kept in sync.
     */
    private fun buildCurveSection(
        container: LinearLayout,
        density: Float,
        initial: List<Float>?,
        onChanged: (List<Float>?) -> Unit,
        onOverlayChanged: ((List<Float>?) -> Unit)? = null,
    ): CurveEditorView {
        container.addView(sectionLabel(context.getString(R.string.i18n_sensitivity_curve), density))
        val presetLabels = listOf(context.getString(R.string.i18n_custom)) + SensitivityCurve.PRESETS.map { context.getString(it.labelRes) }
        val presetSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, presetLabels).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(0)
        }
        container.addView(presetSpinner, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = (4f * density).toInt() })

        val curveView = CurveEditorView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (200f * density).toInt(),
            )
            setFromFlatList(initial)
        }
        curveView.onPointsChanged = { list ->
            onChanged(list)
            presetSpinner.setSelection(0)
        }
        container.addView(curveView)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = (4f * density).toInt() }
        }
        fun curveButton(label: String, onClick: () -> Unit): Button = Button(context).apply {
            text = label
            setTextColor(-0x1)
            textSize = 12f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, TypedValue.COMPLEX_UNIT_SP)
            setBackgroundResource(R.drawable.button_flat)
            setOnClickListener { onClick() }
        }
        btnRow.addView(curveButton(context.getString(R.string.i18n_delete_selected_point)) { curveView.deleteSelected() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (4f * density).toInt()
            })
        btnRow.addView(curveButton(context.getString(R.string.i18n_reset_to_straight_line)) {
            curveView.setFromFlatList(null)
            onChanged(null)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = (4f * density).toInt()
        })
        btnRow.addView(curveButton(context.getString(R.string.i18n_zoom_in)) {
            curveZoom?.show(curveView.flatList()) { list ->
                if (onOverlayChanged != null) {
                    onOverlayChanged(list)
                } else {
                    onChanged(list)
                    curveView.setFromFlatList(list)
                }
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        container.addView(btnRow)

        presetSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position <= 0) return
                val preset = SensitivityCurve.PRESETS[position - 1]
                curveView.setFromFlatList(preset.points)
                onChanged(preset.points)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        return curveView
    }

    // ── Physical-controller stick tuning ────────────────────

    /**
     * Appends the analog shaping controls (dead zone / anti dead zone / curve) for the physical
     * joystick named by [key] into its mapping card, right below the gyro-activation checkbox.
     * Also adds the stick mapping selector (4/8-way buttons, left/right stick, mouse) and, for the
     * two button modes, one independent output editor per direction.
     */
    fun appendStickTuning(
        container: LinearLayout,
        key: String,
        onModeChanged: (() -> Unit)? = null,
    ) {
        val density = resources.displayMetrics.density
        val isLeft = key == PhysicalInputs.KEY_LEFT_JOYSTICK
        val get: () -> PhysicalStickSettings = if (isLeft) ({ physicalLeftStick }) else ({ physicalRightStick })
        val set: (PhysicalStickSettings) -> Unit =
            if (isLeft) ({ physicalLeftStick = it }) else ({ physicalRightStick = it })

        // ── 摇杆映射 ──
        container.addView(sectionLabel(context.getString(R.string.i18n_stick_mapping), density))
        val modeValues: List<PhysicalStickMode?> = listOf(null) + PhysicalStickMode.entries
        val modeLabels = listOf(context.getString(R.string.i18n_native_mapping)) +
            PhysicalStickMode.entries.map { context.getString(it.labelRes) }
        val directionsContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val mouseSensitivityContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        // 鼠标灵敏度只在鼠标模式显示；100% = 基准速度。
        fun renderMouseSensitivity() {
            mouseSensitivityContainer.removeAllViews()
            if (get().mode != PhysicalStickMode.MOUSE) return
            addSeekbar(
                mouseSensitivityContainer,
                context.getString(R.string.i18n_mouse_sensitivity),
                get().mouseSensitivity,
                PhysicalStickSettings.MIN_MOUSE_SENSITIVITY,
                PhysicalStickSettings.MAX_MOUSE_SENSITIVITY,
            ) {
                set(get().copy(mouseSensitivity = it))
                notifyStickSettings()
            }
        }

        fun renderDirections() {
            directionsContainer.removeAllViews()
            for (direction in PhysicalStickDirection.forMode(get().mode)) {
                directionsContainer.addView(
                    buildStickDirectionEditor(direction, density, get, set, ::renderDirections),
                )
            }
            renderMouseSensitivity()
        }

        val modeSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, modeLabels).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(modeValues.indexOf(get().mode).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    val mode = modeValues.getOrNull(pos)
                    if (mode == get().mode) return
                    set(get().copy(mode = mode))
                    notifyStickSettings()
                    renderDirections()
                    onModeChanged?.invoke()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        container.addView(modeSpinner, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = (4f * density).toInt()
            bottomMargin = (2f * density).toInt()
        })
        container.addView(directionsContainer)
        container.addView(mouseSensitivityContainer)
        renderDirections()

        addSeekbar(container, context.getString(R.string.i18n_dead_zone), get().deadZone, 0, 100) {
            set(get().copy(deadZone = it))
            notifyStickSettings()
        }
        addSeekbar(container, context.getString(R.string.i18n_anti_dead_zone), get().reverseDeadZone, 0, 100) {
            set(get().copy(reverseDeadZone = it))
            notifyStickSettings()
        }
        buildCurveSection(container, density, get().curve, onChanged = { list ->
            set(get().copy(curve = list))
            notifyStickSettings()
        })
    }

    /**
     * Appends the physical-controller touchpad mapping to its card: native passthrough or mouse.
     *
     * 鼠标模式下列出可自定义的手势（点击 / 滑动 / 双击拖动）、灵敏度与滚动方向。
     * 触摸板最多两指，因此只提供单指 / 双指手势；触摸板按压由按键映射处理，不在此配置。
     */
    fun appendTouchpadTuning(
        container: LinearLayout,
        key: String,
        onModeChanged: (() -> Unit)? = null,
    ) {
        if (key != PhysicalInputs.KEY_TOUCHPAD) return
        val density = resources.displayMetrics.density
        container.addView(sectionLabel(context.getString(R.string.i18n_touchpad_mapping), density))

        val modeValues = PhysicalTouchpadMode.entries
        val modeLabels = modeValues.map { context.getString(it.labelRes) }
        val mouseOptions = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        fun set(updated: PhysicalTouchpadSettings) {
            physicalTouchpad = updated
            listener?.onPhysicalTouchpadSettingsChanged(updated)
        }

        fun render() {
            mouseOptions.visibility = if (physicalTouchpad.isMouse) View.VISIBLE else View.GONE
        }

        val modeSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, modeLabels).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(modeValues.indexOf(physicalTouchpad.mode).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    val mode = modeValues.getOrNull(pos) ?: PhysicalTouchpadMode.NATIVE
                    if (mode == physicalTouchpad.mode) return
                    set(physicalTouchpad.copy(mode = mode))
                    render()
                    onModeChanged?.invoke()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        container.addView(modeSpinner, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = (4f * density).toInt()
            bottomMargin = (2f * density).toInt()
        })
        container.addView(mouseOptions)

        addMouseGestureActionSpinner(
            mouseOptions,
            context.getString(R.string.i18n_single_tap),
            MouseGestureAction.TAP_ACTIONS,
            physicalTouchpad.singleTapAction,
        ) { set(physicalTouchpad.copy(singleTapAction = it)) }
        addMouseGestureActionSpinner(
            mouseOptions,
            context.getString(R.string.i18n_two_finger_tap),
            MouseGestureAction.TAP_ACTIONS,
            physicalTouchpad.twoFingerTapAction,
        ) { set(physicalTouchpad.copy(twoFingerTapAction = it)) }
        addMouseGestureActionSpinner(
            mouseOptions,
            context.getString(R.string.i18n_double_tap_then_drag),
            MouseGestureAction.DRAG_ACTIONS,
            physicalTouchpad.doubleTapDragAction,
        ) { set(physicalTouchpad.copy(doubleTapDragAction = it)) }
        addMouseGestureActionSpinner(
            mouseOptions,
            context.getString(R.string.i18n_one_finger_swipe),
            MouseGestureAction.SWIPE_ACTIONS,
            physicalTouchpad.oneFingerSwipeAction,
        ) { set(physicalTouchpad.copy(oneFingerSwipeAction = it)) }
        addMouseGestureActionSpinner(
            mouseOptions,
            context.getString(R.string.i18n_two_finger_swipe),
            MouseGestureAction.SWIPE_ACTIONS,
            physicalTouchpad.twoFingerSwipeAction,
        ) { set(physicalTouchpad.copy(twoFingerSwipeAction = it)) }

        addSeekbar(
            mouseOptions,
            context.getString(R.string.i18n_mouse_sensitivity),
            physicalTouchpad.mouseSensitivity,
            PhysicalTouchpadSettings.MIN_SENSITIVITY,
            PhysicalTouchpadSettings.MAX_SENSITIVITY,
        ) { set(physicalTouchpad.copy(mouseSensitivity = it)) }
        addSeekbar(
            mouseOptions,
            context.getString(R.string.i18n_scroll_sensitivity),
            physicalTouchpad.scrollSensitivity,
            PhysicalTouchpadSettings.MIN_SENSITIVITY,
            PhysicalTouchpadSettings.MAX_SENSITIVITY,
        ) { set(physicalTouchpad.copy(scrollSensitivity = it)) }

        val invertV = CheckBox(context).apply {
            text = context.getString(R.string.i18n_invert_vertical_scroll)
            setTextColor(-0x444445)
            textSize = 14f
            isChecked = physicalTouchpad.invertScrollV
            setPadding(0, (4f * density).toInt(), 0, 0)
            setOnCheckedChangeListener { _, checked ->
                set(physicalTouchpad.copy(invertScrollV = checked))
            }
        }
        mouseOptions.addView(invertV, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        val invertH = CheckBox(context).apply {
            text = context.getString(R.string.i18n_invert_horizontal_scroll)
            setTextColor(-0x444445)
            textSize = 14f
            isChecked = physicalTouchpad.invertScrollH
            setPadding(0, (4f * density).toInt(), 0, 0)
            setOnCheckedChangeListener { _, checked ->
                set(physicalTouchpad.copy(invertScrollH = checked))
            }
        }
        mouseOptions.addView(invertH, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        render()
    }

    /** 触摸板手势动作下拉框：标签 + Spinner。 */
    private fun addMouseGestureActionSpinner(
        container: LinearLayout,
        label: String,
        actions: List<MouseGestureAction>,
        current: MouseGestureAction,
        onChange: (MouseGestureAction) -> Unit,
    ) {
        val density = resources.displayMetrics.density
        val tv = TextView(context).apply {
            text = label
            setTextColor(-0x1)
            textSize = 14f
            setPadding(0, (8f * density).toInt(), 0, 0)
        }
        container.addView(tv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        val items = actions.map { context.getString(it.displayNameRes) }
        val spinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, items).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(actions.indexOf(current).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    onChange(actions.getOrNull(pos) ?: return)
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        container.addView(spinner, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = (4f * density).toInt()
            bottomMargin = (4f * density).toInt()
        })
    }

    /**
     * One direction row of the 4/8-way stick mapping: label + output chips + add/clear, and the
     * combo-timing controls once the direction has outputs.
     *
     * [rerender] rebuilds the whole direction list after a structural change (mode-independent);
     * timing edits deliberately do not rerender so the seekbar keeps its drag.
     */
    private fun buildStickDirectionEditor(
        direction: PhysicalStickDirection,
        density: Float,
        get: () -> PhysicalStickSettings,
        set: (PhysicalStickSettings) -> Unit,
        rerender: () -> Unit,
    ): View {
        fun update(transform: (PhysicalStickDirectionSettings) -> PhysicalStickDirectionSettings) {
            val base = get().directionAt(direction)
            set(get().withDirection(direction, transform(base)))
            notifyStickSettings()
        }

        fun updateAndRerender(transform: (PhysicalStickDirectionSettings) -> PhysicalStickDirectionSettings) {
            update(transform)
            rerender()
        }

        val current = get().directionAt(direction)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(
            TextView(context).apply {
                text = context.getString(direction.labelRes)
                setTextColor(-0x1)
                textSize = 13f
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6f * density).toInt() },
        )
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val chips = FlowLayout(context)
        row.addView(
            chips,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (6f * density).toInt()
            },
        )
        fillStickDirectionChips(chips, current.outputs, density) { removed ->
            updateAndRerender { it.copy(outputs = it.outputs - removed) }
        }

        row.addView(
            Button(context, null, 0, R.style.GamepadChip).apply {
                text = context.getString(R.string.i18n_add_b58c75)
                setOnClickListener {
                    listener?.onPickPhysicalStickOutputs(get().directionAt(direction).outputs) { picked ->
                        updateAndRerender { it.copy(outputs = picked) }
                    }
                }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (36f * density).toInt()),
        )
        row.addView(
            Button(context, null, 0, R.style.GamepadChip).apply {
                text = context.getString(R.string.i18n_clear)
                setOnClickListener { updateAndRerender { it.copy(outputs = emptyList()) } }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (36f * density).toInt()).apply {
                leftMargin = (4f * density).toInt()
            },
        )
        column.addView(row)
        column.addView(View(context).apply {
            minimumHeight = (2f * density).toInt()
        })

        if (current.outputs.isNotEmpty()) {
            val timing = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            timing.addComboTimingControls(current.comboTiming, current.comboIntervalMs) { t, ms ->
                update { it.copy(comboTiming = t, comboIntervalMs = ms) }
            }
            column.addView(timing)
        }
        return column
    }

    private fun fillStickDirectionChips(
        container: FlowLayout,
        outputs: List<Int>,
        density: Float,
        onRemove: (Int) -> Unit,
    ) {
        container.removeAllViews()
        if (outputs.isEmpty()) {
            container.addView(
                TextView(context).apply {
                    text = context.getString(R.string.i18n_unmapped)
                    setTextColor(-0x444445)
                    textSize = 12f
                },
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            return
        }
        for (bit in outputs) {
            val chip = TextView(context).apply {
                text = BitNameMapper.getBitName(bit)
                setTextColor(-0x1)
                textSize = 11f
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_chip)
                val h = (4f * density).toInt()
                val w = (6f * density).toInt()
                setPadding(w, h, w, h)
                setOnClickListener { onRemove(bit) }
            }
            container.addView(
                chip,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private fun notifyStickSettings() {
        listener?.onPhysicalStickSettingsChanged(physicalLeftStick, physicalRightStick)
    }

    /** True while the enlarged curve editor is covering the page (used to consume the back key). */
    fun isCurveOverlayVisible(): Boolean = curveZoom?.isOverlayVisible == true

    fun hideCurveOverlay() {
        curveZoom?.hide()
    }

    private fun addSeekbar(
        container: LinearLayout,
        label: String,
        value: Int,
        min: Int,
        max: Int,
        onStartTracking: (() -> Unit)? = null,
        onStopTracking: (() -> Unit)? = null,
        onChange: (Int) -> Unit,
    ) {
        val density = resources.displayMetrics.density
        val btnSize = (32f * density).toInt()
        var currentValue = value.coerceIn(min, max)

        var et: EditText? = null
        var seek: SeekBar? = null

        val tv = TextView(context).apply {
            text = label
            setTextColor(-0x444445)
            textSize = 13f
        }

        et = EditText(context).apply {
            setText("$currentValue")
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(-0x444445)
            setBackgroundResource(R.drawable.bg_small_btn)
            setPadding((4f * density).toInt(), 0, (4f * density).toInt(), 0)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_NEXT) {
                    val parsed = text.toString().toIntOrNull() ?: currentValue
                    val clamped = parsed.coerceIn(min, max)
                    if (clamped != currentValue) {
                        currentValue = clamped
                        seek?.progress = clamped - min
                        onChange(clamped)
                    }
                    clearFocus()
                }
                false
            }
            setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    val parsed = text.toString().toIntOrNull() ?: currentValue
                    val clamped = parsed.coerceIn(min, max)
                    if (clamped != currentValue) {
                        currentValue = clamped
                        seek?.progress = clamped - min
                        onChange(clamped)
                    }
                }
            }
        }

        val btnMinus = TextView(context).apply {
            text = "-"
            setTextColor(-0x1)
            textSize = 16f
            gravity = Gravity.CENTER
            isClickable = true
            setBackgroundResource(R.drawable.button_flat)
            setOnClickListener {
                val clamped = (currentValue - 1).coerceIn(min, max)
                if (clamped != currentValue) {
                    currentValue = clamped
                    et?.setText("$clamped")
                    seek?.progress = clamped - min
                    onChange(clamped)
                }
            }
        }

        val btnPlus = TextView(context).apply {
            text = "+"
            setTextColor(-0x1)
            textSize = 16f
            gravity = Gravity.CENTER
            isClickable = true
            setBackgroundResource(R.drawable.button_flat)
            setOnClickListener {
                val clamped = (currentValue + 1).coerceIn(min, max)
                if (clamped != currentValue) {
                    currentValue = clamped
                    et?.setText("$clamped")
                    seek?.progress = clamped - min
                    onChange(clamped)
                }
            }
        }

        seek = SeekBar(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            this.max = max - min
            progress = currentValue - min
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        var p = v.parent
                        while (p != null) {
                            p.requestDisallowInterceptTouchEvent(true)
                            p = p.parent
                        }
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        var p = v.parent
                        while (p != null) {
                            p.requestDisallowInterceptTouchEvent(false)
                            p = p.parent
                        }
                    }
                }
                false
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val newVal = progress + min
                        currentValue = newVal
                        et?.setText("$newVal")
                        onChange(newVal)
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar) {
                    onStartTracking?.invoke()
                }

                override fun onStopTrackingTouch(sb: SeekBar) {
                    onStopTracking?.invoke()
                }
            })
        }

        val row1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        row1.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_VERTICAL
        })
        row1.addView(et, LinearLayout.LayoutParams(0, btnSize, 1f).apply {
            leftMargin = (8f * density).toInt()
            rightMargin = (4f * density).toInt()
        })
        row1.addView(btnMinus, LinearLayout.LayoutParams(btnSize, btnSize).apply { rightMargin = (4f * density).toInt() })
        row1.addView(btnPlus, LinearLayout.LayoutParams(btnSize, btnSize))
        container.addView(row1)

        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (4f * density).toInt()
            }
        }
        row2.addView(seek)
        container.addView(row2)
    }

    companion object {
        const val SHOW_DURATION_MS = 200L
        const val HIDE_DURATION_MS = 150L
    }
}
