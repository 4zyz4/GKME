package com.zyz4.gkme.view

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import androidx.core.view.isVisible
import com.zyz4.gkme.CATEGORY_SWITCH_DURATION
import com.zyz4.gkme.easeOutQuint
import com.zyz4.gkme.model.AppSettings
import com.zyz4.gkme.model.ButtonPosition
import com.zyz4.gkme.model.ComboTiming
import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.model.GyroOrientation
import com.zyz4.gkme.model.LayoutPreset
import com.zyz4.gkme.model.PhysicalInputMapping
import com.zyz4.gkme.model.PhysicalStickSettings
import com.zyz4.gkme.model.PhysicalTouchpadSettings
import com.zyz4.gkme.model.StickOutputSnapshot
import com.zyz4.gkme.view.JoystickView
import com.zyz4.gkme.view.CustomKeypadView
import com.zyz4.gkme.view.inputdispatcher.GamepadInputDispatcher
import com.zyz4.gkme.view.inputdispatcher.LayoutEngine
import com.zyz4.gkme.view.inputdispatcher.EditModeState
import com.zyz4.gkme.view.inputdispatcher.OldSlotState
import com.zyz4.gkme.view.inputdispatcher.SlotMatcher
import com.zyz4.gkme.view.inputdispatcher.EditCommand
import com.zyz4.gkme.view.inputdispatcher.toRawEvent
import com.zyz4.gkme.view.inputdispatcher.InteractionResult
import com.zyz4.gkme.view.inputdispatcher.TouchpadClickDetector
import com.zyz4.gkme.view.inputdispatcher.MouseInputDispatcher
import com.zyz4.gkme.view.inputdispatcher.isTouchpadId
import kotlin.math.roundToInt

class GamepadLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : ViewGroup(context, attrs, defStyleAttr) {

    private val dispatcher = GamepadInputDispatcher(
        layoutEngine = LayoutEngine,
        hitResolver = com.zyz4.gkme.view.inputdispatcher.HitResolver,
        followAreaStrategy = com.zyz4.gkme.view.inputdispatcher.FollowAreaStrategy,
        swipeTriggerStrategy = com.zyz4.gkme.view.inputdispatcher.SwipeTriggerStrategy,
        slotMatcher = com.zyz4.gkme.view.inputdispatcher.SlotMatcher,
        clickDetector = com.zyz4.gkme.view.inputdispatcher.TouchpadClickDetector,
    )

    private val gamepadRenderer = GamepadRenderer(
        gridCols = GRID_COLS,
        handleSizeDp = HANDLE_SIZE_DP.toFloat(),
        gridBaseAlpha = GRID_BASE_ALPHA,
        markerDistDp = 4f,
        density = density,
    )

    private val gamepadEditGesture = GamepadEditGesture()

    private val gamepadFollowAreaTrigger = GamepadFollowAreaTrigger(
        dispatchToChild = { child, event, action, pointerIdx -> dispatchToChild(child, event, action, pointerIdx) },
        setForceFollowFinger = { child, enabled ->
            when (child) {
                is JoystickView -> child.forceFollowFinger = enabled
                is DpadPadView -> child.forceFollowFinger = enabled
                is CustomKeypadView -> child.forceFollowFinger = enabled
            }
        },
        setTouchTargets = { pid, targets -> touchSession.touchTargets[pid] = targets.toMutableList() },
    )

    private val gamepadLayoutApplier = GamepadLayoutApplier()

    private var _editState = EditModeState()
    private var _slotState = OldSlotState()
    private var _dispatcherLastButtonState = 0
    private var _swipeActive = emptySet<String>()

    init {
        setWillNotDraw(false)
        setClipChildren(false)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        bringSettingsToFront()
    }

    companion object {
        /** 旧版固定网格列数；持久化的 x/y/width/height 始终使用该坐标系。 */
        const val GRID_COLS = LayoutPreset.BASE_GRID_COLS
        const val MIN_GRID_DENSITY = LayoutPreset.MIN_GRID_DENSITY
        const val DEFAULT_GRID_DENSITY = LayoutPreset.DEFAULT_GRID_DENSITY
        const val MAX_GRID_DENSITY = LayoutPreset.MAX_GRID_DENSITY
        const val SETTINGS_BUTTON_ID = "btnSettings"
        private const val HANDLE_SIZE_DP = 8f
        private const val HANDLE_HIT_DP = 16f
        private const val GRID_BASE_ALPHA = 170
        private val JOYSTICK_IDS = setOf("leftJoystick", "rightJoystick")
    }

    // Grid fade animation
    private var gridAlpha = 0f
    private var gridAnimator: ValueAnimator? = null

    // 布局切换擦除动画：旧布局快照从右向左擦除，露出新布局。
    private var switchSnapshot: Bitmap? = null
    private var switchProgress = 1f
    private var switchAnimator: ValueAnimator? = null

    // Opacity preview
    private var previewOpacity = false
    private var previewIdleOpacity = true
    private var previewButtonId: String? = null


    private var cellW = 0f
    private var cellH = 0f
    private var appearanceSettings: AppSettings? = null
    private var appearanceStructureKey: AppearanceStructure? = null

    // ── 布局级网格配置 ──────────────────────────────────────
    /** 是否启用网格吸附（关闭后不绘制网格，控件自由摆放）。 */
    private var currentUseGrid = true
    /** 网格密度（列数），30..240。 */
    private var currentGridDensity = DEFAULT_GRID_DENSITY
    /** 当前内部坐标系的列数：启用网格时为 [currentGridDensity]，关闭时为视图像素宽度（1 单位 = 1 px）。 */
    private var gridCols = GRID_COLS
    /** 当前内部坐标系的可见行数，用于拖拽/缩放的边界限制。 */
    private var gridRows = GRID_COLS
    /** 关闭网格且尚无真实宽度时，等待首次 onLayout 把旧版 120 列坐标换算成像素坐标。 */
    private var pendingFreeGridInit = false
    /** 载入自由布局后，等待首次 onLayout 获取真实尺寸再换算自由百分比。 */
    private var pendingFreeGeometry = false
    /** 拖动网格密度滑块时的基准几何，避免逐步取整产生累积偏移；为 null 表示未在拖动。 */
    private var gridScaleBaseline: List<ButtonPosition>? = null
    /** [gridScaleBaseline] 对应的列数。 */
    private var gridScaleBaselineCols = GRID_COLS

    private var buttonsList: List<ButtonPosition> = emptyList()
    /** id → 布局项缓存：状态刷新时逐帧按 id 查找会退化成 O(n²)。 */
    private var buttonsById: Map<String, ButtonPosition> = emptyMap()
    /** 控件 → 输出 token 缓存，随布局/映射变化整体失效。 */
    private val tokensByChild = java.util.WeakHashMap<View, Set<String>>()
    /** `allControls` 的 baseId → 键盘码索引，避免每次刷新线性查找。 */
    private val keyCodeByBaseId: Map<String, Int> by lazy {
        com.zyz4.gkme.allControls
            .filter { it.keyboardKeyCode != 0 }
            .associate { it.baseId to it.keyboardKeyCode }
    }

    var currentButtons: List<ButtonPosition>
        get() = buttonsList
        private set(value) {
            buttonsList = value
            buttonsById = value.associateBy { it.id }
            tokensByChild.clear()
        }
    var currentGyroOrientation: GyroOrientation? = null
        private set
    var currentGyroActivateMode: com.zyz4.gkme.model.GyroActivateMode? = null
        private set
    var currentGyroMode: com.zyz4.gkme.model.GyroMode? = null
        private set
    var currentGyroModeSensitivity: Int? = null
        private set
    var currentGyroDeadZone: Int? = null
        private set
    var currentGyroReverseDeadZone: Int? = null
        private set
    var currentGyroStickCurve: List<Float>? = null
        private set
    var currentPhysicalInputMappings: Map<String, PhysicalInputMapping> = emptyMap()
        private set
    var currentLeftStickSettings: PhysicalStickSettings? = null
        private set
    var currentRightStickSettings: PhysicalStickSettings? = null
        private set
    var currentTouchpadSettings: PhysicalTouchpadSettings? = null
        private set
    var currentVolumeUpBits: List<Int> = emptyList()
        private set
    var currentVolumeDownBits: List<Int> = emptyList()
        private set
    var currentVolumeUpComboTiming: ComboTiming = ComboTiming.SIMULTANEOUS
        private set
    var currentVolumeUpComboIntervalMs: Int = ComboTiming.DEFAULT_INTERVAL_MS
        private set
    var currentVolumeDownComboTiming: ComboTiming = ComboTiming.SIMULTANEOUS
        private set
    var currentVolumeDownComboIntervalMs: Int = ComboTiming.DEFAULT_INTERVAL_MS
        private set
    val currentGyroPreset: com.zyz4.gkme.model.LayoutPreset
        get() = getPreset()
    private var isEditMode = false
    private val _selectedButtonIds = mutableSetOf<String>()

    /**
     * 编辑模式下当前选中的控件集合；单选时只包含一个元素。
     * 面板参数仍以 [selectedButtonId]（主选中项）为准。
     */
    val selectedButtonIds: Set<String>
        get() = _selectedButtonIds

    var selectedButtonId: String? = null
        private set(value) {
            field = value
            when {
                value == null -> _selectedButtonIds.clear()
                // 多选由 selectButtons() 维护，主选中项变化时保留其余成员。
                _selectedButtonIds.size > 1 && value in _selectedButtonIds -> Unit
                else -> {
                    _selectedButtonIds.clear()
                    _selectedButtonIds.add(value)
                }
            }
        }
    private var editSnapshot: LayoutPreset? = null
    var hasChanges = false
        private set

    // Button pressed state for active/idle opacity. Updating them refreshes
    // each control's alpha immediately (no full layout), so the active opacity
    // takes effect while a button is held.
    var _gamepadButtons: UInt = 0u
        set(value) {
            if (field == value) return
            field = value
            opacityRefreshPending = true
            pressedRefreshPending = true
            triggerRefreshPending = true
            requestVisualRefresh()
        }
    var ctrlEntryBitMap: Map<String, Int> = emptyMap()
        set(value) {
            if (field == value) return
            field = value
            tokensByChild.clear()
            opacityRefreshPending = true
            pressedRefreshPending = true
            requestVisualRefresh()
        }

    // Remaining host state needed to mirror mapped outputs (physical controller, gyro,
    // macro, volume keys) onto the on-screen controls, not only touch presses.
    var _gamepadDpad: Int = 0
        set(value) {
            if (field == value) return
            field = value
            opacityRefreshPending = true
            pressedRefreshPending = true
            requestVisualRefresh()
        }
    var _gamepadKeys: Set<Int> = emptySet()
        set(value) {
            if (field == value) return
            field = value
            opacityRefreshPending = true
            pressedRefreshPending = true
            requestVisualRefresh()
        }
    var _gamepadStickOutput: StickOutputSnapshot = StickOutputSnapshot()
        set(value) {
            if (field == value) return
            field = value
            joystickRefreshPending = true
            requestVisualRefresh()
        }
    var _gamepadLeftTrigger: Int = 0
        set(value) {
            if (field == value) return
            field = value
            triggerRefreshPending = true
            requestVisualRefresh()
        }
    var _gamepadRightTrigger: Int = 0
        set(value) {
            if (field == value) return
            field = value
            triggerRefreshPending = true
            requestVisualRefresh()
        }

    // ── 合并刷新 ─────────────────────────────────────────────
    // 主机状态每帧会连续写入 buttons/dpad/trigger/stick 四个属性，逐个立即刷新会让
    // 子控件被扫描 4~5 遍。这里按 vsync 合并成每帧一次，视觉效果不变。
    private var visualRefreshScheduled = false
    private var opacityRefreshPending = false
    private var pressedRefreshPending = false
    private var joystickRefreshPending = false
    private var triggerRefreshPending = false

    private val visualRefreshRunnable = Runnable { flushVisualRefresh() }

    private fun requestVisualRefresh() {
        if (visualRefreshScheduled) return
        visualRefreshScheduled = true
        if (isAttachedToWindow) {
            postOnAnimation(visualRefreshRunnable)
        } else {
            // 未挂载时没有下一帧回调（例如布局尚未 attach），立即刷新以免状态丢失。
            flushVisualRefresh()
        }
    }

    private fun flushVisualRefresh() {
        visualRefreshScheduled = false
        // 先刷新按下态：不透明度依据按下集合计算，不能用到上一帧的旧状态。
        if (pressedRefreshPending) {
            pressedRefreshPending = false
            refreshStatePressed()
        }
        if (opacityRefreshPending) {
            opacityRefreshPending = false
            refreshButtonOpacity()
        }
        if (triggerRefreshPending) {
            triggerRefreshPending = false
            refreshLinearTriggerOutputs()
        }
        if (joystickRefreshPending) {
            joystickRefreshPending = false
            refreshJoystickOutputs()
        }
    }

    /** Applies the host gamepad snapshot's button/dpad/trigger state in one call. */
    fun applyGamepadState(state: com.zyz4.gkme.model.GamepadState) {
        _gamepadButtons = state.buttons
        _gamepadDpad = state.dpad
        _gamepadLeftTrigger = state.leftTrigger
        _gamepadRightTrigger = state.rightTrigger
    }

    var isAdjustingFollowArea = false
        private set
    var adjustingFollowAreaId: String? = null
    var blockSelectionForGlobalSettings = false
        set

    private var draggingChild: View? = null
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f
    private var isGroupDragging = false
    private var groupDragDownX = 0f
    private var groupDragDownY = 0f
    private var groupDragMoved = false

    // 框选（marquee）视觉状态
    private var marqueeRect: android.graphics.RectF? = null
    private var marqueeSelectionIds: Set<String> = emptySet()

    private var resizingChild: View? = null
    private var resizeStartW = 0
    private var resizeStartH = 0
    private var resizeStartGridX = 0
    private var resizeStartGridY = 0

    // Follow area drag/resize state
    private var draggingFollowArea = false
    private var resizingFollowArea = false
    private var followAreaStartX = 0
    private var followAreaStartY = 0
    private var followAreaStartW = 0
    private var followAreaStartH = 0
    private var followAreaDragStartX = 0
    private var followAreaDragStartY = 0

    var listener: GamepadLayoutListener? = null

    private fun animateGridTo(targetAlpha: Float) {
        gridAnimator?.cancel()
        if (gridAlpha == targetAlpha) return
        gridAnimator = ValueAnimator.ofFloat(gridAlpha, targetAlpha).apply {
            duration = 200L
            addUpdateListener { anim ->
                gridAlpha = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** 关闭网格时不显示网格叠加层。 */
    private fun showGridOverlayIfEnabled() {
        if (currentUseGrid) animateGridTo(1f)
    }

    fun setOpacityPreview(buttonId: String, isIdle: Boolean, previewing: Boolean) {
        previewOpacity = previewing
        previewIdleOpacity = isIdle
        previewButtonId = if (previewing) buttonId else null
        requestLayout()
    }

    /** Applies idle/active alpha to state-driven controls when the gamepad button
     *  state changes, without triggering a full layout. */
    private fun isControlPressed(child: View): Boolean =
        child in touchPressedViews || child in statePressedViews

    private fun refreshButtonOpacity() {
        gamepadLayoutApplier.refreshButtonOpacity(
            childCount = childCount,
            getChildAt = { i -> getChildAt(i) },
            getButtonId = ::getButtonId,
            buttons = buttonsById,
            isPressed = ::isControlPressed,
            isEditMode = isEditMode,
            previewOpacity = previewOpacity,
            previewButtonId = previewButtonId,
            previewIdleOpacity = previewIdleOpacity,
        )
    }

    /** Swipe-trigger state: tracks which buttons are currently pressed (buttonId -> child View) */
    private val activeSwipeButtons = HashMap<String, View>()

    /** Set of button IDs that have swipeTrigger enabled */
    private var swipeTriggerIds: Set<String> = emptySet()

    // MARK: - Dispatcher wiring

    fun setTouchpadCaptureMode(enabled: Boolean) {
        if (enabled == hasPointerCapture()) return
        if (enabled) {
            if (!isFocused) requestFocus()
            requestPointerCapture()
        } else {
            releasePointerCapture()
        }
    }

    var oldButtonState = 0

    override fun onCapturedPointerEvent(event: MotionEvent): Boolean {
        if (onExternalMouseEvent?.invoke(event) == true) return true

        // ── Mouse mode via pointer capture ──
        // NOTE: Mousepad now uses touch events via setupMousepadView() instead of
        // pointer capture.  This pointer capture path is used for touchpad input
        // (physical controller touchpad emulation) only.
        //
        // We keep hasMousepad check here so that external code can still check
        // the property, but mouse events no longer flow through this method.
        if (hasMousepad) {
            // Mousepad does not use pointer capture anymore — route captured
            // events through MouseInputDispatcher for legacy support.
            val result = MouseInputDispatcher.dispatch(
                actionMasked = event.actionMasked,
                pointerCount = event.pointerCount,
                event = event,
                prevState = mouseModeState,
                doubleTapDrag = false,
                keepLeftDown = true,
                sensitivity = 1.0f,
            )
            mouseModeState = result.newState
            onCapturedMouseReport?.invoke(
                result.dx, result.dy, result.wheelV, result.wheelH,
                result.buttonDown, result.buttonUp,
                1.0f, event
            )
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
            ) {
                _touchpadClick = false
            }
            return true
        }

        val newButtonState = event.buttonState
        val clickResult = TouchpadClickDetector.detect(oldButtonState, newButtonState)

        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL) {
            _touchpadClick = false
            slot0Active = false
            slot0X = 0f
            slot0Y = 0f
            slot1Active = false
            slot1X = 0f
            slot1Y = 0f
        } else {
            _slotState = OldSlotState(slot0Active = slot0Active, slot0X = slot0X, slot0Y = slot0Y,
                    slot1Active = slot1Active, slot1X = slot1X, slot1Y = slot1Y)

            val raw = event.toRawEvent()
            val result = dispatcher.dispatchInteraction(
                raw, currentButtons, emptyMap(),
                emptySet(), _slotState, oldButtonState,
                cellW, cellH, false,
            )

            _slotState = result.newSlotState
            oldButtonState = newButtonState

            slot0Active = result.newSlotState.slot0Active
            slot0X = result.newSlotState.slot0X
            slot0Y = result.newSlotState.slot0Y
            slot1Active = result.newSlotState.slot1Active
            slot1X = result.newSlotState.slot1X
            slot1Y = result.newSlotState.slot1Y

            _touchpadClick = newButtonState and MotionEvent.BUTTON_PRIMARY != 0
        }

        listener?.onTouchpadEvent(
            if (slot0Active) slot0X else (if (slot1Active) slot1X else 0.5f),
            if (slot0Active) slot0Y else (if (slot1Active) slot1Y else 0.5f),
            listOf(floatArrayOf(0f, slot0X, slot0Y, if (slot0Active) 1f else 0f),
                   floatArrayOf(1f, slot1X, slot1Y, if (slot1Active) 1f else 0f)),
            slot0Active || slot1Active, _touchpadClick
        )
        return true
    }

    private var slot0Pid = -1
    private var slot1Pid = -1

    private fun pointerIdInSlot(pid: Int, slot: Int): Boolean =
        when (slot) {
            0 -> pid == slot0Pid
            1 -> pid == slot1Pid
            else -> false
        }

    private var slot0X = 0f
    private var slot0Y = 0f
    private var slot0Active = false
    private var slot1X = 0f
    private var slot1Y = 0f
    private var slot1Active = false

    // ── Mouse mode state ──
    private var mouseModeState = MouseInputDispatcher.State()
    private var _touchpadClick = false

    /** True when the current layout includes a mousepad control (id starts with "mousepad"). */
    val hasMousepad: Boolean
        get() = currentButtons.any { it.id.startsWith("mousepad") }
            || (0 until childCount).any { (getChildAt(it).tag as? String)?.startsWith("mousepad") == true }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (isEditMode) {
            // In edit mode, bypass all children and route directly to onTouchEvent
            // so the parent can handle dragging/resizing, instead of children consuming them.
            return onTouchEvent(event)
        }
        if (!isEditMode) {
            if (swipeTriggerIds.isNotEmpty()) {
                return handleSwipeTriggerTouch(event)
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pointerDown(event, 0)
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    pointerDown(event, event.actionIndex)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (touchSession.touchpadTarget != null) {
                        dispatchFilteredToTouchpad(touchSession.touchpadTarget!!, event)
                    }
                    if (touchSession.mousepadTarget != null) {
                        dispatchFilteredToTouchpad(touchSession.mousepadTarget!!, event, pointerIds = touchSession.mousepadPointerIds)
                    }
                    for ((pid, children) in touchSession.touchTargets) {
                        val idx = event.findPointerIndex(pid)
                        if (idx >= 0) {
                            for (child in children) {
                                dispatchToChild(child, event, MotionEvent.ACTION_MOVE, idx)
                            }
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (touchSession.touchpadTarget != null) {
                        val idx = event.actionIndex
                        val liftedPid = event.getPointerId(idx)
                        if (liftedPid in touchSession.touchpadPointerIds) {
                            dispatchFilteredToTouchpad(touchSession.touchpadTarget!!, event, listOf(idx))
                        }
                    }
                    if (touchSession.mousepadTarget != null) {
                        val idx = event.actionIndex
                        val liftedPid = event.getPointerId(idx)
                        if (liftedPid in touchSession.mousepadPointerIds) {
                            dispatchFilteredToTouchpad(touchSession.mousepadTarget!!, event, listOf(idx), touchSession.mousepadPointerIds)
                        }
                    }
                    pointerUp(event, event.actionIndex)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (touchSession.touchpadTarget != null) {
                        dispatchFilteredToTouchpad(touchSession.touchpadTarget!!, event)
                        touchSession.touchpadTarget = null
                    }
                    touchSession.touchpadPointerIds.clear()
                    if (touchSession.mousepadTarget != null) {
                        dispatchFilteredToTouchpad(touchSession.mousepadTarget!!, event, pointerIds = touchSession.mousepadPointerIds)
                        touchSession.mousepadTarget = null
                    }
                    touchSession.mousepadPointerIds.clear()
                    for ((_, children) in touchSession.touchTargets) {
                        for (child in children) {
                            dispatchToChild(child, event, MotionEvent.ACTION_UP, 0)
                        }
                    }
                    resetForceFollowFinger()
                    touchSession.touchTargets.clear()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (touchSession.touchpadTarget != null) {
                        dispatchFilteredToTouchpad(touchSession.touchpadTarget!!, event)
                        touchSession.touchpadTarget = null
                    }
                    touchSession.touchpadPointerIds.clear()
                    if (touchSession.mousepadTarget != null) {
                        dispatchFilteredToTouchpad(touchSession.mousepadTarget!!, event, pointerIds = touchSession.mousepadPointerIds)
                        touchSession.mousepadTarget = null
                    }
                    touchSession.mousepadPointerIds.clear()
                    for ((_, children) in touchSession.touchTargets) {
                        for (child in children) {
                            val ev = MotionEvent.obtain(
                                event.downTime, event.eventTime,
                                MotionEvent.ACTION_CANCEL, 0f, 0f, 0
                            )
                            child.dispatchTouchEvent(ev)
                            ev.recycle()
                        }
                    }
                    resetForceFollowFinger()
                    touchSession.touchTargets.clear()
                    return true
                }
            }
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    /** Cancels any in-progress touch so child buttons release their pressed state.
     *  Used when the gamepad is detached from one window and moved to another. */
    fun cancelAllTouches() {
        val now = android.os.SystemClock.uptimeMillis()
        val ev = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        dispatchTouchEvent(ev)
        ev.recycle()
    }

    // ── Swipe-trigger touch handling ─────────────────────────
    //
    // Phase 3: Delegates swipe press/release logic to SwipeTriggerStrategy
    // via dispatcher.dispatchInteraction().
    //
    // Each swipe-triggered button independently checks ALL pointers.
    // If ANY pointer is within a button's bounds → pressed.
    // If NO pointer is within bounds → released.
    // This allows multiple swipe buttons to be pressed simultaneously.

    private fun getChildBounds(): Map<String, android.graphics.Rect> {
        val map = mutableMapOf<String, android.graphics.Rect>()
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.isVisible) {
                val id = getButtonId(c) ?: continue
                val pos = buttonsById[id]
                if (pos != null) {
                    val vb = visualBounds(pos)
                    // Match the visible position of a slid/latched linear trigger.
                    val gx = vb[0] * cellW + c.translationX
                    val gy = vb[1] * cellH + c.translationY
                    val gw = vb[2] * cellW
                    val gh = vb[3] * cellH
                    map[id] = android.graphics.Rect(gx.toInt(), gy.toInt(), (gx + gw).toInt(), (gy + gh).toInt())
                } else {
                    map[id] = android.graphics.Rect(c.left, c.top, c.right, c.bottom)
                }
            }
        }
        return map
    }

    private fun runSwipeEvaluation(event: MotionEvent): InteractionResult {
        _dispatcherLastButtonState = event.buttonState
        val raw = event.toRawEvent()
        return dispatcher.dispatchInteraction(
            raw, currentButtons, getChildBounds(),
            activeSwipeButtons.keys.toSet(), _slotState, _dispatcherLastButtonState,
            cellW, cellH, true,
        )
    }

    private fun applySwipeResult(result: InteractionResult, event: MotionEvent, excludePid: Int? = null) {
        _swipeActive = result.newSwipeActive
        _slotState = result.newSlotState
        _dispatcherLastButtonState = result.newLastButtonState

        for (cid in result.releasedIds) {
            val child = activeSwipeButtons[cid] ?: continue
            dispatchToChild(child, event, MotionEvent.ACTION_UP, 0)
            activeSwipeButtons.remove(cid)
        }

        for (cid in result.pressedIds) {
            if (cid !in activeSwipeButtons) {
                val child = findViewById(cid) ?: continue
                var ptrIdx = 0
                for (i in 0 until event.pointerCount) {
                    val pid = event.getPointerId(i)
                    if (pid == excludePid) continue
                    val ex = event.getX(i)
                    val ey = event.getY(i)
                    if (child.left <= ex && ex <= child.right && child.top <= ey && ey <= child.bottom) {
                        ptrIdx = i
                        break
                    }
                }
                dispatchToChild(child, event, MotionEvent.ACTION_DOWN, ptrIdx)
                activeSwipeButtons[cid] = child
            }
        }
    }

    private fun handleSwipeTriggerTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x
                val y = event.y
                val pid = event.getPointerId(0)
                val allChildren = findAllChildrenAt(x, y)
                val children = filterOverlapChildren(allChildren)
                // Settings button is always the topmost control: a tap on it only opens settings.
                val settingsChild = children.firstOrNull { getButtonId(it) == SETTINGS_BUTTON_ID }
                if (settingsChild != null) {
                    touchSession.touchTargets[pid] = mutableListOf(settingsChild)
                    dispatchToChild(settingsChild, event, MotionEvent.ACTION_DOWN, 0)
                    return true
                }
                val nonJoystickChildren = children.filter { it !is JoystickView && it !is DpadPadView && it !is CustomKeypadView }
                if (nonJoystickChildren.isEmpty()) {
                    if (tryFollowAreaTrigger(x, y, pid, event, 0)) return true
                } else {
                    if (tryFollowAreaOverlapTrigger(x, y, pid, event, 0)) return true
                }
                val regularChildren = children.filter { getButtonId(it) !in swipeTriggerIds }
                if (regularChildren.isNotEmpty()) {
                    touchSession.touchTargets[pid] = regularChildren.toMutableList()
                    for (child in regularChildren) {
                        dispatchToChild(child, event, MotionEvent.ACTION_DOWN, 0)
                    }
                }
                val result = runSwipeEvaluation(event)
                applySwipeResult(result, event)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                val x = event.getX(idx)
                val y = event.getY(idx)
                val allChildren = findAllChildrenAt(x, y)
                val children = filterOverlapChildren(allChildren)
                val settingsChild = children.firstOrNull { getButtonId(it) == SETTINGS_BUTTON_ID }
                if (settingsChild != null) {
                    touchSession.touchTargets[pid] = mutableListOf(settingsChild)
                    dispatchToChild(settingsChild, event, MotionEvent.ACTION_DOWN, idx)
                    return true
                }
                val nonJoystickChildren = children.filter { it !is JoystickView && it !is DpadPadView && it !is CustomKeypadView }
                if (nonJoystickChildren.isEmpty()) {
                    if (tryFollowAreaTrigger(x, y, pid, event, idx)) return true
                } else {
                    if (tryFollowAreaOverlapTrigger(x, y, pid, event, idx)) return true
                }
                val regularChildren = children.filter { getButtonId(it) !in swipeTriggerIds }
                if (regularChildren.isNotEmpty()) {
                    touchSession.touchTargets[pid] = regularChildren.toMutableList()
                    for (child in regularChildren) {
                        dispatchToChild(child, event, MotionEvent.ACTION_DOWN, idx)
                    }
                }
                val result = runSwipeEvaluation(event)
                applySwipeResult(result, event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                for ((pid, children) in touchSession.touchTargets) {
                    val idx = event.findPointerIndex(pid)
                    if (idx >= 0) {
                        for (child in children) {
                            dispatchToChild(child, event, MotionEvent.ACTION_MOVE, idx)
                        }
                    }
                }
                val result = runSwipeEvaluation(event)
                applySwipeResult(result, event)
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                val children = touchSession.touchTargets.remove(pid)
                if (children != null) {
                    for (child in children) {
                        dispatchToChild(child, event, MotionEvent.ACTION_UP, idx)
                        when (child) {
                            is JoystickView -> child.forceFollowFinger = false
                            is DpadPadView -> child.forceFollowFinger = false
                            is CustomKeypadView -> child.forceFollowFinger = false
                        }
                    }
                }
                // Build a filtered RawTouchEvent without the lifted pointer
                val raw = event.toRawEvent()
                val filteredPointers = raw.pointers.filter { it.id != pid }
                val filteredRaw = raw.copy(pointers = filteredPointers)
                val result = dispatcher.dispatchInteraction(
                    filteredRaw, currentButtons, getChildBounds(),
                    activeSwipeButtons.keys.toSet(), _slotState, _dispatcherLastButtonState,
                    cellW, cellH, true,
                )
                applySwipeResult(result, event, excludePid = pid)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val terminalAction = if (event.actionMasked == MotionEvent.ACTION_UP) {
                    MotionEvent.ACTION_UP
                } else {
                    MotionEvent.ACTION_CANCEL
                }
                for ((_, children) in touchSession.touchTargets) {
                    for (child in children) {
                        val ev = MotionEvent.obtain(
                            event.downTime, event.eventTime,
                            terminalAction, 0f, 0f, 0
                        )
                        child.dispatchTouchEvent(ev)
                        ev.recycle()
                    }
                }
                touchSession.touchTargets.clear()
                resetForceFollowFinger()
                // Release all active swipe buttons
                for ((_, child) in activeSwipeButtons) {
                    val ev = MotionEvent.obtain(
                        event.downTime, event.eventTime,
                        MotionEvent.ACTION_CANCEL, 0f, 0f, 0
                    )
                    child.dispatchTouchEvent(ev)
                    ev.recycle()
                }
                activeSwipeButtons.clear()
                return true
            }
        }
        return true
    }

    /** Find a child View by button id. */
    private fun findViewById(id: String): View? {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (getButtonId(child) == id) return child
        }
        return null
    }

    private val touchSession = TouchSession()

    // ── Normal multi-touch dispatch (no swipe trigger) ───────

    private fun pointerDown(event: MotionEvent, idx: Int) {
        val pid = event.getPointerId(idx)
        val x = event.getX(idx)
        val y = event.getY(idx)
        val allChildren = findAllChildrenAt(x, y)
        val children = filterOverlapChildren(allChildren)
        val nonFollowAreaChildren = children.filter { it !is JoystickView && it !is DpadPadView && it !is CustomKeypadView }

        // Settings button is always the topmost control: a tap on it only opens settings.
        val settingsChild = children.firstOrNull { getButtonId(it) == SETTINGS_BUTTON_ID }
        if (settingsChild != null) {
            touchSession.touchTargets[pid] = mutableListOf(settingsChild)
            dispatchToChild(settingsChild, event, MotionEvent.ACTION_DOWN, idx)
            return
        }

        if (nonFollowAreaChildren.isEmpty()) {
            if (tryFollowAreaTrigger(x, y, pid, event, idx)) return
            if (children.isEmpty()) return
        } else {
            // Try follow-area trigger for controls that have it enabled, before falling through
            // to normal touch dispatch (which would make forceFollowFinger=false and miss the effect).
            if (tryFollowAreaTrigger(x, y, pid, event, idx)) return
            if (tryFollowAreaOverlapTrigger(x, y, pid, event, idx)) return
        }

        val tp = children.firstOrNull { getButtonId(it) == "touchpad" }
        if (tp != null) {
            touchSession.touchpadTarget = tp
            touchSession.touchpadPointerIds.add(pid)
            dispatchFilteredToTouchpad(tp, event)
            val otherChildren = children.filter { it != tp }
            if (otherChildren.isNotEmpty()) {
                touchSession.touchTargets[pid] = otherChildren.toMutableList()
                for (child in otherChildren) {
                    dispatchToChild(child, event, MotionEvent.ACTION_DOWN, idx)
                }
            }
            return
        }

        val mp = children.firstOrNull { getButtonId(it)?.startsWith("mousepad") == true }
        if (mp != null) {
            // Mousepad needs full multi-touch events so two-finger gestures
            // (scroll / right-click) work. Route it like the touchpad via the
            // pointer-preserving dispatcher instead of the single-pointer one.
            touchSession.mousepadTarget = mp
            touchSession.mousepadPointerIds.add(pid)
            dispatchFilteredToTouchpad(mp, event, pointerIds = touchSession.mousepadPointerIds)
            val otherChildren = children.filter { it != mp }
            if (otherChildren.isNotEmpty()) {
                touchSession.touchTargets[pid] = otherChildren.toMutableList()
                for (child in otherChildren) {
                    dispatchToChild(child, event, MotionEvent.ACTION_DOWN, idx)
                }
            }
            return
        }
        touchSession.touchTargets[pid] = children.toMutableList()
        for (child in children) {
            dispatchToChild(child, event, MotionEvent.ACTION_DOWN, idx)
        }
    }

    private fun pointerUp(event: MotionEvent, idx: Int) {
        val pid = event.getPointerId(idx)
        val children = touchSession.touchTargets.remove(pid)
        if (children != null) {
            for (child in children) {
                dispatchToChild(child, event, MotionEvent.ACTION_UP, idx)
                when (child) {
                    is JoystickView -> child.forceFollowFinger = false
                    is DpadPadView -> child.forceFollowFinger = false
                    is CustomKeypadView -> child.forceFollowFinger = false
                }
            }
        }
        touchSession.touchpadPointerIds.remove(pid)
        if (touchSession.touchpadPointerIds.isEmpty()) {
            touchSession.touchpadTarget = null
        }
        touchSession.mousepadPointerIds.remove(pid)
        if (touchSession.mousepadPointerIds.isEmpty()) {
            touchSession.mousepadTarget = null
        }
    }

    /** Deliver only touchpad-originated pointers to the touchpad child.
     *  When [indices] is given, only those pointer indices are included;
     *  otherwise all pointers whose ID is in [touchSession.touchpadPointerIds] are included. */
    private fun dispatchFilteredToTouchpad(
        child: View,
        event: MotionEvent,
        indices: List<Int>? = null,
        pointerIds: Set<Int> = touchSession.touchpadPointerIds,
    ) {
        GamepadTouchDispatchUtils.dispatchFilteredToTouchpad(child, event, pointerIds, indices)
    }

    private fun dispatchToChild(child: View, event: MotionEvent, action: Int, pointerIdx: Int) {
        GamepadTouchDispatchUtils.dispatchToChild(child, event, action, pointerIdx)
    }

    interface GamepadLayoutListener {
        fun onButtonSelected(buttonId: String?)
        fun onEditModeChanged(isEditMode: Boolean)

        /**
         * 编辑模式下轻点重叠控件：请求用户澄清选择。
         *
         * @param candidateIds 命中的控件 id，自顶向下（第一个为视觉最上层）
         * @param x 按下点 x（GamepadLayout 坐标系，px）
         * @param y 按下点 y（GamepadLayout 坐标系，px）
         */
        fun onOverlapSelectionRequest(candidateIds: List<String>, x: Float, y: Float) {}
        fun onTouchpadEvent(
            x: Float, y: Float,
            touches: List<FloatArray>,
            touchpadTouch: Boolean, touchpadClick: Boolean
        )
    }

    /** Real mouse events are routed before the legacy controller touchpad decoder. */
    internal var onExternalMouseEvent: ((MotionEvent) -> Boolean)? = null
    internal var onExternalMouseCaptureChanged: ((Boolean) -> Unit)? = null

    override fun onPointerCaptureChange(hasCapture: Boolean) {
        super.onPointerCaptureChange(hasCapture)
        onExternalMouseCaptureChanged?.invoke(hasCapture)
    }

    /** Callback for legacy mouse-mode: convert a MouseResult into a Bluetooth HID report. */
    var onCapturedMouseReport: ((
        dx: Short, dy: Short,
        wheelV: Short, wheelH: Short,
        buttonDown: Byte, buttonUp: Byte,
        sensitivity: Float, event: MotionEvent
    ) -> ByteArray)? = null

    var onCapturedTouchpadEvent: ((normalizedX: Float, normalizedY: Float,
        touches: List<FloatArray>, touchpadTouch: Boolean, touchpadClick: Boolean) -> Unit)? = null

    /**
     * 捕获当前布局画面，供 [playPresetSwitchWipe] 做切换动画。
     * 视图尚未完成布局时返回 null（此时直接切换，不播放动画）。
     */
    fun capturePresetSwitchSnapshot(): Bitmap? {
        if (width <= 0 || height <= 0) return null
        return createBitmap(width, height).also {
            draw(Canvas(it))
        }
    }

    /**
     * 切换布局的过渡：旧布局从右向左擦除，逐渐露出已经加载的新布局。
     * 时长与缓动复用设置页动画的统一参数（[CATEGORY_SWITCH_DURATION] + [easeOutQuint]）。
     */
    fun playPresetSwitchWipe(snapshot: Bitmap?) {
        if (snapshot == null || width <= 0 || height <= 0) {
            snapshot?.recycle()
            return
        }
        switchAnimator?.cancel()
        switchSnapshot?.recycle()
        switchSnapshot = snapshot
        switchProgress = 0f
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = CATEGORY_SWITCH_DURATION
            interpolator = easeOutQuint()
            addUpdateListener {
                switchProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (switchAnimator !== animation) return
                    switchAnimator = null
                    switchSnapshot?.recycle()
                    switchSnapshot = null
                    switchProgress = 1f
                    invalidate()
                }
            })
        }
        switchAnimator = animator
        animator.start()
        invalidate()
    }

    /** 在已绘制的新布局上覆盖旧布局快照，裁剪边界随进度从右向左移动。 */
    private fun drawPresetSwitchWipe(canvas: Canvas) {
        val snapshot = switchSnapshot ?: return
        if (switchProgress >= 1f) return
        canvas.withClip(0f, 0f, width * (1f - switchProgress), height.toFloat()) {
            drawBitmap(snapshot, 0f, 0f, null)
        }
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        drawPresetSwitchWipe(canvas)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(visualRefreshRunnable)
        visualRefreshScheduled = false
        flushVisualRefresh()
        val animator = switchAnimator
        switchAnimator = null
        animator?.cancel()
        switchSnapshot?.recycle()
        switchSnapshot = null
        super.onDetachedFromWindow()
    }

    fun loadPreset(preset: LayoutPreset) {
        currentUseGrid = preset.useGrid
        currentGridDensity = preset.gridDensity.coerceIn(MIN_GRID_DENSITY, MAX_GRID_DENSITY)
        // 自由模式以视图像素宽度为列数：1 单位 = 1 px，彻底取消网格吸附。
        // 首次载入时视图可能还没有宽度，先按 120 列暂存，等 onLayout 再换算。
        val hasWidth = width > 0
        gridCols = if (currentUseGrid) currentGridDensity else if (hasWidth) width else GRID_COLS
        pendingFreeGridInit = !currentUseGrid && !hasWidth
        gamepadRenderer.gridCols = gridCols
        gridScaleBaseline = null

        // 持久化的 x/y/width/height 使用旧版 120 列坐标系；载入时换算到当前内部网格。
        val scale = gridCols.toFloat() / GRID_COLS
        pendingFreeGeometry = preset.buttons.any { it.hasFreeGeometry() }

        currentButtons = preset.buttons.map {
            if (it.id == "centerArea") it.copy(id = "touchpad", linearTriggerEnabled = false, slideDirection = com.zyz4.gkme.model.SlideDirection.DOWN) else it
        }.let { list ->
            val scaled = list.map { scaleGeometry(it, scale) }
            if (scaled.none { it.id == SETTINGS_BUTTON_ID }) {
                val side = (6 * scale).roundToInt().coerceAtLeast(1)
                scaled + ButtonPosition(
                    id = SETTINGS_BUTTON_ID,
                    x = ((GRID_COLS - 6) / 2 * scale).roundToInt(),
                    y = 0,
                    width = side,
                    height = side,
                    lockAspect = true,
                )
            } else {
                scaled
            }
        }.map {
            if (it.id == SETTINGS_BUTTON_ID) sanitizeSettingsButton(it, clampVertical = false) else it
        }.map { normalizeTouchpadArea(it) }
        currentGyroOrientation = preset.gyroOrientation
        currentGyroActivateMode = preset.gyroActivateMode
        currentGyroMode = preset.gyroMode
        currentGyroModeSensitivity = preset.gyroModeSensitivity
        currentGyroDeadZone = preset.gyroDeadZone
        currentGyroReverseDeadZone = preset.gyroReverseDeadZone
        currentGyroStickCurve = preset.gyroStickCurve
        currentPhysicalInputMappings = preset.physicalInputMappings
        currentLeftStickSettings = preset.leftStickSettings
        currentRightStickSettings = preset.rightStickSettings
        currentTouchpadSettings = preset.touchpadSettings
        currentVolumeUpBits = preset.volumeUpBits
        currentVolumeDownBits = preset.volumeDownBits
        currentVolumeUpComboTiming = preset.volumeUpComboTiming
        currentVolumeUpComboIntervalMs = preset.volumeUpComboIntervalMs
        currentVolumeDownComboTiming = preset.volumeDownComboTiming
        currentVolumeDownComboIntervalMs = preset.volumeDownComboIntervalMs
        hasChanges = false
        refreshSwipeTriggers()
        bringSettingsToFront()
        requestLayout()
    }

    /**
     * 只同步体感相关字段，不重建控件树。拖动灵敏度/死区/曲线滑杆时每帧都会调用，
     * 走 [loadPreset] 会重复测量并重建所有子控件，造成明显卡顿。
     */
    fun applyGyroSettings(preset: com.zyz4.gkme.model.LayoutPreset) {
        currentGyroOrientation = preset.gyroOrientation
        currentGyroActivateMode = preset.gyroActivateMode
        currentGyroMode = preset.gyroMode
        currentGyroModeSensitivity = preset.gyroModeSensitivity
        currentGyroDeadZone = preset.gyroDeadZone
        currentGyroReverseDeadZone = preset.gyroReverseDeadZone
        currentGyroStickCurve = preset.gyroStickCurve
    }

    /** 将旧版 120 列坐标换算到当前内部网格。 */
    private fun scaleGeometry(pos: ButtonPosition, scale: Float): ButtonPosition {
        if (scale == 1f) return pos
        fun s(value: Int, min: Int = 0): Int =
            (value * scale).roundToInt().coerceAtLeast(min)
        return pos.copy(
            x = s(pos.x),
            y = s(pos.y),
            width = s(pos.width, 1),
            height = s(pos.height, 1),
            followAreaX = s(pos.followAreaX),
            followAreaY = s(pos.followAreaY),
            followAreaW = s(pos.followAreaW),
            followAreaH = s(pos.followAreaH),
            travelDistance = s(pos.travelDistance, 1),
        )
    }

    /** 用当前屏幕尺寸把内部网格坐标换算成持久化的百分比几何。 */
    private fun withFreeGeometry(pos: ButtonPosition): ButtonPosition {
        val wPx = width.toFloat()
        val hPx = height.toFloat()
        val cell = if (gridCols > 0) wPx / gridCols else 0f
        if (wPx <= 0f || hPx <= 0f || cell <= 0f) {
            // 尚未布局：退化为按网格比例保存，保证不丢数据。
            val pct = 100f / gridCols
            return pos.copy(
                freeX = pos.x * pct,
                freeY = pos.y * pct,
                freeWidth = pos.width * pct,
                freeHeight = pos.height * pct,
                freeFollowAreaX = pos.followAreaX * pct,
                freeFollowAreaY = pos.followAreaY * pct,
                freeFollowAreaW = pos.followAreaW * pct,
                freeFollowAreaH = pos.followAreaH * pct,
                freeTravelDistance = pos.travelDistance * pct,
            )
        }
        val longSide = maxOf(wPx, hPx)
        return pos.copy(
            freeX = pos.x * cell / wPx * 100f,
            freeY = pos.y * cell / hPx * 100f,
            freeWidth = pos.width * cell / longSide * 100f,
            freeHeight = pos.height * cell / longSide * 100f,
            freeFollowAreaX = pos.followAreaX * cell / wPx * 100f,
            freeFollowAreaY = pos.followAreaY * cell / hPx * 100f,
            freeFollowAreaW = pos.followAreaW * cell / longSide * 100f,
            freeFollowAreaH = pos.followAreaH * cell / longSide * 100f,
            freeTravelDistance = pos.travelDistance * cell / longSide * 100f,
        )
    }

    /** 首次布局后用真实尺寸把百分比几何还原成内部网格坐标。 */
    private fun restoreFreeGeometry() {
        val wPx = width.toFloat()
        val hPx = height.toFloat()
        if (wPx <= 0f || hPx <= 0f || gridCols <= 0) return
        val cell = wPx / gridCols
        if (cell <= 0f) return
        val longSide = maxOf(wPx, hPx)
        fun toGrid(percent: Float, base: Float): Int =
            (percent / 100f * base / cell).roundToInt()
        currentButtons = currentButtons.map { b ->
            if (!b.hasFreeGeometry()) return@map b
            b.copy(
                x = b.freeX?.let { toGrid(it, wPx) } ?: b.x,
                y = b.freeY?.let { toGrid(it, hPx) } ?: b.y,
                width = b.freeWidth?.let { toGrid(it, longSide).coerceAtLeast(1) } ?: b.width,
                height = b.freeHeight?.let { toGrid(it, longSide).coerceAtLeast(1) } ?: b.height,
                followAreaX = b.freeFollowAreaX?.let { toGrid(it, wPx) } ?: b.followAreaX,
                followAreaY = b.freeFollowAreaY?.let { toGrid(it, hPx) } ?: b.followAreaY,
                followAreaW = b.freeFollowAreaW?.let { toGrid(it, longSide).coerceAtLeast(0) } ?: b.followAreaW,
                followAreaH = b.freeFollowAreaH?.let { toGrid(it, longSide).coerceAtLeast(0) } ?: b.followAreaH,
                travelDistance = b.freeTravelDistance?.let { toGrid(it, longSide).coerceAtLeast(1) } ?: b.travelDistance,
                // 百分比字段已还原为内部网格坐标，清空避免后续保存时误用旧值。
                freeX = null,
                freeY = null,
                freeWidth = null,
                freeHeight = null,
                freeFollowAreaX = null,
                freeFollowAreaY = null,
                freeFollowAreaW = null,
                freeFollowAreaH = null,
                freeTravelDistance = null,
            )
        }.map { if (it.id == SETTINGS_BUTTON_ID) sanitizeSettingsButton(it) else it }
            .map { normalizeTouchpadArea(it) }
    }

    private fun ButtonPosition.hasFreeGeometry(): Boolean =
        freeX != null || freeY != null || freeWidth != null || freeHeight != null ||
            freeFollowAreaX != null || freeFollowAreaY != null ||
            freeFollowAreaW != null || freeFollowAreaH != null || freeTravelDistance != null

    /** 清空百分比字段，只保留内部网格坐标（拖动基准快照使用）。 */
    private fun ButtonPosition.withoutFreeGeometry(): ButtonPosition =
        if (!hasFreeGeometry()) this else copy(
            freeX = null,
            freeY = null,
            freeWidth = null,
            freeHeight = null,
            freeFollowAreaX = null,
            freeFollowAreaY = null,
            freeFollowAreaW = null,
            freeFollowAreaH = null,
            freeTravelDistance = null,
        )

    /** Settings button: no rotation, swipe trigger always off, overlap trigger always on, fully visible on screen. */
    private fun sanitizeSettingsButton(pos: ButtonPosition, clampVertical: Boolean = true): ButtonPosition {
        var p = pos.copy(rotation = 0, swipeTrigger = false, overlapTrigger = true, lockAspect = true,
            idleOpacity = 100, activeOpacity = 100,
            linearTriggerEnabled = false, slideDirection = com.zyz4.gkme.model.SlideDirection.DOWN)
        val maxCol = (gridCols - p.width).coerceAtLeast(0)
        // 行数依赖实际像素高度，首次 onLayout 之前尚不可信，此时只钳制横向。
        val maxRow = if (clampVertical) (gridRows - p.height).coerceAtLeast(0) else Int.MAX_VALUE
        p = p.copy(
            x = p.x.coerceIn(0, maxCol),
            y = p.y.coerceIn(0, maxRow)
        )
        return p
    }

    private fun onScreenGridSize(pos: ButtonPosition): Pair<Int, Int> {
        return GamepadLayoutGeometry.onScreenGridSize(pos)
    }

    private fun touchpadContainedByArea(pos: ButtonPosition): Boolean {
        return GamepadLayoutGeometry.touchpadContainedByArea(pos)
    }

    private fun normalizeTouchpadArea(pos: ButtonPosition): ButtonPosition {
        return GamepadTouchpadUtils.normalizeTouchpadArea(pos)
    }

    private fun shrinkTouchpadToArea(pos: ButtonPosition): ButtonPosition {
        return GamepadTouchpadUtils.shrinkTouchpadToArea(pos)
    }

    /** Brings the settings button to the very top of the child stack so it is always the topmost control. */
    fun bringSettingsToFront() {
        for (i in childCount - 1 downTo 0) {
            val child = getChildAt(i)
            if (getButtonId(child) == SETTINGS_BUTTON_ID) {
                bringChildToFront(child)
                // Sibling Material buttons are drawn by Z (2dp elevation, plus 4dp while pressed),
                // not by child order, so bringChildToFront alone is not enough: raise the settings
                // button's Z above every sibling so it is never visually covered.
                var maxSiblingZ = 0f
                for (j in 0 until childCount) {
                    val other = getChildAt(j)
                    if (other !== child) maxSiblingZ = maxOf(maxSiblingZ, other.z)
                }
                child.translationZ = maxSiblingZ + 8f * density
                return
            }
        }
    }

    fun setFollowAreaAppearance(color: Int, strokeWidth: Int) {
        gamepadRenderer.setFollowAreaAppearance(color, strokeWidth.toFloat())
        invalidate()
    }

    fun setTouchpadAreaAppearance(color: Int, strokeWidth: Int) {
        gamepadRenderer.setTouchpadAreaAppearance(color, strokeWidth.toFloat())
        invalidate()
    }

    fun setDpadPadTriggerAreaAppearance(color: Int, strokeWidth: Int) {
        gamepadRenderer.setDpadPadTriggerAreaAppearance(color, strokeWidth.toFloat())
        invalidate()
    }

    fun setLinearTriggerBoxAppearance(color: Int, strokeWidth: Int) {
        gamepadRenderer.setLinearTriggerBoxAppearance(color, strokeWidth.toFloat())
        invalidate()
    }

    fun applyAppearance(settings: AppSettings) {
        val old = appearanceSettings
        val structureKey = appearanceStructureOf(settings)
        if (old == null || appearanceStructureKey != structureKey) {
            AppearanceApplier.applyToGamepadLayout(this, settings)
        } else {
            AppearanceApplier.applyAppearanceDiff(this, old, settings)
        }
        appearanceSettings = settings
        appearanceStructureKey = structureKey
    }

    /** 只刷新 LED 绑定的颜色，用于拟真动画的 60 Hz 重绘。 */
    fun applyLedColorFrame(settings: AppSettings, ledColor: Int) {
        AppearanceApplier.applyLedColorFrame(this, settings, ledColor)
    }

    /** 丢弃增量渲染缓存，下一次 applyAppearance 会完整重建。 */
    fun resetAppearanceCache() {
        appearanceSettings = null
        appearanceStructureKey = null
    }

    fun getPreset(): LayoutPreset {
        // 对外持久化时把内部网格换算回旧版 120 列坐标，并附加百分比几何以保留高密度精度。
        val scale = GRID_COLS.toFloat() / gridCols
        val persistedButtons = currentButtons.map { b ->
            val free = withFreeGeometry(b)
            fun s(value: Int, min: Int = 0): Int = (value * scale).roundToInt().coerceAtLeast(min)
            free.copy(
                x = s(free.x),
                y = s(free.y),
                width = s(free.width, 1),
                height = s(free.height, 1),
                followAreaX = s(free.followAreaX),
                followAreaY = s(free.followAreaY),
                followAreaW = s(free.followAreaW),
                followAreaH = s(free.followAreaH),
                travelDistance = s(free.travelDistance, 1),
            )
        }
        return LayoutPreset(
            version = 1,
            buttons = persistedButtons,
            useGrid = currentUseGrid,
            gridDensity = currentGridDensity,
            gyroOrientation = currentGyroOrientation,
            gyroActivateMode = currentGyroActivateMode,
            gyroMode = currentGyroMode,
            gyroModeSensitivity = currentGyroModeSensitivity,
            gyroDeadZone = currentGyroDeadZone,
            gyroReverseDeadZone = currentGyroReverseDeadZone,
            gyroStickCurve = currentGyroStickCurve,
            physicalInputMappings = currentPhysicalInputMappings,
            leftStickSettings = currentLeftStickSettings,
            rightStickSettings = currentRightStickSettings,
            touchpadSettings = currentTouchpadSettings,
            volumeUpBits = currentVolumeUpBits,
            volumeDownBits = currentVolumeDownBits,
            volumeUpComboTiming = currentVolumeUpComboTiming,
            volumeUpComboIntervalMs = currentVolumeUpComboIntervalMs,
            volumeDownComboTiming = currentVolumeDownComboTiming,
            volumeDownComboIntervalMs = currentVolumeDownComboIntervalMs,
        )
    }

    // ── 布局级网格设置 ──────────────────────────────────────

    fun getGridCols(): Int = gridCols

    fun getGridRows(): Int = gridRows

    fun isUsingGrid(): Boolean = currentUseGrid

    fun getGridDensity(): Int = currentGridDensity

    /**
     * 切换网格开关 / 调整密度。内部坐标会按新旧列数比例缩放，
     * 因此控件的屏幕位置和大小保持不变，只是吸附精度改变。
     */
    fun setGridSettings(useGrid: Boolean, density: Int) {
        val newDensity = density.coerceIn(MIN_GRID_DENSITY, MAX_GRID_DENSITY)
        // 关闭网格后内部坐标 = 像素坐标，不再按 240 列取整。
        val newCols = if (useGrid) newDensity else if (width > 0) width else GRID_COLS
        if (useGrid == currentUseGrid && newDensity == currentGridDensity && newCols == gridCols) return

        // 拖动密度滑块时始终以拖动起点为基准换算，避免“缩放→取整”逐步累积偏移。
        val sameMode = useGrid == currentUseGrid
        val baseline = if (sameMode) gridScaleBaseline else null
        val baseCols = if (baseline != null) gridScaleBaselineCols else gridCols
        val scale = newCols.toFloat() / baseCols
        currentButtons = (baseline ?: currentButtons).map { scaleGeometry(it, scale) }
        // 开关切换不是拖动的延续，丢弃基准。
        if (!sameMode) gridScaleBaseline = null
        currentUseGrid = useGrid
        currentGridDensity = newDensity
        gridCols = newCols
        pendingFreeGridInit = !useGrid && width <= 0
        gamepadRenderer.gridCols = newCols
        // 关闭网格时立即隐藏可能正在显示的网格叠加层。
        if (!useGrid) animateGridTo(0f)
        pendingFreeGeometry = false
        hasChanges = true
        refreshSwipeTriggers()
        requestLayout()
        invalidate()
    }

    /** 网格密度拖动开始：记录基准几何，拖动过程中所有密度都以它为缩放基准。 */
    fun beginGridSettingsDrag() {
        gridScaleBaselineCols = gridCols
        gridScaleBaseline = currentButtons.map { it.withoutFreeGeometry() }
    }

    /** 网格密度拖动结束：丢弃基准，之后的调整重新以当前几何为准。 */
    fun endGridSettingsDrag() {
        gridScaleBaseline = null
    }

    /** Replaces the physical-controller remapping of the layout being edited. */
    fun setPhysicalInputMappings(mappings: Map<String, PhysicalInputMapping>) {
        currentPhysicalInputMappings = mappings
        hasChanges = true
    }

    /** Replaces the analog stick shaping of the layout being edited. */
    fun setPhysicalStickSettings(left: PhysicalStickSettings?, right: PhysicalStickSettings?) {
        currentLeftStickSettings = if (left == null || left.isDefault()) null else left
        currentRightStickSettings = if (right == null || right.isDefault()) null else right
        hasChanges = true
    }

    /** Replaces the physical-controller touchpad mapping of the layout being edited. */
    fun setPhysicalTouchpadSettings(settings: PhysicalTouchpadSettings?) {
        currentTouchpadSettings = if (settings == null || settings.isDefault()) null else settings
        hasChanges = true
    }

    /** Replaces the volume-key remapping of the layout being edited. */
    fun setVolumeBits(volumeUp: List<Int>, volumeDown: List<Int>) {
        currentVolumeUpBits = volumeUp
        currentVolumeDownBits = volumeDown
        hasChanges = true
    }

    /** Replaces the volume-key chord timing of the layout being edited. */
    fun setVolumeComboTiming(
        upTiming: ComboTiming,
        upIntervalMs: Int,
        downTiming: ComboTiming,
        downIntervalMs: Int,
    ) {
        currentVolumeUpComboTiming = upTiming
        currentVolumeUpComboIntervalMs = upIntervalMs.coerceIn(
            ComboTiming.MIN_INTERVAL_MS, ComboTiming.MAX_INTERVAL_MS
        )
        currentVolumeDownComboTiming = downTiming
        currentVolumeDownComboIntervalMs = downIntervalMs.coerceIn(
            ComboTiming.MIN_INTERVAL_MS, ComboTiming.MAX_INTERVAL_MS
        )
        hasChanges = true
    }

    fun enterEditMode() {
        gamepadEditGesture.reset()
        marqueeRect = null
        marqueeSelectionIds = emptySet()
        isGroupDragging = false
        editSnapshot = getPreset()
        isEditMode = true
        hasChanges = false
        previewOpacity = false
        previewButtonId = null
        animateGridTo(0f)
        listener?.onEditModeChanged(true)
        invalidate()
        requestLayout()
    }

    fun exitEditMode() {
        gamepadEditGesture.reset()
        marqueeRect = null
        marqueeSelectionIds = emptySet()
        isGroupDragging = false
        isEditMode = false
        blockSelectionForGlobalSettings = false
        selectedButtonId = null
        _selectedButtonIds.clear()
        isAdjustingFollowArea = false
        adjustingFollowAreaId = null
        syncJoystickSelection()
        draggingChild = null
        resizingChild = null
        editSnapshot = null
        previewOpacity = false
        previewButtonId = null
        animateGridTo(0f)
        listener?.onEditModeChanged(false)
        invalidate()
        requestLayout()
    }

    fun enterFollowAreaAdjust(buttonId: String) {
        isAdjustingFollowArea = true
        adjustingFollowAreaId = buttonId
        _editState = _editState.copy(
            isAdjustingFollowArea = true,
            adjustingFollowAreaId = buttonId,
        )
        gamepadEditGesture.isAdjustingFollowArea = true
        gamepadEditGesture.adjustingFollowAreaId = buttonId
        setSelectedButton(buttonId)
        listener?.onButtonSelected(buttonId)
        invalidate()
    }

    fun exitFollowAreaAdjust() {
        isAdjustingFollowArea = false
        adjustingFollowAreaId = null
        _editState = _editState.copy(
            isAdjustingFollowArea = false,
            adjustingFollowAreaId = null,
            followAreaDragStart = null,
        )
        gamepadEditGesture.isAdjustingFollowArea = false
        gamepadEditGesture.adjustingFollowAreaId = null
        invalidate()
    }

    fun isEditModeActive(): Boolean = isEditMode

    fun getRotation(buttonId: String): Int {
        return currentButtons.find { it.id == buttonId }?.rotation ?: 0
    }

    fun getCellSize(): Float = cellW

    fun hasUnsavedChanges(): Boolean = hasChanges

    fun getEditSnapshot(): LayoutPreset? = editSnapshot

    /**
     * 只把布局还原到 [editSnapshot]，不会同步 ViewModel 的 currentPreset。
     * 完整放弃编辑请使用 `MainActivity.discardLayoutEdits()`。
     */
    fun discardToSnapshot() {
        editSnapshot?.let { loadPreset(it) }
        hasChanges = false
        requestLayout()
    }

    fun updateButtonPosition(id: String, updated: ButtonPosition) {
        val idx = currentButtons.indexOfFirst { it.id == id }
        if (idx >= 0) {
            val newPos = if (id == SETTINGS_BUTTON_ID) sanitizeSettingsButton(updated) else normalizeTouchpadArea(updated)
            currentButtons = currentButtons.toMutableList().also {
                it[idx] = newPos
            }
            hasChanges = true
            refreshSwipeTriggers()
            // Reset edit gesture state to prevent stale drag state when position is updated
            // externally. Skipped while adjusting a follow-area so an in-panel seekbar edit
            // doesn't wipe the active adjust session.
            if (!isAdjustingFollowArea) {
                gamepadEditGesture.reset()
            }
            draggingChild = null
            resizingChild = null
            draggingFollowArea = false
            resizingFollowArea = false
            requestLayout()
            invalidate()
        }
    }

    /** Replaces a button position without touching the edit-mode dirty flag or gesture state.
     *  Used by floating mode to move the show/hide button. */
    internal fun setButtonPositionQuiet(id: String, updated: ButtonPosition) {
        val idx = currentButtons.indexOfFirst { it.id == id }
        if (idx < 0) return
        currentButtons = currentButtons.toMutableList().also { it[idx] = updated }
        refreshSwipeTriggers()
        requestLayout()
        invalidate()
    }

    fun addButtonPosition(pos: ButtonPosition) {
        val newPos = if (pos.id == SETTINGS_BUTTON_ID) sanitizeSettingsButton(pos) else pos
        currentButtons = currentButtons.toMutableList().also { it.add(newPos) }
        hasChanges = true
        refreshSwipeTriggers()
        bringSettingsToFront()
        requestLayout()
    }

    fun removeButtonPosition(id: String) {
        if (id == SETTINGS_BUTTON_ID) return
        currentButtons = currentButtons.toMutableList().also { it.removeAll { b -> b.id == id } }
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (getButtonId(child) == id) {
                removeView(child)
                break
            }
        }
        if (selectedButtonId == id) {
            selectedButtonId = null
            syncJoystickSelection()
        } else if (_selectedButtonIds.remove(id)) {
            invalidate()
        }
        hasChanges = true
        refreshSwipeTriggers()
        requestLayout()
    }

    fun setSelectedButton(id: String?) {
        // Prevent deselection or switching controls during follow area adjustment
        if (isAdjustingFollowArea && adjustingFollowAreaId != null) {
            if (id != adjustingFollowAreaId) return
        }
        // Prevent selection during global gyro settings
        if (blockSelectionForGlobalSettings) return
        if (selectedButtonId != id || _selectedButtonIds.size > 1) {
            selectedButtonId = id
            syncJoystickSelection()
            listener?.onButtonSelected(id)
            invalidate()
        }
    }

    /**
     * 批量选中控件（框选/多选）。空集合等价于取消选择。
     * 主选中项优先使用 [primaryId]（须在集合内），否则取布局顺序中的第一个控件。
     */
    fun selectButtons(ids: Collection<String>, primaryId: String? = null) {
        if (blockSelectionForGlobalSettings) return
        val valid = currentButtons
            .filter { it.visible && it.id in ids }
            .map { it.id }
        if (valid.isEmpty()) {
            deselectButton()
            return
        }
        _selectedButtonIds.clear()
        _selectedButtonIds.addAll(valid)
        // 先填充集合再设置主选中，setter 会保留多选成员。
        selectedButtonId = primaryId?.takeIf { it in valid } ?: valid.first()
        isGroupDragging = false
        marqueeRect = null
        marqueeSelectionIds = emptySet()
        syncJoystickSelection()
        listener?.onButtonSelected(selectedButtonId)
        invalidate()
    }

    fun deselectButton() {
        if (selectedButtonId == null && _selectedButtonIds.isEmpty()) return
        selectedButtonId = null
        _selectedButtonIds.clear()
        syncJoystickSelection()
        listener?.onButtonSelected(null)
        invalidate()
    }

    private fun syncJoystickSelection() {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is JoystickView) {
                val show = isEditMode && getButtonId(child) == selectedButtonId
                if (child.showDeadZoneIndicator != show) {
                    child.showDeadZoneIndicator = show
                    child.invalidate()
                }
            }
        }
    }

    /** Mark selection by tapping a child in edit mode */
    private fun selectChildAt(x: Float, y: Float) {
        val child = findChildAt(x, y)
        if (child != null) {
            val cid = getButtonId(child)
            if (cid != null) {
                setSelectedButton(cid)
            }
        } else {
            setSelectedButton(null)
        }
    }

    private fun refreshSwipeTriggers() {
        swipeTriggerIds = currentButtons.filter { it.swipeTrigger }.map { it.id }.toSet()
    }

/** Activate follow-area trigger for a joystick or dpadPad.
      *  Only fires if the finger is inside the follow-area rect AND not inside any overlapping
      *  control's visual bounds (unless that control has overlapTrigger=true).
      *  Returns true if a matching view was found and dispatched. */
    private fun tryFollowAreaTrigger(x: Float, y: Float, pid: Int, event: MotionEvent, idx: Int): Boolean {
        val children = (0 until childCount).asSequence().map { getChildAt(it) }.toList()
        return gamepadFollowAreaTrigger.tryFollowAreaTrigger(
            x, y, pid, event, idx,
            children,
            ::findAllChildrenAt,
            ::childToButtonPosition,
            cellW, cellH,
        )
    }

    /** Called when a touch point lands inside a non-joystick control's bounds AND inside a follow-area rect.
      *  Only fires if [followAreaOverlapTrigger] is true. This allows the follow-area control to activate
      *  even though another control visually covers the touch point. */
    private fun tryFollowAreaOverlapTrigger(x: Float, y: Float, pid: Int, event: MotionEvent, idx: Int): Boolean {
        val children = (0 until childCount).asSequence().map { getChildAt(it) }.toList()
        return gamepadFollowAreaTrigger.tryFollowAreaOverlapTrigger(
            x, y, pid, event, idx,
            children,
            ::findAllChildrenAt,
            ::childToButtonPosition,
            cellW, cellH,
        )
    }

    private fun childToButtonPosition(child: View): ButtonPosition? {
        val cid = getButtonId(child) ?: return null
        return currentButtons.find { it.id == cid }
    }

    private fun findChildAt(x: Float, y: Float): View? {
        return GamepadLayoutGeometry.findChildAt(x, y, (0 until childCount).asSequence().map { getChildAt(it) }.toList())
    }

    /** Find a child View by button ID using tag or resource name. */
    private fun findChildViewById(buttons: List<ButtonPosition>, buttonId: String?): View? {
        if (buttonId == null) return null
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val tag = child.tag as? String
            val name = try {
                context.resources.getResourceEntryName(child.id)
            } catch (_: Exception) {
                null
            }
            if (tag == buttonId || name == buttonId) {
                return child
            }
        }
        return null
    }

    private fun resetForceFollowFinger() {
        GamepadTouchDispatchUtils.resetForceFollowFinger((0 until childCount).asSequence().map { getChildAt(it) }.toList())
    }

    private fun getButtonId(child: View): String? {
        val tag = child.tag as? String
        if (tag != null) return tag
        return try {
            context.resources.getResourceEntryName(child.id)
        } catch (e: Exception) {
            null
        }
    }

    // Adaptive fill: content (text / PS foreground icon / image) fills the button,
    // keeping a min(w,h) x 10% padding. Buttons whose icon IS their background
    // (XBOX/SWITCH select & menu, touchpad, LS/RS) are excluded.
    private fun isAdaptiveContentButton(id: String, child: View) =
        AppearanceApplier.isAdaptiveContentButton(id, child)

    // ── Duplicate-control visual sync ────────────────────────
    // Multiple on-screen controls can drive the same output (two "A" buttons, a
    // custom button mapped to A, ...). Press highlight, linear-trigger travel and
    // the joystick cap must stay identical on every copy.

    /** Output tokens of a control: `bit:<mask>` / `key:<usage>` / `macro:<id>`. */
    private fun outputTokensOf(child: View): Set<String> {
        tokensByChild[child]?.let { return it }
        val tokens = computeOutputTokens(child)
        tokensByChild[child] = tokens
        return tokens
    }

    private fun computeOutputTokens(child: View): Set<String> {
        val id = getButtonId(child) ?: return emptySet()
        val baseId = id.substringBefore("_")
        val pos = buttonsById[id]
        if (pos != null) {
            if (pos.isMacro) {
                return pos.macroId?.takeIf { it.isNotBlank() }?.let { setOf("macro:$it") } ?: emptySet()
            }
            if (pos.isCustom) {
                return pos.customBits.orEmpty().mapNotNull { value ->
                    when {
                        value > 0 -> "bit:$value"
                        value < 0 -> "key:${-value}"
                        else -> null
                    }
                }.toSet()
            }
            if (pos.isKeyboard) {
                val code = keyCodeByBaseId[baseId] ?: 0
                return if (code != 0) setOf("key:$code") else emptySet()
            }
        }
        val bit = ctrlEntryBitMap[baseId] ?: when (baseId) {
            // 摇杆/触摸板没有独立的 CtrlEntry.bit，按下输出分别是 L3/R3 与触摸板点击。
            "leftJoystick" -> GamepadState.L3
            "rightJoystick" -> GamepadState.R3
            "touchpad" -> GamepadState.TOUCHPAD_CLICK
            else -> 0
        }
        return if (bit != 0) setOf("bit:$bit") else emptySet()
    }

    private fun sharesOutput(child: View, tokens: Set<String>): Boolean =
        outputTokensOf(child).any { it in tokens }

    // Highlight contributions are tracked per source: a finger touch and the host's
    // output state (physical controller / gyro / macro / volume key) can both keep a
    // control pressed, so a mapped press never fights the touch path.
    private val touchPressedViews: MutableSet<View> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())
    private val statePressedViews: MutableSet<View> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())

    private fun applyPressedVisual(child: View) {
        val pressed = child in touchPressedViews || child in statePressedViews
        if (child.isPressed != pressed) child.isPressed = pressed
    }

    /** Touch press/release of [source]; highlights every control driving the same output. */
    fun markTouchPressed(source: View, pressed: Boolean) {
        val tokens = outputTokensOf(source)
        var changed = false
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child !== source && (tokens.isEmpty() || !sharesOutput(child, tokens))) continue
            val setChanged = if (pressed) touchPressedViews.add(child) else touchPressedViews.remove(child)
            if (setChanged) changed = true
            applyPressedVisual(child)
        }
        // 手指按下/抬起立即切换 idle/active 不透明度，不等待主机状态回传。
        if (changed) refreshButtonOpacity()
    }

    private fun bitDown(mask: Int): Boolean {
        if (mask == 0) return false
        if ((_gamepadButtons and mask.toUInt()) != 0u) return true
        // Touch/mapped D-pad directions live in the hat field, not in `buttons`.
        return when (mask) {
            GamepadState.DPAD_BIT_UP -> (_gamepadDpad and GamepadState.DPAD_UP) != 0
            GamepadState.DPAD_BIT_DOWN -> (_gamepadDpad and GamepadState.DPAD_DOWN) != 0
            GamepadState.DPAD_BIT_LEFT -> (_gamepadDpad and GamepadState.DPAD_LEFT) != 0
            GamepadState.DPAD_BIT_RIGHT -> (_gamepadDpad and GamepadState.DPAD_RIGHT) != 0
            else -> false
        }
    }

    private fun tokenDown(token: String): Boolean = when {
        token.startsWith("bit:") -> bitDown(token.substring(4).toIntOrNull() ?: 0)
        token.startsWith("key:") -> token.substring(4).toIntOrNull()?.let { it in _gamepadKeys } == true
        else -> false
    }

    /** Applies the host's output state to every control that mirrors a bit/key output. */
    private fun refreshStatePressed() {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            // Linear triggers own their press/alpha visual (touch travel + analog state).
            if (child is LinearTriggerView) continue
            val tokens = outputTokensOf(child)
            var managed = false
            var down = false
            for (token in tokens) {
                if (!token.startsWith("bit:") && !token.startsWith("key:")) continue
                managed = true
                if (tokenDown(token)) {
                    down = true
                    break
                }
            }
            // Macro-only controls have no resolvable host output: leave them to the touch path.
            if (!managed) continue
            if (down) statePressedViews.add(child) else statePressedViews.remove(child)
            applyPressedVisual(child)
        }
        refreshCompositeOutputs()
    }

    /**
     * Applies host-driven "held" looks for compound controls whose press state is not one
     * bit: the joystick highlight (L3/R3 click) and the integrated D-pad regions (physical
     * D-pad / 4-8 way stick mapping / macro outputs).
     *
     * 摇杆轴偏移不参与高亮：实体摇杆静止时仍有轻微轴噪声，用它判断会让摇杆常亮。
     */
    private fun refreshCompositeOutputs() {
        val dpadMask = GamepadState.DPAD_UP or GamepadState.DPAD_DOWN or
            GamepadState.DPAD_LEFT or GamepadState.DPAD_RIGHT
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val baseId = (child.tag as? String)?.substringBefore("_") ?: continue
            when {
                child is JoystickView -> {
                    val clickBit = when (baseId) {
                        "leftJoystick" -> GamepadState.L3
                        "rightJoystick" -> GamepadState.R3
                        else -> continue
                    }
                    child.setOutputActive(bitDown(clickBit), applyOpacity = !isEditMode)
                }
                child is DpadPadView -> child.setOutputBits(_gamepadDpad and dpadMask, applyOpacity = !isEditMode)
            }
        }
    }

    /** Mirrors the combined stick output (phone + physical + macro + gyro) onto joysticks. */
    private fun refreshJoystickOutputs() {
        val s = _gamepadStickOutput
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child !is JoystickView || child.isUserTouching) continue
            when ((child.tag as? String)?.substringBefore("_")) {
                "leftJoystick" -> child.applyStickOutput(s.leftX / 32767f, s.leftY / 32767f)
                "rightJoystick" -> child.applyStickOutput(s.rightX / 32767f, s.rightY / 32767f)
            }
        }
        refreshCompositeOutputs()
    }

    /** Mirrors combined analog triggers (phone + physical + macro) onto linear triggers. */
    private fun refreshLinearTriggerOutputs() {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child !is LinearTriggerView || child.isUserHolding) continue
            val (value, bit) = when ((child.tag as? String)?.substringBefore("_")) {
                "btnLT" -> _gamepadLeftTrigger to GamepadState.LT
                "btnRT" -> _gamepadRightTrigger to GamepadState.RT
                else -> continue
            }
            // A mapped digital press (custom button / macro / volume key) without an
            // analog level still represents a fully pressed trigger.
            val level = if (value <= 0 && bitDown(bit)) 255 else value
            child.mirrorVisual(level.coerceIn(0, 255) / 255f, level > 0)
        }
    }

    /** Mirrors a linear trigger's travel position/active look to other triggers of the same key. */
    fun mirrorLinearTriggerVisual(source: LinearTriggerView, fraction: Float, active: Boolean) {
        val baseId = (source.tag as? String)?.substringBefore("_") ?: return
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is LinearTriggerView && child !== source &&
                (child.tag as? String)?.substringBefore("_") == baseId
            ) {
                child.mirrorVisual(fraction, active)
            }
        }
    }

    /** Mirrors a joystick cap offset to every other joystick of the same stick. */
    fun mirrorJoystickVisual(source: JoystickView, nx: Float, ny: Float) {
        val baseId = (source.tag as? String)?.substringBefore("_") ?: return
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is JoystickView && child !== source &&
                (child.tag as? String)?.substringBefore("_") == baseId
            ) {
                child.mirrorVisual(nx, ny)
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t

        // 自由模式：拿到真实宽度后切换为像素坐标系（1 单位 = 1 px）。
        if (pendingFreeGridInit && w > 0) {
            pendingFreeGridInit = false
            val scale = w.toFloat() / gridCols
            currentButtons = currentButtons.map { scaleGeometry(it, scale) }
            gridCols = w
            gamepadRenderer.gridCols = gridCols
        }

        cellW = if (gridCols > 0) w.toFloat() / gridCols else 0f
        cellH = cellW
        gridRows = if (cellH > 0f) (h / cellH).toInt() + 1 else gridCols
        dispatcher.gridCols = gridCols
        dispatcher.gridRows = gridRows

        if (pendingFreeGeometry && w > 0 && h > 0) {
            pendingFreeGeometry = false
            restoreFreeGeometry()
        }

        // 行数在首次布局后才确定，重新钳制设置按钮，避免它落到屏幕外。
        val settingsButton = buttonsById[SETTINGS_BUTTON_ID]
        if (settingsButton != null) {
            val sanitized = sanitizeSettingsButton(settingsButton)
            if (sanitized != settingsButton) {
                currentButtons = currentButtons.map {
                    if (it.id == SETTINGS_BUTTON_ID) sanitized else it
                }
            }
        }

        val buttonMap = buttonsById

        // Delegate child layout configuration to GamepadLayoutApplier
        gamepadLayoutApplier.applyLayout(
            childCount = childCount,
            getChildAt = { i -> getChildAt(i) },
            getButtonId = ::getButtonId,
            buttons = buttonMap,
            cellW = cellW,
            cellH = cellH,
            selectedButtonId = selectedButtonId,
            isEditMode = isEditMode,
            previewOpacity = previewOpacity,
            previewButtonId = previewButtonId,
            previewIdleOpacity = previewIdleOpacity,
            isPressed = ::isControlPressed,
            isAdaptiveContentButton = ::isAdaptiveContentButton,
            contentCapPx = { view, settings -> AppearanceApplier.contentCapPx(view, settings) },
            applyContentTextCap = { btn, capPx -> AppearanceApplier.applyContentTextCap(btn, capPx) },
            getRotation = ::getRotation,
            appearanceSettings = appearanceSettings,
        )

        // Apply per-child config that the applier doesn't cover: adaptive padding,
        // content text cap, joystick/dpadPad/keypad-specific properties, rotation.
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val id = getButtonId(child) ?: continue
            val pos = buttonMap[id] ?: continue

            // Adaptive content padding
            if (isAdaptiveContentButton(id, child)) {
                val pad = (minOf(child.width, child.height) * 0.1f).toInt()
                if (child.paddingLeft != pad || child.paddingTop != pad) {
                    child.setPadding(pad, pad, pad, pad)
                }
            }

            // Content text cap
            val capPx = AppearanceApplier.contentCapPx(child, appearanceSettings)
            if (child is Button && !child.text.isNullOrEmpty()) {
                // 自适应文本上限按控件自身尺寸收敛：文本不可能超过控件最大边，用控件尺寸
                // 作为上限可把 autosize 的候选尺寸数组从 8192 项缩到实际尺寸量级，避免
                // onMeasure 里逐像素测量文本造成启动卡顿。
                val maxDim = maxOf(child.width, child.height).coerceAtLeast(1)
                val effectiveCap = capPx?.let { minOf(it, maxDim) } ?: maxDim
                AppearanceApplier.applyContentTextCap(child, effectiveCap)
            }

            // JoystickView-specific properties
            if (child is JoystickView) {
                child.sensitivityCurve = pos.sensitivityCurve
                child.doubleClickEnable = pos.doubleClickEnable
            }

            // DpadPadView-specific properties
            if (child is DpadPadView) {
                child.centerShape = pos.centerShape
                child.centerSizePercent = ButtonPosition.centerSizeOf(pos)
                child.arrowMaxSizePx = AppearanceApplier.contentCapPx(child, appearanceSettings)?.toFloat()
            }

            // CustomKeypadView-specific properties
            if (child is CustomKeypadView) {
                child.keypadTexts = ButtonPosition.keypadTextsOf(pos)
                child.eightWay = pos.keypadEightWay
                child.centerShape = pos.centerShape
                child.centerSizePercent = ButtonPosition.centerSizeOf(pos)
                child.textMaxSizePx = AppearanceApplier.contentCapPx(child, appearanceSettings)?.toFloat()
            }
        }

        // Newly (re)created controls must pick up the current host output immediately,
        // even when no further input event arrives.
        refreshStatePressed()
        refreshButtonOpacity()
        refreshJoystickOutputs()
        refreshLinearTriggerOutputs()
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child !is RenderOpacityControl) return super.drawChild(canvas, child, drawingTime)
        val alpha = (child.renderOpacity * 255f).roundToInt().coerceIn(0, 255)
        if (alpha <= 0) return true
        if (alpha >= 255) return super.drawChild(canvas, child, drawingTime)
        // 在父布局图层中合成透明度：父 canvas 的裁剪范围是整块布局，
        // 不会像控件自身图层那样把跟随手指绘制到 bounds 之外的图形裁掉。
        val save = canvas.saveLayerAlpha(null, alpha)
        val drawn = super.drawChild(canvas, child, drawingTime)
        canvas.restoreToCount(save)
        return drawn
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        gamepadRenderer.gridAlpha = gridAlpha

        // Delegate rendering to GamepadRenderer
        gamepadRenderer.render(
            canvas = canvas,
            width = width,
            height = height,
            cellW = cellW,
            cellH = cellH,
            buttons = currentButtons,
            selectedButtonId = selectedButtonId,
            selectedButtonIds = selectedButtonIds,
            isEditMode = isEditMode,
            adjustingFollowAreaId = adjustingFollowAreaId,
            isAdjustingFollowArea = isAdjustingFollowArea,
            marqueeRect = marqueeRect,
            marqueeSelectionIds = marqueeSelectionIds,
        )
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        return isEditMode
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEditMode) return false

        val raw = event.toRawEvent()
        // Use grid-coordinate based bounds (like findAllChildrenAt) instead of
        // child.left/top which may be stale at dispatch time on some Android devices.
        // 按 z 轴倒序构建：LinkedHashMap 的迭代顺序即“最顶层优先”，编辑模式的命中
        // 测试和重叠澄清选择都依赖这一顺序。
        val bounds = mutableMapOf<String, android.graphics.Rect>()
        for (i in childCount - 1 downTo 0) {
            val child = getChildAt(i)
            val id = getButtonId(child)
            if (id != null) {
                val pos = currentButtons.find { it.id == id }
                if (pos != null) {
                    // 隐藏控件不参与编辑模式下的点击/框选。
                    if (!pos.visible) continue
                    val vb = visualBounds(pos)
                    val gx = vb[0] * cellW
                    val gy = vb[1] * cellH
                    val gw = vb[2] * cellW
                    val gh = vb[3] * cellH
                    bounds[id] = android.graphics.Rect(gx.toInt(), gy.toInt(), (gx + gw).toInt(), (gy + gh).toInt())
                } else {
                    bounds[id] = android.graphics.Rect(child.left, child.top, child.right, child.bottom)
                }
            }
        }
        val allChildren = (0 until childCount).map { i -> getChildAt(i) }

        fun applyEditCommands(commands: List<EditCommand>) {
            if (commands.isEmpty()) return
            var updated = currentButtons
            for (cmd in commands) {
                updated = cmd.applyTo(updated)
            }
            if (updated !== currentButtons) {
                currentButtons = updated
                hasChanges = true
                requestLayout()
            }
        }

        fun applyEditCommandsNoMove(commands: List<EditCommand>) {
            if (commands.isEmpty()) return
            var updated = currentButtons
            for (cmd in commands) {
                if (cmd is EditCommand.MoveButton) continue
                updated = cmd.applyTo(updated)
            }
            if (updated !== currentButtons) {
                currentButtons = updated
                hasChanges = true
                requestLayout()
            }
        }

        // Delegate edit-mode gesture dispatch to GamepadEditGesture
        val output = gamepadEditGesture.dispatch(
            event = event,
            raw = raw,
            buttons = currentButtons,
            buttonBounds = bounds,
            allChildren = allChildren,
            cellW = cellW,
            cellH = cellH,
            density = density,
            dispatcher = dispatcher,
            findChildAt = ::findChildAt,
            selectedButtonId = selectedButtonId,
            selectedButtonIds = selectedButtonIds,
        )

        // 双指缩放：独立于拖拽/框选路径，直接消费事件。
        if (output.pinchStarted || output.pinchActive || output.pinchFinished) {
            if (output.pinchStarted) {
                // 缩放接管手势：取消框选与残留的拖拽状态。
                marqueeRect = null
                marqueeSelectionIds = emptySet()
                draggingChild = null
                resizingChild = null
                draggingFollowArea = false
                resizingFollowArea = false
                isGroupDragging = false
                groupDragMoved = false
                if (output.pinchTargetIds.isNotEmpty()) {
                    selectButtons(output.pinchTargetIds, output.pinchPrimaryId)
                }
                showGridOverlayIfEnabled()
            }
            applyEditCommands(output.commands)
            if (output.pinchFinished) {
                val id = output.pinchPrimaryId ?: selectedButtonId
                if (id != null) listener?.onButtonSelected(id)
                animateGridTo(0f)
            }
            invalidate()
            return true
        }

        // 框选：独立于拖拽/缩放路径，直接消费事件。
        if (output.marqueeActive || output.marqueeFinished) {
            if (output.marqueeActive && event.actionMasked == MotionEvent.ACTION_DOWN) {
                showGridOverlayIfEnabled()
            }
            marqueeRect = output.marqueeRect
            marqueeSelectionIds = output.marqueeSelection
            if (output.marqueeSelectionChanged) {
                selectButtons(output.marqueeSelection)
            }
            if (output.marqueeFinished) {
                marqueeRect = null
                marqueeSelectionIds = emptySet()
                isGroupDragging = false
                animateGridTo(0f)
            }
            invalidate()
            return true
        }

        // 轻点重叠区域：保持当前选择不变，让用户从候选列表中澄清要编辑哪一个。
        // 若用户按下后直接拖拽，GamepadEditGesture 已按“已选中优先，否则最顶层”
        // 提交目标，不会走到这里。
        output.clarifyRequest?.let { request ->
            draggingChild = null
            resizingChild = null
            draggingFollowArea = false
            resizingFollowArea = false
            isGroupDragging = false
            groupDragMoved = false
            animateGridTo(0f)
            listener?.onOverlapSelectionRequest(request.candidateIds, request.x, request.y)
            invalidate()
            return true
        }

        // Sync edit-mode state from gesture output
        isAdjustingFollowArea = output.syncIsAdjustingFollowArea
        adjustingFollowAreaId = output.syncAdjustingFollowAreaId
        val previousDragging = draggingChild
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            isGroupDragging = output.groupDragging
            if (isGroupDragging) {
                groupDragDownX = event.x
                groupDragDownY = event.y
                groupDragMoved = false
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE) {
            draggingChild = output.syncDraggingChild
            resizingChild = output.syncResizingChild
            draggingFollowArea = output.syncDraggingFollowArea
            resizingFollowArea = output.syncResizingFollowArea
        }

        // Apply state-change commands (no MoveButton) on down
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            applyEditCommandsNoMove(output.commandsNoMove)

            // Wire drag/resize start state to local fields
            // Use the button IDs provided by GamepadEditGesture (which synced from dispatcher),
            // then look up the actual View to compute drag offset.
            if (output.selectDraggingChild != null) {
                draggingChild = findChildViewById(currentButtons, output.selectDraggingChild)
                if (draggingChild != null) {
                    dragOffsetX = event.x - draggingChild!!.left
                    dragOffsetY = event.y - draggingChild!!.top
                    showGridOverlayIfEnabled()
                }
            }
            if (output.selectResizingChild != null) {
                resizingChild = findChildViewById(currentButtons, output.selectResizingChild)
                if (resizingChild != null) {
                    val pos = currentButtons.find { it.id == output.selectResizingChild }
                    if (pos != null) {
                        resizeStartW = pos.width
                        resizeStartH = pos.height
                        showGridOverlayIfEnabled()
                    }
                }
            }
        }

        // Apply all commands on move
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            applyEditCommands(output.commands)
            if (isGroupDragging && !groupDragMoved) {
                val slop = 8f * density
                if (kotlin.math.hypot(event.x - groupDragDownX, event.y - groupDragDownY) > slop) {
                    groupDragMoved = true
                }
            }
            // Ensure draggingChild stays consistent with the dispatcher's state.
            // If the dispatcher started dragging a different button (e.g. the selected one
            // was moved externally), update draggingChild accordingly.
            val currentDragButtonId = _editState.childDragStart?.buttonId
            if (currentDragButtonId != null && draggingChild != null) {
                val currentDragViewId = getButtonId(draggingChild!!)
                if (currentDragViewId != currentDragButtonId) {
                    // The drag target changed — update draggingChild
                    draggingChild = findChildViewById(currentButtons, currentDragButtonId)
                    if (draggingChild != null) {
                        dragOffsetX = event.x - draggingChild!!.left
                        dragOffsetY = event.y - draggingChild!!.top
                    }
                }
            }
            // 重叠候选尚未澄清时，移动阈值内的轻微抖动不应改变当前选择。
            if (draggingChild != null && !isGroupDragging && !output.clarifyPending) {
                val id = getButtonId(draggingChild!!)
                if (id != null) {
                    setSelectedButton(id)
                }
            }
        }

        // On up/cancel: finalize and select button
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (isAdjustingFollowArea || adjustingFollowAreaId != null) {
                val id = adjustingFollowAreaId
                if (id != null) {
                    setSelectedButton(id)
                    // A follow-area drag/resize changed its geometry directly in the layout;
                    // force-refresh the panel so the seekbars/values don't send a stale copy.
                    if (draggingFollowArea || resizingFollowArea) {
                        listener?.onButtonSelected(id)
                    }
                }
            }
            if (resizingChild != null) {
                val id = getButtonId(resizingChild!!)
                if (id != null) {
                    // Force refresh floating editor by calling listener directly,
                    // since setSelectedButton won't trigger when selectedButtonId == id.
                    // This updates SeekBar values after drag-resize.
                    listener?.onButtonSelected(id)
                    setSelectedButton(id)
                }
                resizingChild = null
            }
            if (draggingChild != null) {
                val id = getButtonId(draggingChild!!)
                if (id != null && isGroupDragging) {
                    if (groupDragMoved) {
                        // 多选批量拖拽结束：保持多选集合，只刷新参数面板的主选中项。
                        listener?.onButtonSelected(id)
                    } else {
                        // 轻点多选中的控件：收缩为单选。
                        setSelectedButton(id)
                    }
                } else if (id != null) {
                    setSelectedButton(id)
                }
                draggingChild = null
            }
            draggingFollowArea = false
            resizingFollowArea = false
            isGroupDragging = false
            groupDragMoved = false
            animateGridTo(0f)
        }

        return true
    }

    private fun isOnFollowAreaHandle(x: Float, y: Float, pos: ButtonPosition): Boolean {
        return gamepadFollowAreaTrigger.isOnFollowAreaHandle(x, y, pos, cellW, cellH, HANDLE_HIT_DP * density)
    }

    private fun isInFollowArea(x: Float, y: Float, pos: ButtonPosition): Boolean {
        return gamepadFollowAreaTrigger.isInFollowArea(x, y, pos, cellW, cellH)
    }

    private fun isTouchpadId(id: String): Boolean = com.zyz4.gkme.view.inputdispatcher.isTouchpadId(id)

    /** Returns all visible children at (x,y), topmost first.
     *  Uses grid-coordinate based bounds from [currentButtons] instead of viewport pixel bounds
     *  ([left/right/top/bottom]) to avoid missing hits on some Android devices where view
     *  bounds may not be synchronised with the grid layout at dispatch time. */
    private fun findAllChildrenAt(x: Float, y: Float): List<View> {
        return GamepadLayoutGeometry.findAllChildrenAt(
            x, y, cellW, cellH,
            (0 until childCount).asSequence().map { getChildAt(it) }.toList(),
            currentButtons,
        )
    }

    private fun filterOverlapChildren(children: List<View>): List<View> {
        return GamepadLayoutGeometry.filterOverlapChildren(children, currentButtons)
    }

    /** Returns [left, top, width, height] in grid coordinates for the visual extent. */
    private fun visualBounds(pos: ButtonPosition): FloatArray {
        return GamepadLayoutGeometry.visualBounds(pos)
    }

    private val density: Float
        get() = context.resources.displayMetrics.density
}

/**
 * Sets the drawable pressed state of an on-screen control and mirrors it to every
 * other control that drives the same output (two "A" buttons, a custom button
 * mapped to A, ...), so identical controls stay highlighted together.
 */
internal fun View.setControlPressed(pressed: Boolean) {
    val layout = parent as? GamepadLayout
    if (layout != null) {
        layout.markTouchPressed(this, pressed)
    } else {
        isPressed = pressed
    }
}
