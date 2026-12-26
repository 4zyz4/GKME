package com.zyz4.gkme

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zyz4.gkme.data.LayoutRepository
import com.zyz4.gkme.data.MacroRepository
import com.zyz4.gkme.i18n.AppText
import com.zyz4.gkme.input.AccelSteeringMapper
import com.zyz4.gkme.input.ComboSequencer
import com.zyz4.gkme.input.HomeGestureDetector
import com.zyz4.gkme.input.MacroCapture
import com.zyz4.gkme.input.MacroSample
import com.zyz4.gkme.input.PhysicalStickRouting
import com.zyz4.gkme.input.PhysicalTouchpadGestureRecognizer
import com.zyz4.gkme.input.ExternalKeyboardPassthrough
import com.zyz4.gkme.input.ExternalMousePassthrough
import com.zyz4.gkme.input.InputReportQueue
import com.zyz4.gkme.input.MouseReport
import com.zyz4.gkme.input.MouseReportSource
import com.zyz4.gkme.input.KeyboardSource
import com.zyz4.gkme.input.KeyboardState
import com.zyz4.gkme.input.SensitivityCurve
import com.zyz4.gkme.input.SensorHandler
import com.zyz4.gkme.input.StickShaping
import com.zyz4.gkme.input.toProto
import com.zyz4.gkme.input.withExternalInput
import com.zyz4.gkme.model.AudioDevice
import com.zyz4.gkme.model.AppSettings
import com.zyz4.gkme.model.ComboTiming
import com.zyz4.gkme.model.BluetoothTransport
import com.zyz4.gkme.model.ConnectionMode
import com.zyz4.gkme.model.UsbTransport
import com.zyz4.gkme.model.isBluetoothGkme
import com.zyz4.gkme.model.isBluetoothHid
import com.zyz4.gkme.model.usesHighResScroll
import com.zyz4.gkme.model.ControllerDriver
import com.zyz4.gkme.model.DisplayMode
import com.zyz4.gkme.model.FillType
import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.model.GyroMode
import com.zyz4.gkme.model.GyroBaseDirection
import com.zyz4.gkme.model.GyroCoordinateSystem
import com.zyz4.gkme.model.GyroOrientation
import com.zyz4.gkme.model.GyroActivateMode
import com.zyz4.gkme.model.GyroSource
import com.zyz4.gkme.model.GyroSourceType
import com.zyz4.gkme.model.gyroMasterEnabledFor
import com.zyz4.gkme.model.ButtonPosition
import com.zyz4.gkme.model.HapticEffect
import com.zyz4.gkme.model.LayoutPreset
import com.zyz4.gkme.model.LedAppearance
import com.zyz4.gkme.model.Macro
import com.zyz4.gkme.model.MacroEvent
import com.zyz4.gkme.model.MacroEventType
import com.zyz4.gkme.model.MouseGestureAction
import com.zyz4.gkme.model.PhysicalInputs
import com.zyz4.gkme.model.PhysicalStickDirectionSettings
import com.zyz4.gkme.model.PhysicalStickSettings
import com.zyz4.gkme.model.PhysicalTouchpadSettings
import com.zyz4.gkme.model.PrecisionTouchpadContact
import com.zyz4.gkme.model.PrecisionTouchpadState
import com.zyz4.gkme.model.SettingsButtonAction
import com.zyz4.gkme.model.SettingsButtonDirection
import com.zyz4.gkme.model.StickOutputSnapshot
import com.zyz4.gkme.model.TargetPlatform
import com.zyz4.gkme.model.VirtualGamepadType
import com.zyz4.gkme.model.VibrationDevice
import com.zyz4.gkme.model.TouchPoint
import com.zyz4.gkme.model.VibrationType
import com.zyz4.gkme.service.ConnectionManager
import com.zyz4.gkme.service.ConnectionPhase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalUnsignedTypes::class)
@HiltViewModel
class GkViewModel @Inject constructor(
    val connectionManager: ConnectionManager,
    private val layoutRepository: LayoutRepository,
    private val macroRepository: MacroRepository,
    app: Application,
) : AndroidViewModel(app) {

    val connectionState = connectionManager.connectionState
    val settings = connectionManager.settings
    val ledState = connectionManager.ledState
    val hostLedActive = connectionManager.hostLedActive
    val simulatedLedActive = connectionManager.simulatedLedActive
    val simulatedLedPattern = connectionManager.simulatedLedPattern
    val pairedDeviceName = connectionManager.pairedDeviceName
    val microphoneAmplitude: Int get() = connectionManager.microphoneAmplitude
    val isBluetoothRunning: Boolean get() = connectionManager.isBluetoothRunning

    internal val _gamepadState = MutableStateFlow(GamepadState())
    internal val gamepadState: StateFlow<GamepadState> = _gamepadState

    /** Combined stick output for on-screen visual sync (see [StickOutputSnapshot]). */
    internal val stickOutput = MutableStateFlow(StickOutputSnapshot())

    /** Keyboard usages currently held (modifiers included, blocked keys excluded), for UI highlight. */
    internal val heldKeys = MutableStateFlow<Set<Int>>(emptySet())

    private val _displayMode = MutableStateFlow(DisplayMode.XBOX)
    val displayMode: StateFlow<DisplayMode> = _displayMode.asStateFlow()

    private val _currentPreset = MutableStateFlow(LayoutPreset())
    val currentPreset: StateFlow<LayoutPreset> = _currentPreset.asStateFlow()

    data class PresetInfo(val name: String, val buttons: List<ButtonPosition>)

    private val _presetInfos = MutableStateFlow<List<PresetInfo>>(emptyList())
    val presetInfos: StateFlow<List<PresetInfo>> = _presetInfos.asStateFlow()

    // ── 宏 ──
    private val _macros = MutableStateFlow<List<Macro>>(emptyList())
    val macros: StateFlow<List<Macro>> = _macros.asStateFlow()

    private val _macroRecording = MutableStateFlow(false)
    val macroRecording: StateFlow<Boolean> = _macroRecording.asStateFlow()

    private val _macroPlaying = MutableStateFlow(false)
    val macroPlaying: StateFlow<Boolean> = _macroPlaying.asStateFlow()

    @Volatile private var macroCapture: MacroCapture? = null
    private var macroCaptureJob: Job? = null
    private var macroPlaybackJob: Job? = null
    private var macroPlaybackToken = 0
    @Volatile private var macroExclusiveActive = false
    private var macroButtons: UInt = 0u
    private var macroLeftStickX: Short = 0
    private var macroLeftStickY: Short = 0
    private var macroRightStickX: Short = 0
    private var macroRightStickY: Short = 0
    private var macroLeftTrigger: Int = 0
    private var macroRightTrigger: Int = 0
    private var macroMouseButtons: Int = 0
    private var macroTouchpadActive = false

    /** 宏独占播放期间，屏幕/实体手柄/键鼠输入是否应被屏蔽。 */
    fun isMacroExclusive(): Boolean = macroExclusiveActive

    private val _selectedButtonId = MutableStateFlow<String?>(null)

    private val _gyroDisplay = MutableStateFlow(Triple(0f, 0f, 0f))
    val gyroDisplay: StateFlow<Triple<Float, Float, Float>> = _gyroDisplay.asStateFlow()

    private val _physicalControllerConnected = MutableStateFlow(false)
    val physicalControllerConnected: StateFlow<Boolean> = _physicalControllerConnected.asStateFlow()

    private val sensorHandler = SensorHandler(app)
    private var sendJob: Job? = null
    private var sensorDisplayJob: Job? = null
    private var _gyroActivateCount: Int = 0
    private val _gyroOverrideEnabled = MutableStateFlow(false)
    val gyroOverrideEnabled: StateFlow<Boolean> = _gyroOverrideEnabled.asStateFlow()

    /** Reference angular rate (rad/s) used to normalize the gyro dead zone / reverse dead zone. */
    private val gyroDeadZoneMaxRate = 5f

    private fun updateGyroOverrideFromCount() {
        _gyroOverrideEnabled.value = _gyroActivateCount > 0
    }

    var currentPresetGyroOrientation: GyroOrientation? = null
        set(value) {
            field = value
            val orientation = value ?: settings.value.gyroOrientation
            sensorHandler.gyroOrientation = orientation
        }

    fun setDeviceInverted(inverted: Boolean) {
        sensorHandler.isDeviceInverted = inverted
    }

    fun setPhysicalControllerConnected(connected: Boolean) {
        _physicalControllerConnected.value = connected
        if (!connected) {
            homeGestureDetector.setHomePressed(HOME_SOURCE_PHYSICAL, false)
            homeGestureDetector.setSelectPressed(HOME_SOURCE_PHYSICAL, false)
            releasePhysicalTouchpadGestures()
        }
    }
    private var _dpadBits = 0
    private var _physicalDpadBits = 0
    private var phoneButtons: UInt = 0u
    private var phoneTouches: List<TouchPoint> = emptyList()
    private var phoneStickX: Short = 0
    private var phoneStickY: Short = 0
    private var phoneRStickX: Short = 0
    private var phoneRStickY: Short = 0
    private var phoneLT: Short = 0
    private var phoneRT: Short = 0
    private var physicalStickX: Short = 0
    private var physicalStickY: Short = 0
    private var physicalRStickX: Short = 0
    private var physicalRStickY: Short = 0

    // ── 摇杆映射 ──
    /** 摇杆映射到鼠标时的归一化速度分量（-1..1；Y 向上为负，与 HID 鼠标一致）。 */
    private var physicalStickMouseX = 0f
    private var physicalStickMouseY = 0f
    private var physicalStickMouseAccumX = 0f
    private var physicalStickMouseAccumY = 0f
    private var lastPhysicalStickMouseNanos = 0L

    // 体感转摇杆在当前传感器周期内的贡献，缓存下来让非体感输入路径（实体手柄、
    // 宏）发布屏幕摇杆状态时也能合并体感，避免互相覆盖。
    private var gyroStickLx = 0
    private var gyroStickLy = 0
    private var gyroStickRx = 0
    private var gyroStickRy = 0
    /** 上一次写入键盘的物理端 scan code（用于按并集差异上报）。 */
    private var physicalComboAppliedKeys: Set<Int> = emptySet()

    // ── 实体手柄触摸板手势 ──
    private val physicalTouchpadGestures = PhysicalTouchpadGestureRecognizer()
    /** 当前触摸板是否处于「鼠标」模式；用于在切回原生时释放手势键位。 */
    private var physicalTouchpadMouseActive = false
    /** 触摸板手势当前按住的拖拽键位（bit0=LMB, bit1=RMB, bit2=MMB）。 */
    private var physicalTouchpadDragBit = 0
    private var physicalTouchpadClickJob: Job? = null
    private var physicalTouchpadClickBit = 0
    private val keyboardState = KeyboardState()
    private val inputReports = InputReportQueue()
    @Volatile private var keyboardFrameAttempts = 0L

    internal fun externalKeyboardTransportDiagnostics(): String =
        "keyboard-active frames handed to transport=$keyboardFrameAttempts (not host acknowledgements)"
    internal val externalKeyboard = ExternalKeyboardPassthrough(
        onKeyDown = { code, source -> onKeyDown(code, source) },
        onKeyUp = { code, source -> onKeyUp(code, source) },
    )
    internal val externalMouse = ExternalMousePassthrough { report ->
        if (!macroExclusiveActive && connectionManager.canForwardExternalInput) {
            for (chunk in report.chunks()) {
                connectionManager.sendMouseReport(chunk.buttons.toByte(), chunk.dx.toShort(), chunk.dy.toShort(),
                    chunk.wheel.toShort(), chunk.pan.toShort(), MouseReportSource.EXTERNAL)
            }
        } else {
            inputReports.reset(keyboardState.snapshot())
            // 服务未运行或外部输入不直通时，仍然让宏录制能观察到外接鼠标。
            macroCapture?.onMouseReport(
                report.buttons, report.dx, report.dy, report.wheel, report.pan,
                MouseReportSource.EXTERNAL,
            )
        }
    }

    // ── Physical-controller remapping ──
    /** Output bits produced by the current physical button mappings. */
    private var physicalMappedButtonBits: UInt = 0u
    /** Analog trigger values routed through the physical trigger mappings. */
    private var physicalLeftTriggerAnalog: Int = 0
    private var physicalRightTriggerAnalog: Int = 0
    /** Mouse buttons (bit0=LMB, bit1=RMB, bit2=MMB) produced by the physical mappings. */
    private var physicalMappedMouseButtons: Int = 0
    /** Whether any physical input currently asks to activate the gyro. */
    private var physicalGyroActive = false

    /**
     * Applies mapped phone-side chords (custom buttons, keypad regions, volume keys). Each source
     * keeps its own state so one button's release cannot cancel another button's pending chord.
     */
    private val phoneComboSequencer = ComboSequencer(viewModelScope) { down, up ->
        applyPhoneComboChanges(down, up)
    }

    /** 一个「按下时阻止」来源：被锁定的输出位（负数为 HID 键值）与松开后是否恢复。 */
    private data class KeyBlock(val bits: List<Int>, val restoreOnRelease: Boolean)

    /**
     * 自定义按键的「按下时阻止」状态：sourceKey -> 锁定配置。
     * 多个阻止来源可以同时生效，任一来源包含该输出即视为锁定；松开来源后自动恢复。
     */
    private val activeKeyBlocks = LinkedHashMap<String, KeyBlock>()

    /** 屏幕按钮（onButtonDown/Up）当前请求的输出。 */
    private var directButtons: UInt = 0u

    /** 阻止生效时被强制松开的输出（正数=手柄位，负数=HID 键值）。 */
    private val suspendedOutputs = LinkedHashSet<Int>()

    /** 被强制松开的输出中，解除阻止后允许恢复的部分（由开启恢复的来源决定）。 */
    private val restorableOutputs = HashSet<Int>()

    /** 阻止生效时被强制归零的模拟扳机值（key = GamepadState.LT/RT）。 */
    private val suspendedTriggerValues = HashMap<Int, Int>()

    /** 已记录所有权、但被临时屏蔽的键盘键值。 */
    private val suspendedKeyboardCodes = mutableSetOf<Int>()

    /** 鼠标板手势请求的键位（bit0=LMB, bit1=RMB, bit2=MMB, ...），与有效输出分离。 */
    private var mouseGestureRequested: Int = 0

    private fun blockedOutputBits(): Set<Int> {
        if (activeKeyBlocks.isEmpty()) return emptySet()
        val out = HashSet<Int>()
        for (block in activeKeyBlocks.values) out.addAll(block.bits)
        return out
    }

    /** 按住「阻止」按键期间，该输出是否被锁定。 */
    private fun isOutputBlocked(bit: Int): Boolean {
        if (activeKeyBlocks.isEmpty()) return false
        for (block in activeKeyBlocks.values) {
            if (bit in block.bits) return true
        }
        return false
    }

    private fun isKeyboardCodeBlocked(code: Int): Boolean = isOutputBlocked(-code)

    /** 无输出的普通方向位（DPAD_UP 等）映射到输出位（DPAD_BIT_UP 等）后再判断锁定。 */
    private fun isDpadDirectionBlocked(direction: Int): Boolean = isOutputBlocked(
        when (direction) {
            GamepadState.DPAD_UP -> GamepadState.DPAD_BIT_UP
            GamepadState.DPAD_DOWN -> GamepadState.DPAD_BIT_DOWN
            GamepadState.DPAD_LEFT -> GamepadState.DPAD_BIT_LEFT
            GamepadState.DPAD_RIGHT -> GamepadState.DPAD_BIT_RIGHT
            else -> 0
        },
    )

    private fun filterBlockedDpadMask(mask: Int): Int {
        var filtered = mask
        if (isOutputBlocked(GamepadState.DPAD_BIT_UP)) filtered = filtered and GamepadState.DPAD_UP.inv()
        if (isOutputBlocked(GamepadState.DPAD_BIT_DOWN)) filtered = filtered and GamepadState.DPAD_DOWN.inv()
        if (isOutputBlocked(GamepadState.DPAD_BIT_LEFT)) filtered = filtered and GamepadState.DPAD_LEFT.inv()
        if (isOutputBlocked(GamepadState.DPAD_BIT_RIGHT)) filtered = filtered and GamepadState.DPAD_RIGHT.inv()
        return filtered
    }

    /** 鼠标板手势键位（bit0=LMB, bit1=RMB, bit2=MMB）对应的输出位。 */
    private fun mouseOutputBit(mouseButton: Int): Int = when (mouseButton) {
        1 -> GamepadState.MOUSE_LMB
        2 -> GamepadState.MOUSE_RMB
        4 -> GamepadState.MOUSE_MMB
        8 -> GamepadState.MOUSE_BACK
        16 -> GamepadState.MOUSE_FORWARD
        else -> 0
    }

    /** 开启/关闭某个自定义按键的锁定。同一 source 重复调用会覆盖之前的内容。 */
    fun setKeyBlock(
        sourceKey: String,
        bits: List<Int>,
        active: Boolean,
        restoreOnRelease: Boolean = true,
    ) {
        if (!active || bits.isEmpty()) {
            activeKeyBlocks.remove(sourceKey)
        } else {
            activeKeyBlocks[sourceKey] = KeyBlock(bits, restoreOnRelease)
        }
        onKeyBlocksChanged()
    }

    /** 控件被移除或重建时清理残留的锁定状态，避免输出永久无法按下。 */
    fun clearKeyBlock(sourceKey: String) {
        activeKeyBlocks.remove(sourceKey)
        onKeyBlocksChanged()
    }

    fun clearAllKeyBlocks() {
        activeKeyBlocks.clear()
        onKeyBlocksChanged()
    }

    /**
     * 锁定集合变化后同步实际输出：
     * 1. 已经被按下的被阻止输出立即松开（进入 suspended）；
     * 2. 解除阻止时，开启「松开后恢复」的来源会重新按下仍被请求的按键，否则保持松开；
     * 3. 键盘/鼠标手势/方向键通过各自的请求层重新计算有效状态。
     */
    private fun onKeyBlocksChanged() {
        val blocked = blockedOutputBits()

        // ── 屏幕按钮、方向键、鼠标手势与扳机 ──
        if (blocked.isNotEmpty()) {
            for (bit in blocked) {
                if (bit < 0 || suspendedOutputs.contains(bit)) continue
                val gestureBit = mouseGestureBitForOutput(bit)
                val requested = (phoneButtons and bit.toUInt()) != 0u ||
                    (gestureBit != 0 && (mouseGestureRequested and gestureBit) != 0) ||
                    (_dpadBits and dpadDirectionForOutputBit(bit)) != 0 ||
                    (bit == GamepadState.LT && phoneLT.toInt() > 0) ||
                    (bit == GamepadState.RT && phoneRT.toInt() > 0)
                if (!requested) continue
                suspendedOutputs.add(bit)
                when (bit) {
                    GamepadState.LT -> suspendTrigger(bit, phoneLT.toInt())
                    GamepadState.RT -> suspendTrigger(bit, phoneRT.toInt())
                    else -> if ((phoneButtons and bit.toUInt()) != 0u) applyButtonUp(bit)
                }
            }
        }

        // ── 键盘：保留所有权，只从当前 HID 报告中隐藏 ──
        val blockedKeyboard = blocked.asSequence().filter { it < 0 }.map { -it }.toSet()
        for (code in blockedKeyboard) {
            if (suspendedKeyboardCodes.contains(code)) continue
            if (keyboardState.isHeld(code)) {
                suspendedKeyboardCodes.add(code)
                suspendedOutputs.add(-code)
            }
        }

        // 记录哪些挂起输出允许在解除阻止后恢复（多个来源取并集）。
        if (suspendedOutputs.isNotEmpty()) {
            for (block in activeKeyBlocks.values) {
                if (!block.restoreOnRelease) continue
                for (bit in block.bits) {
                    if (bit in suspendedOutputs) restorableOutputs.add(bit)
                }
            }
        }

        // ── 解除阻止的输出：按来源配置恢复或保持松开 ──
        val released = suspendedOutputs.filter { it !in blocked }
        for (raw in released) {
            if (raw in restorableOutputs) restoreSuspendedOutput(raw) else dropSuspendedOutput(raw)
            suspendedOutputs.remove(raw)
            restorableOutputs.remove(raw)
        }

        suspendedKeyboardCodes.retainAll(blockedKeyboard)
        if (keyboardState.setBlockedCodes(suspendedKeyboardCodes)) sendKeyboardReport()

        // ── 鼠标手势键位与方向键：由请求状态重新计算有效输出 ──
        refreshMouseGestureOutput()
        refreshDpadAfterBlockChange()
    }

    private fun suspendTrigger(bit: Int, value: Int) {
        if (value <= 0) return
        suspendedTriggerValues[bit] = value
        if (bit == GamepadState.LT) {
            phoneLT = 0
            _gamepadState.value = _gamepadState.value.copy(leftTrigger = 0)
        } else if (bit == GamepadState.RT) {
            phoneRT = 0
            _gamepadState.value = _gamepadState.value.copy(rightTrigger = 0)
        }
    }

    /** 解除阻止时重新按下仍被请求的输出。 */
    private fun restoreSuspendedOutput(raw: Int) {
        if (raw < 0) return // 键盘由 setBlockedCodes 自动恢复
        when (raw) {
            GamepadState.LT, GamepadState.RT -> {
                val value = suspendedTriggerValues.remove(raw) ?: return
                if (raw == GamepadState.LT) {
                    phoneLT = value.toShort()
                    _gamepadState.value = _gamepadState.value.copy(leftTrigger = value)
                } else {
                    phoneRT = value.toShort()
                    _gamepadState.value = _gamepadState.value.copy(rightTrigger = value)
                }
            }
            else -> if (isDirectOrComboRequested(raw)) applyButtonDown(raw)
        }
    }

    /** 关闭「松开后恢复」时，丢弃被强制松开的输出，避免它随阻止解除而重新生效。 */
    private fun dropSuspendedOutput(raw: Int) {
        if (raw < 0) {
            val code = -raw
            keyboardState.releaseCodes(listOf(code), KeyboardSource.VIRTUAL)
            suspendedKeyboardCodes.remove(code)
            return
        }
        when (raw) {
            GamepadState.LT, GamepadState.RT -> {
                suspendedTriggerValues.remove(raw)
                if (raw == GamepadState.LT) {
                    phoneLT = 0
                    _gamepadState.value = _gamepadState.value.copy(leftTrigger = 0)
                } else {
                    phoneRT = 0
                    _gamepadState.value = _gamepadState.value.copy(rightTrigger = 0)
                }
            }
            else -> {
                val direction = dpadDirectionForOutputBit(raw)
                if (direction != 0) _dpadBits = _dpadBits and direction.inv()
                val gestureBit = mouseGestureBitForOutput(raw)
                if (gestureBit != 0) mouseGestureRequested = mouseGestureRequested and gestureBit.inv()
            }
        }
    }

    /** 是否仍被屏幕按钮或组合键请求按下（鼠标手势单独由请求层恢复）。 */
    private fun isDirectOrComboRequested(bit: Int): Boolean {
        if ((directButtons and bit.toUInt()) != 0u) return true
        return phoneComboSequencer.appliedOutputs().contains(bit)
    }

    /** 输出位（DPAD_BIT_*）对应的方向位（DPAD_UP 等）。 */
    private fun dpadDirectionForOutputBit(bit: Int): Int = when (bit) {
        GamepadState.DPAD_BIT_UP -> GamepadState.DPAD_UP
        GamepadState.DPAD_BIT_DOWN -> GamepadState.DPAD_DOWN
        GamepadState.DPAD_BIT_LEFT -> GamepadState.DPAD_LEFT
        GamepadState.DPAD_BIT_RIGHT -> GamepadState.DPAD_RIGHT
        else -> 0
    }

    private fun mouseGestureBitForOutput(bit: Int): Int = when (bit) {
        GamepadState.MOUSE_LMB -> 1
        GamepadState.MOUSE_RMB -> 2
        GamepadState.MOUSE_MMB -> 4
        GamepadState.MOUSE_BACK -> 8
        GamepadState.MOUSE_FORWARD -> 16
        else -> 0
    }

    private fun blockedMouseGestureMask(): Int {
        var mask = 0
        for (gestureBit in intArrayOf(1, 2, 4, 8, 16)) {
            if (isOutputBlocked(mouseOutputBit(gestureBit))) mask = mask or gestureBit
        }
        return mask
    }

    /** 从“手势请求”重新计算有效鼠标键位；阻止期间隐藏，解除后自动恢复。 */
    private fun refreshMouseGestureOutput() {
        val next = mouseGestureRequested and blockedMouseGestureMask().inv()
        val cur = _gamepadState.value.mouseGestureButtons
        if (next == cur) return
        _gamepadState.value = _gamepadState.value.copy(mouseGestureButtons = next)
        if (settings.value.isBluetoothHid) {
            viewModelScope.launch {
                connectionManager.sendMouseReport(
                    button = effectiveMouseButtons().toByte(),
                    dx = 0, dy = 0, wheel = 0, hWheel = 0,
                )
            }
        }
    }

    /** 由当前请求方向重新计算 D-pad 有效值，确保被阻止的方向在阻止期间保持松开。 */
    private fun refreshDpadAfterBlockChange() {
        // 只过滤屏幕侧来源（方向键控件、自定义/按键盘输出）；实体手柄的方向保持原样。
        val phoneBits = filterBlockedDpadMask(
            _dpadBits or dpadHatFromButtonBits(phoneButtons or physicalMappedButtonBits or macroButtons)
        )
        _gamepadState.value = _gamepadState.value.copy(
            dpad = combinedDpadHat(phoneBits or _physicalDpadBits),
        )
    }

    private fun dpadHatFromButtonBits(buttons: UInt): Int {
        var hat = 0
        if ((buttons and GamepadState.DPAD_BIT_UP.toUInt()) != 0u) hat = hat or GamepadState.DPAD_UP
        if ((buttons and GamepadState.DPAD_BIT_DOWN.toUInt()) != 0u) hat = hat or GamepadState.DPAD_DOWN
        if ((buttons and GamepadState.DPAD_BIT_LEFT.toUInt()) != 0u) hat = hat or GamepadState.DPAD_LEFT
        if ((buttons and GamepadState.DPAD_BIT_RIGHT.toUInt()) != 0u) hat = hat or GamepadState.DPAD_RIGHT
        return hat
    }

    /** Applies mapped physical-controller chords, including the continuous per-frame updates. */
    private val physicalComboSequencer = ComboSequencer(viewModelScope) { _, _ ->
        applyPhysicalComboChanges()
    }

    private val _keyboardShiftActive = MutableStateFlow(false)
    val keyboardShiftActive: StateFlow<Boolean> = _keyboardShiftActive.asStateFlow()

    var onHapticFeedbackPress: (() -> Unit)? = null
    var onHapticFeedbackRelease: (() -> Unit)? = null

    /**
     * Home 键长按手势（实体手柄与屏幕按键都算），具体动作由 Activity 结合当前连接模式判断：
     * - 服务未启动：长按 Home 1 秒启动服务；
     * - 服务已启动：长按 Home 5 秒停止服务；
     * - 服务未启动：长按 Home + Select 3 秒切换到蓝牙模式并重新配对。
     */
    var onHomeLongPressStart: (() -> Unit)? = null
    var onHomeLongPressStop: (() -> Unit)? = null
    var onHomeSelectLongPress: (() -> Unit)? = null

    private val homeGestureDetector = HomeGestureDetector(
        scope = viewModelScope,
        isServiceRunning = { connectionState.value.phase != ConnectionPhase.IDLE },
        onStartTriggered = { onHomeLongPressStart?.invoke() },
        onStopTriggered = { onHomeLongPressStop?.invoke() },
        onBluetoothPairTriggered = { onHomeSelectLongPress?.invoke() },
    )

    init {
        connectionManager.onMouseOutputObserved = { button, dx, dy, wheel, pan, source ->
            macroCapture?.onMouseReport(button, dx, dy, wheel, pan, source)
        }
        refreshMacrosAsync()
        // Keep this collector alive independently of the Activity's STARTED state.
        viewModelScope.launch {
            var previousMode = settings.value.connectionMode
            combine(connectionState, settings) { state, config -> state to config }.collect { (_, config) ->
                if (!connectionManager.canForwardExternalInput || config.connectionMode != previousMode) {
                    externalKeyboard.releaseAll()
                    externalMouse.releaseAll()
                    keyboardState.discardPendingReports()
                    inputReports.reset(keyboardState.snapshot())
                }
                previousMode = config.connectionMode
            }
        }
        // ConnectionManager 异步加载持久化设置；在加载完成前 settings 仍是默认值，
        // 若此时初始化会把默认设置写回持久化，覆盖用户配置。故等待加载完成再初始化。
        viewModelScope.launch {
            connectionManager.settingsLoaded.first { it }
            applyInitialSettings()
        }
    }

    private fun applyInitialSettings() {
        _displayMode.value = settings.value.displayMode
        initializeLayouts()
        // 体感处理与连接服务解耦：应用一启动就运行体感循环，未点“启动服务”时
        // 布局里的摇杆/视角显示也能立即跟随手机转动。
        ensureGyroProcessingRunning()
        // 启动时如果外观颜色绑定了LED，立即同步初始LED颜色
        if (settings.value.ledBoundColors.isNotEmpty()) {
            val updated = LedAppearance.applyLedColor(settings.value, 0)
            if (updated != settings.value) {
                connectionManager.updateSettings(updated)
            }
        }
    }

    private fun initializeLayouts() {
        // 布局 JSON/缓存 CRC 的读取放到 IO：冷启动时在主线程解析整套预设会明显拖慢首帧。
        viewModelScope.launch(Dispatchers.IO) {
            val name = settings.value.currentPresetName
            var loaded = layoutRepository.loadPreset(name)
            var fallbackName: String? = null
            if (loaded == null) {
                val presets = layoutRepository.listPresets()
                if (presets.isNotEmpty()) {
                    fallbackName = presets[0]
                    loaded = layoutRepository.loadPreset(presets[0])
                }
            }
            if (loaded != null) {
                _currentPreset.value = loaded
            }
            val fallback = fallbackName
            if (fallback != null) {
                // 设置写入含音频/振动等副作用，保持在主线程执行（与原同步路径一致）。
                withContext(Dispatchers.Main) {
                    connectionManager.updateSettings(
                        settings.value.copy(currentPresetName = fallback)
                    )
                }
            }
            refreshPresetList()
        }
    }

    private fun refreshPresetList() {
        viewModelScope.launch(Dispatchers.IO) {
            _presetInfos.value = layoutRepository.listPresets().map { name ->
                val preset = layoutRepository.loadPreset(name)
                PresetInfo(name = name, buttons = preset?.buttons ?: emptyList())
            }
        }
    }

    // ── 宏库 ──

    fun refreshMacros() {
        _macros.value = macroRepository.listMacros()
    }

    /** 冷启动路径：宏文件扫描放到 IO，避免和布局解析一起阻塞首帧。 */
    private fun refreshMacrosAsync() {
        viewModelScope.launch(Dispatchers.IO) {
            _macros.value = macroRepository.listMacros()
        }
    }

    fun macroById(id: String?): Macro? {
        if (id == null) return null
        _macros.value.firstOrNull { it.id == id }?.let { return it }
        return macroRepository.loadMacro(id)
    }

    fun saveMacro(macro: Macro): Macro {
        val saved = macroRepository.saveMacro(macro)
        refreshMacros()
        return saved
    }

    fun deleteMacro(id: String) {
        macroRepository.deleteMacro(id)
        refreshMacros()
    }

    fun renameMacro(id: String, name: String): Macro? {
        val saved = macroRepository.renameMacro(id, name)
        refreshMacros()
        return saved
    }

    fun importMacro(json: String): Macro {
        val imported = macroRepository.importMacro(json)
        refreshMacros()
        return imported
    }

    // ── 宏录制 ──

    /** 开始采集当前「映射后的最终输出」。返回 false 表示已经在录制。 */
    fun startMacroRecording(): Boolean {
        if (macroCapture?.isActive() == true) return false
        val capture = MacroCapture { currentMacroSample() }
        macroCapture = capture
        capture.start()
        _macroRecording.value = true
        macroCaptureJob?.cancel()
        macroCaptureJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            var next = SystemClock.elapsedRealtime()
            while (isActive && capture.isActive()) {
                capture.tick()
                next += MACRO_SAMPLE_INTERVAL_MS
                val wait = next - SystemClock.elapsedRealtime()
                if (wait > 0) {
                    delay(wait)
                } else {
                    next = SystemClock.elapsedRealtime()
                }
            }
        }
        return true
    }

    fun cancelMacroRecording() {
        macroCaptureJob?.cancel()
        macroCaptureJob = null
        macroCapture?.cancel()
        macroCapture = null
        _macroRecording.value = false
    }

    /** 停止录制并返回未命名的宏；[startMacroRecording] 未调用时返回 null。 */
    fun stopMacroRecording(): Macro? {
        macroCaptureJob?.cancel()
        macroCaptureJob = null
        val macro = macroCapture?.stop()
        macroCapture = null
        _macroRecording.value = false
        return macro
    }

    private fun currentMacroSample(): MacroSample {
        val state = _gamepadState.value
        val leftX = (phoneStickX.toInt() + physicalStickX.toInt() + macroLeftStickX.toInt())
            .coerceIn(-32768, 32767).toShort()
        val leftY = (phoneStickY.toInt() + physicalStickY.toInt() + macroLeftStickY.toInt())
            .coerceIn(-32768, 32767).toShort()
        val rightX = (phoneRStickX.toInt() + physicalRStickX.toInt() + macroRightStickX.toInt())
            .coerceIn(-32768, 32767).toShort()
        val rightY = (phoneRStickY.toInt() + physicalRStickY.toInt() + macroRightStickY.toInt())
            .coerceIn(-32768, 32767).toShort()
        return MacroSample(
            buttons = phoneButtons or physicalMappedButtonBits or macroButtons,
            dpad = currentCombinedDpadHat(),
            leftStickX = leftX,
            leftStickY = leftY,
            rightStickX = rightX,
            rightStickY = rightY,
            leftTrigger = maxOf(phoneLT.toInt(), physicalLeftTriggerAnalog, macroLeftTrigger),
            rightTrigger = maxOf(phoneRT.toInt(), physicalRightTriggerAnalog, macroRightTrigger),
            keyboard = keyboardState.snapshot(),
            mouseButtons = state.mouseButtons or state.mouseGestureButtons or macroMouseButtons,
            touchpadX = state.touchpadX,
            touchpadY = state.touchpadY,
            touchpadTouch = state.touchpadTouch,
            touchpadClick = state.touchpadClick,
            touches = state.touches,
            precisionTouchpad = state.precisionTouchpad,
        )
    }

    // ── 宏播放 ──

    /**
     * 播放一个宏。同一个时刻只播放一个宏；新的播放会先停止并释放上一个宏的输出。
     *
     * [loop] 仅对长按触发的宏按键有意义：[stopMacro] 或松开按键时立即停止。
     * [exclusive] 为 true 时，播放期间其他屏幕/实体手柄/键鼠输入都会被屏蔽。
     */
    fun playMacro(
        macroId: String,
        loop: Boolean = false,
        exclusive: Boolean = false,
        sourceKey: String = "macro",
    ) {
        val macro = macroById(macroId)?.normalized() ?: return
        stopAllMacros()
        macroPlaybackSourceKey = sourceKey
        if (exclusive) {
            macroExclusiveActive = true
            releaseNonMacroInputsForExclusive()
        }
        val token = ++macroPlaybackToken
        _macroPlaying.value = true
        macroPlaybackJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            try {
                do {
                    val start = SystemClock.elapsedRealtime()
                    for (event in macro.events) {
                        val target = start + event.timeMs
                        val wait = target - SystemClock.elapsedRealtime()
                        if (wait > 0) delay(wait)
                        applyMacroEvent(event)
                    }
                    val tail = start + macro.durationMs - SystemClock.elapsedRealtime()
                    if (tail > 0) delay(tail)
                    if (loop && token == macroPlaybackToken) releaseMacroOutputs()
                } while (loop && isActive && token == macroPlaybackToken)
            } finally {
                if (token == macroPlaybackToken) {
                    releaseMacroOutputs()
                    macroExclusiveActive = false
                    _macroPlaying.value = false
                    macroPlaybackJob = null
                    macroPlaybackSourceKey = null
                }
            }
        }
    }

    /** 仅当当前正在播放的宏来自 [sourceKey] 时才停止；用于长按松开。 */
    fun stopMacro(sourceKey: String) {
        if (macroPlaybackSourceKey != sourceKey) return
        stopAllMacros()
    }

    fun stopAllMacros() {
        macroPlaybackToken++
        macroPlaybackJob?.cancel()
        macroPlaybackJob = null
        releaseMacroOutputs()
        macroExclusiveActive = false
        _macroPlaying.value = false
        macroPlaybackSourceKey = null
    }

    private var macroPlaybackSourceKey: String? = null

    private fun applyMacroEvent(event: MacroEvent) {
        when (event.type) {
            MacroEventType.BUTTON -> macroSetButton(event.code, event.pressed)
            MacroEventType.KEY -> {
                if (event.pressed) onKeyDown(event.code, KeyboardSource.MACRO)
                else onKeyUp(event.code, KeyboardSource.MACRO)
            }
            MacroEventType.STICK -> macroSetStick(event.code, event.x, event.y)
            MacroEventType.TRIGGER -> macroSetTrigger(event.code, event.value)
            MacroEventType.MOUSE_BUTTON -> macroSetMouseButton(event.code, event.pressed)
            MacroEventType.MOUSE_MOVE -> macroAddMouseMove(event.dx, event.dy, event.wheel, event.pan)
            MacroEventType.TOUCHPAD -> macroSetTouchpad(event)
        }
    }

    private fun macroSetButton(bit: Int, down: Boolean) {
        val before = macroButtons
        macroButtons = if (down) macroButtons or bit.toUInt() else macroButtons and bit.toUInt().inv()
        if (macroButtons != before) refreshButtonSources()
    }

    /** 按当前所有来源重建手柄键位与方向键，避免宏释放时误松开用户仍按住的键。 */
    private fun refreshButtonSources() {
        val buttons = phoneButtons or physicalMappedButtonBits or macroButtons
        _gamepadState.value = _gamepadState.value.copy(
            buttons = buttons,
            dpad = combinedDpadHat(
                filterBlockedDpadMask(
                    _dpadBits or dpadHatFromButtonBits(buttons)
                )
            ),
        )
    }

    private fun macroSetStick(code: Int, x: Int, y: Int) {
        val sx = x.coerceIn(-32768, 32767).toShort()
        val sy = y.coerceIn(-32768, 32767).toShort()
        if (code == MacroEvent.STICK_LEFT) {
            macroLeftStickX = sx
            macroLeftStickY = sy
        } else {
            macroRightStickX = sx
            macroRightStickY = sy
        }
        refreshStickOutputs()
    }

    private fun refreshStickOutputs() {
        val state = _gamepadState.value
        _gamepadState.value = state.copy(
            leftStickX = (phoneStickX.toInt() + physicalStickX.toInt() + macroLeftStickX.toInt())
                .coerceIn(-32768, 32767).toShort(),
            leftStickY = (phoneStickY.toInt() + physicalStickY.toInt() + macroLeftStickY.toInt())
                .coerceIn(-32768, 32767).toShort(),
            rightStickX = (phoneRStickX.toInt() + physicalRStickX.toInt() + macroRightStickX.toInt())
                .coerceIn(-32768, 32767).toShort(),
            rightStickY = (phoneRStickY.toInt() + physicalRStickY.toInt() + macroRightStickY.toInt())
                .coerceIn(-32768, 32767).toShort(),
        )
        publishStickOutput()
    }

    private fun macroSetTrigger(code: Int, value: Int) {
        val v = value.coerceIn(0, 255)
        if (code == MacroEvent.TRIGGER_LEFT) {
            macroLeftTrigger = v
            _gamepadState.value = _gamepadState.value.copy(
                leftTrigger = maxOf(phoneLT.toInt(), physicalLeftTriggerAnalog, macroLeftTrigger),
            )
        } else {
            macroRightTrigger = v
            _gamepadState.value = _gamepadState.value.copy(
                rightTrigger = maxOf(phoneRT.toInt(), physicalRightTriggerAnalog, macroRightTrigger),
            )
        }
    }

    private fun macroSetMouseButton(mask: Int, down: Boolean) {
        macroMouseButtons = if (down) macroMouseButtons or mask else macroMouseButtons and mask.inv()
        var newMouse = if (down) {
            _gamepadState.value.mouseButtons or mask
        } else {
            _gamepadState.value.mouseButtons and mask.inv()
        }
        // 仍由屏幕按钮 / 实体手柄映射 / 其他宏事件按住的键保持不变。
        val requestedPhone = (phoneButtons and MOUSE_OUTPUT_BITS.toUInt()).toInt()
        newMouse = newMouse or requestedPhone or physicalMappedMouseButtons or macroMouseButtons
        _gamepadState.value = _gamepadState.value.copy(mouseButtons = newMouse)
        if (settings.value.isBluetoothHid) {
            viewModelScope.launch {
                connectionManager.sendMouseReport(
                    button = effectiveMouseButtons(newMouse).toByte(),
                    dx = 0, dy = 0, wheel = 0, hWheel = 0,
                )
            }
        }
    }

    private fun macroAddMouseMove(dx: Int, dy: Int, wheel: Int, pan: Int) {
        if (dx == 0 && dy == 0 && wheel == 0 && pan == 0) return
        val state = _gamepadState.value
        _gamepadState.value = state.copy(
            mouseDx = (state.mouseDx.toInt() + dx).coerceIn(-32768, 32767).toShort(),
            mouseDy = (state.mouseDy.toInt() + dy).coerceIn(-32768, 32767).toShort(),
            mouseWheel = (state.mouseWheel.toInt() + wheel).coerceIn(-32768, 32767).toShort(),
            mousePan = (state.mousePan.toInt() + pan).coerceIn(-32768, 32767).toShort(),
        )
    }

    private fun macroSetTouchpad(event: MacroEvent) {
        macroTouchpadActive = true
        if (event.precision) {
            _gamepadState.value = _gamepadState.value.copy(
                precisionTouchpad = PrecisionTouchpadState(
                    contacts = event.contacts.map {
                        PrecisionTouchpadContact(id = it.id, x = it.x, y = it.y)
                    },
                    buttons = event.precisionButtons and 0x1F,
                ),
                touchpadX = event.x,
                touchpadY = event.y,
                touchpadTouch = event.touch,
                touchpadClick = event.click,
            )
        } else {
            _gamepadState.value = _gamepadState.value.copy(
                precisionTouchpad = null,
                touchpadX = event.x,
                touchpadY = event.y,
                touchpadTouch = event.touch,
                touchpadClick = event.click,
                touches = event.contacts.map {
                    TouchPoint(id = it.id, x = it.x, y = it.y, active = true)
                },
            )
        }
    }

    private fun releaseMacroOutputs() {
        macroButtons = 0u
        macroLeftStickX = 0
        macroLeftStickY = 0
        macroRightStickX = 0
        macroRightStickY = 0
        macroLeftTrigger = 0
        macroRightTrigger = 0
        macroMouseButtons = 0
        val hadTouchpad = macroTouchpadActive
        macroTouchpadActive = false
        keyboardState.releaseCodes(
            macroHeldKeyCodes(),
            KeyboardSource.MACRO,
        )
        sendKeyboardReport()
        val state = _gamepadState.value
        val remainingMouse = ((phoneButtons and MOUSE_OUTPUT_BITS.toUInt()).toInt() or
            physicalMappedMouseButtons or macroMouseButtons)
        val remainingButtons = phoneButtons or physicalMappedButtonBits
        _gamepadState.value = state.copy(
            buttons = remainingButtons,
            dpad = combinedDpadHat(
                filterBlockedDpadMask(
                    _dpadBits or dpadHatFromButtonBits(remainingButtons)
                )
            ),
            mouseButtons = remainingMouse,
            leftStickX = (phoneStickX.toInt() + physicalStickX.toInt()).coerceIn(-32768, 32767).toShort(),
            leftStickY = (phoneStickY.toInt() + physicalStickY.toInt()).coerceIn(-32768, 32767).toShort(),
            rightStickX = (phoneRStickX.toInt() + physicalRStickX.toInt()).coerceIn(-32768, 32767).toShort(),
            rightStickY = (phoneRStickY.toInt() + physicalRStickY.toInt()).coerceIn(-32768, 32767).toShort(),
            leftTrigger = maxOf(phoneLT.toInt(), physicalLeftTriggerAnalog),
            rightTrigger = maxOf(phoneRT.toInt(), physicalRightTriggerAnalog),
            precisionTouchpad = if (hadTouchpad) null else state.precisionTouchpad,
            touchpadX = if (hadTouchpad) 0 else state.touchpadX,
            touchpadY = if (hadTouchpad) 0 else state.touchpadY,
            touchpadTouch = if (hadTouchpad) false else state.touchpadTouch,
            touchpadClick = if (hadTouchpad) false else state.touchpadClick,
            touches = if (hadTouchpad) emptyList() else state.touches,
        )
        publishStickOutput()
        if (settings.value.isBluetoothHid) {
            viewModelScope.launch {
                connectionManager.sendMouseReport(
                    button = effectiveMouseButtons().toByte(),
                    dx = 0, dy = 0, wheel = 0, hWheel = 0,
                )
            }
        }
    }

    private fun macroHeldKeyCodes(): Set<Int> {
        val report = keyboardState.snapshot()
        return buildSet {
            report.keys.forEach { add(it) }
            for (i in 0..7) {
                if (report.modifier and (1 shl i) != 0) add(0xE0 + i)
            }
        }
    }

    /**
     * 独占宏开始前清空用户与实体手柄已产生的输出，避免宏播放期间残留旧按键。
     * 只清空输入源状态，不触碰刚启动的宏层。
     */
    private fun releaseNonMacroInputsForExclusive() {
        phoneComboSequencer.releaseAll()
        physicalComboSequencer.releaseAll()
        directButtons = 0u
        phoneButtons = 0u
        _dpadBits = 0
        physicalMappedButtonBits = 0u
        physicalMappedMouseButtons = 0
        physicalLeftTriggerAnalog = 0
        physicalRightTriggerAnalog = 0
        physicalStickX = 0
        physicalStickY = 0
        physicalRStickX = 0
        physicalRStickY = 0
        phoneStickX = 0
        phoneStickY = 0
        phoneRStickX = 0
        phoneRStickY = 0
        phoneLT = 0
        phoneRT = 0
        phoneTouches = emptyList()
        _physicalDpadBits = 0
        mouseGestureRequested = 0
        macroTouchpadActive = false
        keyboardState.clear()
        sendKeyboardReport()
        _gamepadState.value = _gamepadState.value.copy(
            buttons = 0u,
            dpad = 0,
            mouseButtons = 0,
            mouseGestureButtons = 0,
            leftStickX = 0,
            leftStickY = 0,
            rightStickX = 0,
            rightStickY = 0,
            leftTrigger = 0,
            rightTrigger = 0,
            touchpadX = 0,
            touchpadY = 0,
            touchpadTouch = false,
            touchpadClick = false,
            touches = emptyList(),
            precisionTouchpad = null,
        )
        publishStickOutput()
    }

    fun isBuiltInPreset(name: String): Boolean = layoutRepository.isBuiltInPreset(name)

    /**
     * 将指定内置预设恢复为出厂内置内容，覆盖用户此前的修改。
     * 若当前正选中该预设，则同步刷新界面上的布局。
     */
    fun restoreBuiltInPreset(name: String): LayoutPreset? {
        val fresh = layoutRepository.reloadBuiltInPreset(name) ?: return null
        layoutRepository.savePreset(name, fresh)
        refreshPresetList()
        if (settings.value.currentPresetName == name) {
            _currentPreset.value = fresh
        }
        return fresh
    }

    fun loadPreset(name: String): Boolean {
        val loaded = layoutRepository.loadPreset(name) ?: return false
        clearAllKeyBlocks()
        _currentPreset.value = loaded
        connectionManager.updateSettings(settings.value.copy(currentPresetName = name))
        return true
    }

    fun savePreset(name: String, preset: LayoutPreset) {
        val existingPresets = layoutRepository.listPresets()
        var finalName = name
        if (finalName in existingPresets) {
            var suffix = 1
            while ("${finalName}_${suffix}" in existingPresets) suffix++
            finalName = "${finalName}_${suffix}"
        }
        _currentPreset.value = preset
        layoutRepository.savePreset(finalName, preset)
        connectionManager.updateSettings(settings.value.copy(currentPresetName = finalName))
        refreshPresetList()
    }

    fun saveCurrentPreset(preset: LayoutPreset) {
        val name = settings.value.currentPresetName
        _currentPreset.value = preset
        layoutRepository.savePreset(name, preset)
        refreshPresetList()
    }

    fun deletePreset(name: String) {
        if (layoutRepository.isBuiltInPreset(name)) return
        layoutRepository.deletePreset(name)
        refreshPresetList()
        val current = settings.value.currentPresetName
        if (current == name) {
            val presets = layoutRepository.listPresets()
            if (presets.isNotEmpty()) {
                loadPreset(presets[0])
            }
        }
    }

    fun renamePreset(oldName: String, newName: String) {
        if (layoutRepository.isBuiltInPreset(oldName)) return
        layoutRepository.renamePreset(oldName, newName)
        refreshPresetList()
        if (settings.value.currentPresetName == oldName) {
            connectionManager.updateSettings(settings.value.copy(currentPresetName = newName))
        }
    }

    /** 保存长按拖动后的布局顺序；当前布局及其设置不受影响。 */
    fun reorderPresets(orderedNames: List<String>) {
        layoutRepository.reorderPresets(orderedNames)
        refreshPresetList()
    }

    fun updatePresetButtons(preset: LayoutPreset) {
        val wasTouchpadMouse = _currentPreset.value.touchpadSettings?.isMouse == true
        _currentPreset.value = preset
        val isTouchpadMouse = preset.touchpadSettings?.isMouse == true
        if (wasTouchpadMouse != isTouchpadMouse) {
            releasePhysicalTouchpadGestures()
            physicalTouchpadMouseActive = isTouchpadMouse
        }
    }

    fun applyLayoutGyroSettings(preset: LayoutPreset) {
        // 切换布局时旧 View 会被销毁，若陀螺仪激活按钮正被按住，其抬起事件不会再到达，
        // 计数器会泄漏并让陀螺仪一直处于激活状态，故在应用新布局时归零。
        _gyroActivateCount = 0
        updateGyroOverrideFromCount()
        preset.gyroOrientation?.let {
            currentPresetGyroOrientation = it
        }
        preset.gyroActivateMode?.let {
            val updated = settings.value.copy(gyroActivateMode = it)
            connectionManager.updateSettings(updated)
        }
        preset.gyroMode?.let {
            val updated = settings.value.copy(gyroMode = it)
            connectionManager.updateSettings(updated)
        }
        preset.gyroModeSensitivity?.let {
            val updated = settings.value.copy(gyroModeSensitivity = it)
            connectionManager.updateSettings(updated)
        }
        preset.gyroDeadZone?.let {
            val updated = settings.value.copy(gyroDeadZone = it)
            connectionManager.updateSettings(updated)
        }
        preset.gyroReverseDeadZone?.let {
            val updated = settings.value.copy(gyroReverseDeadZone = it)
            connectionManager.updateSettings(updated)
        }
        if (settings.value.gyroStickCurve != preset.gyroStickCurve) {
            connectionManager.updateSettings(settings.value.copy(gyroStickCurve = preset.gyroStickCurve))
        }
        // 预设可能刚刚打开了体感映射（例如切换到“陀螺仪转鼠标”布局），
        // 此处确保体感循环已启动，无需用户再点一次“启动服务”。
        ensureGyroProcessingRunning()
    }

    fun setSelectedButtonId(id: String?) {
        _selectedButtonId.value = id
    }

    fun updateDisplayMode(mode: DisplayMode) {
        connectionManager.updateSettings(settings.value.copy(displayMode = mode))
        _displayMode.value = mode
    }

    fun updateConnectionMode(mode: ConnectionMode) {
        externalKeyboard.releaseAll()
        externalMouse.releaseAll()
        keyboardState.discardPendingReports()
        inputReports.reset(keyboardState.snapshot())
        connectionManager.updateSettings(settings.value.copy(connectionMode = mode))
    }

    /**
     * Handles the AOA attach intent. If the phone is idle (or already in USB
     * mode) the service is brought up and the accessory is handed to
     * [ConnectionManager]. The PC only sends the AOA START handshake when the
     * user chose the AOA card, so switching an idle phone into USB mode here is
     * the expected plug-and-play behaviour; a running WiFi/Bluetooth/Local
     * session is left alone.
     */
    fun onAoaAccessoryAttached(accessory: android.hardware.usb.UsbAccessory) {
        val phase = connectionState.value.phase
        if (phase != ConnectionPhase.IDLE) {
            // A running ADB or WiFi/Bluetooth/Local service owns the session;
            // only hand the accessory to an already-running USB/AOA service.
            if (settings.value.connectionMode == ConnectionMode.USB &&
                settings.value.usbTransport == UsbTransport.AOA
            ) {
                connectionManager.onAoaAccessoryAttached(accessory)
            }
            return
        }

        // The PC explicitly started AOA, so switch an idle phone to the AOA
        // transport and bring the service up.
        if (settings.value.connectionMode != ConnectionMode.USB) {
            updateConnectionMode(ConnectionMode.USB)
        }
        if (settings.value.usbTransport != UsbTransport.AOA) {
            updateUsbTransport(UsbTransport.AOA)
        }
        startServer()
        connectionManager.onAoaAccessoryAttached(accessory)
    }

    fun updateUsbTransport(transport: UsbTransport) {
        connectionManager.updateSettings(settings.value.copy(usbTransport = transport))
    }

    fun updateBluetoothTransport(transport: BluetoothTransport) {
        connectionManager.updateSettings(settings.value.copy(bluetoothTransport = transport))
    }

    fun updateControlType(type: com.zyz4.gkme.model.ControlType) {
        connectionManager.updateSettings(settings.value.copy(controlType = type))
    }

    fun updatePollingRate(rate: Int) {
        connectionManager.updateSettings(settings.value.copy(pollingRate = rate))
    }

    fun updateAutoStartEnabled(enabled: Boolean) {
        connectionManager.updateSettings(settings.value.copy(autoStartEnabled = enabled))
    }

    fun updateTargetPlatform(platform: TargetPlatform) {
        connectionManager.updateSettings(settings.value.copy(targetPlatform = platform))
    }

    fun switchTargetPlatform(platform: TargetPlatform) {
        connectionManager.switchTargetPlatform(platform)
    }

    fun updateVirtualGamepadType(type: VirtualGamepadType) {
        connectionManager.updateSettings(settings.value.copy(virtualGamepadType = type))
    }

    fun createDefaultLayout(): LayoutPreset {
        return LayoutPreset()
    }

    fun getServerIp(): String = connectionManager.getAllLocalIpAddresses().joinToString("\n")

    fun getServerIpFirst(): String = connectionManager.getServerIp()

    fun unpairDevice(onComplete: (() -> Unit)? = null) {
        connectionManager.unpairDevice(onComplete)
    }

    fun updateEditMode(enabled: Boolean) {
        connectionManager.updateSettings(settings.value.copy(isEditMode = enabled))
    }

    fun updateVibrationPressType(type: VibrationType) {
        connectionManager.updateSettings(settings.value.copy(vibrationPressType = type))
    }

    fun updateVibrationReleaseType(type: VibrationType) {
        connectionManager.updateSettings(settings.value.copy(vibrationReleaseType = type))
    }

    fun updateVibrationPressViewEffect(effect: HapticEffect) {
        connectionManager.updateSettings(settings.value.copy(vibrationPressViewEffect = effect))
    }

    fun updateVibrationReleaseViewEffect(effect: HapticEffect) {
        connectionManager.updateSettings(settings.value.copy(vibrationReleaseViewEffect = effect))
    }

    fun updateVibrationPressDuration(duration: Int) {
        connectionManager.updateSettings(settings.value.copy(vibrationPressDuration = duration))
    }

    fun updateVibrationReleaseDuration(duration: Int) {
        connectionManager.updateSettings(settings.value.copy(vibrationReleaseDuration = duration))
    }

    fun updateVibrationPressIntensity(intensity: Int) {
        connectionManager.updateSettings(settings.value.copy(vibrationPressIntensity = intensity))
    }

    fun updateVibrationReleaseIntensity(intensity: Int) {
        connectionManager.updateSettings(settings.value.copy(vibrationReleaseIntensity = intensity))
    }

    fun updateVibrationPressFrequency(frequency: Int) {
        connectionManager.updateSettings(settings.value.copy(vibrationPressFrequency = frequency))
    }

    fun updateVibrationReleaseFrequency(frequency: Int) {
        connectionManager.updateSettings(settings.value.copy(vibrationReleaseFrequency = frequency))
    }

    fun updateGameVibrationDevice(device: VibrationDevice) {
        val updated = if (_physicalControllerConnected.value) {
            settings.value.copy(gameVibrationDeviceConnected = device)
        } else {
            settings.value.copy(gameVibrationDevice = device)
        }
        connectionManager.updateSettings(updated)
    }

    fun updateSwapPhoneMotors(enabled: Boolean) {
        connectionManager.updateSettings(settings.value.copy(swapPhoneMotors = enabled))
    }

    fun updateSwapControllerMotors(enabled: Boolean) {
        connectionManager.updateSettings(settings.value.copy(swapControllerMotors = enabled))
    }

    fun updateHdVibrationEnabled(enabled: Boolean) {
        connectionManager.updateSettings(settings.value.copy(hdVibrationEnabled = enabled))
    }

    /**
     * Selects the gyro source for the active set (connected or disconnected), writing only
     * to that set so the two are remembered independently.
     */
    fun updateGyroSource(source: GyroSource) {
        val connected = _physicalControllerConnected.value
        val cur = settings.value
        val updated = when (source.type) {
            GyroSourceType.CONTROLLER -> if (connected) cur.copy(
                gyroEnabledConnected = true,
                controllerGyroEnabledConnected = true,
                gyroControllerIndexConnected = source.controllerIndex,
            ) else cur.copy(
                gyroEnabled = true,
                controllerGyroEnabled = true,
                gyroControllerIndex = source.controllerIndex,
            )
            GyroSourceType.PHONE -> if (connected) cur.copy(
                gyroEnabledConnected = true,
                controllerGyroEnabledConnected = false,
            ) else cur.copy(
                gyroEnabled = true,
                controllerGyroEnabled = false,
            )
            GyroSourceType.NONE -> if (connected) cur.copy(
                gyroEnabledConnected = false,
                controllerGyroEnabledConnected = false,
            ) else cur.copy(
                gyroEnabled = false,
                controllerGyroEnabled = false,
            )
        }
        connectionManager.updateSettings(updated)
        refreshGyroLoops(updated, connected)
    }

    private fun refreshGyroLoops(s: AppSettings, connected: Boolean) {
        if (s.gyroMasterEnabledFor(connected) || s.gyroMode != GyroMode.NONE) {
            startSensorDisplay()
            if (s.connectionMode == ConnectionMode.WIFI ||
                s.connectionMode == ConnectionMode.BLUETOOTH ||
                s.connectionMode == ConnectionMode.USB ||
                s.connectionMode == ConnectionMode.LOCAL
            ) {
                startSensorSendLoop()
            }
        } else {
            stopSensorDisplay()
            sendJob?.cancel()
            _gamepadState.value = _gamepadState.value.copy(
                gyroX = 0f, gyroY = 0f, gyroZ = 0f,
                accelX = 0f, accelY = 0f, accelZ = 0f,
            )
            startPeriodicSendLoop()
        }
    }

    fun updateKeepScreenOn(enabled: Boolean) {
        connectionManager.updateSettings(settings.value.copy(keepScreenOn = enabled))
    }

    fun updateFloatingOpacity(opacity: Int) {
        connectionManager.updateSettings(settings.value.copy(floatingOpacity = opacity.coerceIn(0, 100)))
    }

    fun updateAutoEnterFloating(enabled: Boolean) {
        connectionManager.updateSettings(settings.value.copy(autoEnterFloating = enabled))
    }

    fun updateSettingsButtonFourWay(fourWay: Boolean) {
        if (settings.value.settingsButtonFourWay == fourWay) return
        connectionManager.updateSettings(settings.value.copy(settingsButtonFourWay = fourWay))
    }

    fun updateSettingsButtonAction(direction: SettingsButtonDirection, action: SettingsButtonAction) {
        val current = settings.value.settingsButtonActions
        val updated = current.toMutableMap()
        if (action == SettingsButtonAction.NONE) updated.remove(direction) else updated[direction] = action
        if (updated == current) return
        connectionManager.updateSettings(settings.value.copy(settingsButtonActions = updated.toMap()))
    }

    // ── Physical-controller remapping ──

    fun updateGyroOrientation(orientation: GyroOrientation) {
        val updated = settings.value.copy(gyroOrientation = orientation)
        connectionManager.updateSettings(updated)
        if (currentPresetGyroOrientation == null) {
            sensorHandler.gyroOrientation = orientation
        }
    }

    fun updateGyroMode(mode: GyroMode) {
        val updated = settings.value.copy(gyroMode = mode)
        connectionManager.updateSettings(updated)
        if (settings.value.connectionMode == ConnectionMode.WIFI ||
            settings.value.connectionMode == ConnectionMode.BLUETOOTH ||
            settings.value.connectionMode == ConnectionMode.USB ||
            settings.value.connectionMode == ConnectionMode.LOCAL
        ) {
            if (mode != GyroMode.NONE || settings.value.gyroMasterEnabledFor(_physicalControllerConnected.value)) {
                startSensorSendLoop()
            } else {
                sendJob?.cancel()
                startPeriodicSendLoop()
            }
        }
    }

    fun updateGyroBaseDirection(direction: GyroBaseDirection) {
        val updated = settings.value.copy(gyroBaseDirection = direction)
        connectionManager.updateSettings(updated)
    }

    fun updateGyroCoordinateSystem(coordinateSystem: GyroCoordinateSystem) {
        val updated = settings.value.copy(gyroCoordinateSystem = coordinateSystem)
        connectionManager.updateSettings(updated)
    }

    fun updateGyroModeSensitivity(value: Int) {
        val updated = settings.value.copy(gyroModeSensitivity = value)
        connectionManager.updateSettings(updated)
    }

    fun updateGyroDeadZone(value: Int) {
        val updated = settings.value.copy(gyroDeadZone = value)
        connectionManager.updateSettings(updated)
    }

    fun updateGyroReverseDeadZone(value: Int) {
        val updated = settings.value.copy(gyroReverseDeadZone = value)
        connectionManager.updateSettings(updated)
    }

    fun updateGyroStickCurve(curve: List<Float>?) {
        val updated = settings.value.copy(gyroStickCurve = curve)
        connectionManager.updateSettings(updated)
    }

    fun updateGyroActivateMode(mode: GyroActivateMode) {
        val updated = settings.value.copy(gyroActivateMode = mode)
        connectionManager.updateSettings(updated)
        if (mode == GyroActivateMode.ALWAYS) {
            _gyroActivateCount = 0
            updateGyroOverrideFromCount()
        }
    }

    fun onGyroActivateButtonDown() {
        _gyroActivateCount = _gyroActivateCount + 1
        updateGyroOverrideFromCount()
    }

    fun onGyroActivateButtonUp() {
        _gyroActivateCount = maxOf(0, _gyroActivateCount - 1)
        updateGyroOverrideFromCount()
    }

    fun updateInputControllerIndex(index: Int) {
        connectionManager.updateSettings(settings.value.copy(inputControllerIndex = index))
    }

    fun updateControllerDriver(driver: ControllerDriver) {
        connectionManager.updateSettings(settings.value.copy(controllerDriver = driver))
    }

    fun updateVoiceCoilDevice(device: AudioDevice) {
        val updated = if (_physicalControllerConnected.value) {
            settings.value.copy(voiceCoilDeviceConnected = device)
        } else {
            settings.value.copy(voiceCoilDevice = device)
        }
        connectionManager.updateSettings(updated)
    }

    fun updateSwapVoiceCoilMotors(enabled: Boolean) {
        connectionManager.updateSettings(settings.value.copy(swapVoiceCoilMotors = enabled))
    }

    fun updateAdaptiveTriggerDevice(device: com.zyz4.gkme.model.AdaptiveTriggerDevice) {
        val updated = if (_physicalControllerConnected.value) {
            settings.value.copy(adaptiveTriggerDeviceConnected = device)
        } else {
            settings.value.copy(adaptiveTriggerDevice = device)
        }
        connectionManager.updateSettings(updated)
    }

    fun updateSwapAdaptiveTriggers(enabled: Boolean) {
        connectionManager.updateSettings(settings.value.copy(swapAdaptiveTriggers = enabled))
    }

    fun updateControllerAudioDevice(device: AudioDevice) {
        connectionManager.updateSettings(settings.value.copy(controllerAudioDevice = device))
    }

    fun updateForwardMicrophone(enabled: Boolean) {
        connectionManager.updateSettings(settings.value.copy(forwardMicrophone = enabled))
    }

    // ── Appearance updates ──
    fun updateAppearance(transform: (AppSettings) -> AppSettings) {
        connectionManager.updateSettings(transform(settings.value))
    }

    /** 外观绑定使用的当前 LED 颜色：拟真颜色也会直接写入 [ledState]。 */
    val appearanceLedColor: Int
        get() = ledState.value.color

    /** 把当前 LED 颜色叠加到外观设置上（只影响渲染，不写入持久化设置）。 */
    fun withEffectiveAppearance(base: AppSettings): AppSettings {
        if (!simulatedLedActive.value || base.ledBoundColors.isEmpty()) return base
        return LedAppearance.applyLedColor(base, ledState.value.color)
    }

    /** Pushes the live controller LED color into every appearance field bound to it. */
    fun applyLedColorToAppearance(ledColor: Int) {
        val current = settings.value
        if (current.ledBoundColors.isEmpty()) return
        val updated = LedAppearance.applyLedColor(current, ledColor)
        if (updated != current) updateAppearance { updated }
    }

    fun onPhysicalControllerInput(
        buttons: UInt,
        leftStickX: Short, leftStickY: Short,
        rightStickX: Short, rightStickY: Short,
        leftTrigger: Int, rightTrigger: Int,
        dpad: Int,
        touchpadX: Float = 0f, touchpadY: Float = 0f,
        touchpadTouch: Boolean = false,
        touchpadClick: Boolean = false,
        touches: List<TouchPoint> = emptyList(),
    ) {
        homeGestureDetector.setHomePressed(
            HOME_SOURCE_PHYSICAL,
            (buttons.toInt() and GamepadState.HOME) != 0,
        )
        homeGestureDetector.setSelectPressed(
            HOME_SOURCE_PHYSICAL,
            (buttons.toInt() and GamepadState.SELECT) != 0,
        )
        if (macroExclusiveActive) return

        val tx = (touchpadX * 1919).toInt().coerceIn(0, 1919)
        val ty = (touchpadY * 942).toInt().coerceIn(0, 942)
        val hasPhoneTouch = phoneTouches.any { it.active }
        val hasPhoneLT = phoneLT.toInt() > 0
        val hasPhoneRT = phoneRT.toInt() > 0
        val previousPhysicalMouse = physicalMappedMouseButtons
        val stickPreset = _currentPreset.value
        val leftSettings = stickPreset.leftStickSettings
        val rightSettings = stickPreset.rightStickSettings
        val touchpadSettings = stickPreset.touchpadSettings
        val touchpadMouse = touchpadSettings?.isMouse == true
        val (shapedLx, shapedLy) = shapePhysicalStick(leftSettings, leftStickX, leftStickY)
        val (shapedRx, shapedRy) = shapePhysicalStick(rightSettings, rightStickX, rightStickY)
        applyPhysicalMappings(
            buttons, leftTrigger, rightTrigger,
            shapedLx, shapedLy, shapedRx, shapedRy, touchpadTouch,
        )
        // 摇杆映射发生在塑形之后：可交叉到另一侧摇杆、改作 4/8 向按钮或鼠标。
        // 鼠标灵敏度按各自摇杆的配置叠加到归一化速度上。
        val routed = PhysicalStickRouting.route(
            leftSettings?.mode, shapedLx, shapedLy,
            rightSettings?.mode, shapedRx, shapedRy,
            leftSettings?.mouseSensitivityScale ?: 1f,
            rightSettings?.mouseSensitivityScale ?: 1f,
        )
        applyPhysicalStickDirections(leftSettings, shapedLx, shapedLy, rightSettings, shapedRx, shapedRy)
        // 触摸板映射：原生模式原样透传坐标/触点；鼠标模式把手势转换成鼠标事件，
        // 同时不再把原始触点写进 GamepadState（避免游戏同时收到触摸与鼠标）。
        if (touchpadMouse) {
            applyPhysicalTouchpadGestures(touchpadSettings!!, touches)
        } else if (physicalTouchpadMouseActive) {
            releasePhysicalTouchpadGestures()
        }
        physicalTouchpadMouseActive = touchpadMouse
        val mouseButtonsChanged = physicalMappedMouseButtons != previousPhysicalMouse
        val combinedMouseButtons =
            ((_gamepadState.value.mouseButtons and previousPhysicalMouse.inv()) or physicalMappedMouseButtons or macroMouseButtons)
        val hatValue = currentCombinedDpadHat()

        _gamepadState.value = _gamepadState.value.copy(
            buttons = phoneButtons or physicalMappedButtonBits or macroButtons,
            mouseButtons = combinedMouseButtons,
            leftStickX = (phoneStickX.toInt() + routed.leftX + macroLeftStickX.toInt()).coerceIn(-32768, 32767).toShort(),
            leftStickY = (phoneStickY.toInt() + routed.leftY + macroLeftStickY.toInt()).coerceIn(-32768, 32767).toShort(),
            rightStickX = (phoneRStickX.toInt() + routed.rightX + macroRightStickX.toInt()).coerceIn(-32768, 32767).toShort(),
            rightStickY = (phoneRStickY.toInt() + routed.rightY + macroRightStickY.toInt()).coerceIn(-32768, 32767).toShort(),
            leftTrigger = if (hasPhoneLT) maxOf(phoneLT.toInt(), physicalLeftTriggerAnalog, macroLeftTrigger) else maxOf(physicalLeftTriggerAnalog, macroLeftTrigger),
            rightTrigger = if (hasPhoneRT) maxOf(phoneRT.toInt(), physicalRightTriggerAnalog, macroRightTrigger) else maxOf(physicalRightTriggerAnalog, macroRightTrigger),
            dpad = hatValue,
            touchpadX = when {
                hasPhoneTouch -> _gamepadState.value.touchpadX
                touchpadMouse -> 0
                else -> tx
            },
            touchpadY = when {
                hasPhoneTouch -> _gamepadState.value.touchpadY
                touchpadMouse -> 0
                else -> ty
            },
            touchpadTouch = when {
                hasPhoneTouch -> _gamepadState.value.touchpadTouch
                touchpadMouse -> false
                else -> touchpadTouch
            },
            touchpadClick = touchpadClick || hasPhoneTouch,
            touches = when {
                hasPhoneTouch -> phoneTouches
                touchpadMouse -> emptyList()
                else -> touches
            },
        )
        physicalStickX = routed.leftX.toShort()
        physicalStickY = routed.leftY.toShort()
        physicalRStickX = routed.rightX.toShort()
        physicalRStickY = routed.rightY.toShort()
        physicalStickMouseX = routed.mouseX
        physicalStickMouseY = routed.mouseY
        // 屏幕摇杆立即跟随实体手柄；发送循环可能尚未运行（服务未启动）或体感
        // 模式不同步，因此这里不等下一次发送周期。
        publishStickOutput()
        if (mouseButtonsChanged && settings.value.isBluetoothHid) {
            viewModelScope.launch {
                connectionManager.sendMouseReport(
                    button = effectiveMouseButtons(combinedMouseButtons).toByte(),
                    dx = 0, dy = 0, wheel = 0, hWheel = 0,
                )
            }
        }
    }

    /**
     * Applies the per-layout dead zone / anti dead zone / curve to a raw physical stick vector.
     *
     * 塑形与「摇杆映射模式」无关：只要配置了死区/反死区/曲线，无论映射到摇杆、鼠标还是
     * 4/8 向按钮都先套用同一套塑形，再把结果交给路由。只有塑形参数全部为默认值时才原样
     * 透传（保持旧预设的手感）。
     */
    private fun shapePhysicalStick(
        settings: com.zyz4.gkme.model.PhysicalStickSettings?,
        x: Short,
        y: Short,
    ): Pair<Int, Int> {
        if (settings == null) return x.toInt() to y.toInt()
        if (StickShaping.isDefault(settings.deadZone, settings.reverseDeadZone, settings.curve)) {
            return x.toInt() to y.toInt()
        }
        val (sx, sy) = StickShaping.apply(
            x.toFloat(), y.toFloat(), PHYSICAL_STICK_FULL_SCALE,
            settings.deadZone, settings.reverseDeadZone, settings.curve,
        )
        return sx.toInt() to sy.toInt()
    }

    /**
     * 4 / 8 向按钮模式：把当前方向的方向输出交给共享的组合键序列器。
     *
     * 每根摇杆使用独立的 source key，并且每个 source 在方向切换时一次性把目标从「旧方向
     * 的输出」替换为「新方向的输出」，因此两个方向的输出有重叠时也不会互相取消。
     * 不在 4/8 向模式时目标为空，会释放该摇杆此前按下的方向输出。
     */
    private fun applyPhysicalStickDirections(
        leftSettings: PhysicalStickSettings?,
        leftX: Int, leftY: Int,
        rightSettings: PhysicalStickSettings?,
        rightX: Int, rightY: Int,
    ) {
        applyStickDirection(PHYSICAL_LEFT_STICK_SOURCE, leftSettings, leftX, leftY)
        applyStickDirection(PHYSICAL_RIGHT_STICK_SOURCE, rightSettings, rightX, rightY)
    }

    private fun applyStickDirection(
        source: String,
        settings: PhysicalStickSettings?,
        x: Int,
        y: Int,
    ) {
        val direction = PhysicalStickRouting.directionOf(settings?.mode, x, y)
        val target = if (direction == null) {
            PhysicalStickDirectionSettings()
        } else {
            settings!!.directionAt(direction)
        }
        physicalComboSequencer.setTarget(
            source,
            target.outputs,
            target.comboTiming,
            target.comboIntervalMs,
        )
    }

    /**
     * 把鼠标模式摇杆的速度按时间积分成鼠标位移。
     *
     * `physicalStickMouseX/Y` 已包含各自的「鼠标灵敏度」倍率（见
     * [PhysicalStickRouting.route]）。[onPhysicalControllerInput] 只在控制器状态变化时回调，
     * 摇杆保持不动时不会继续触发，所以位移必须在发送循环里按帧计算。累加器保留不足 1px
     * 的余量，避免低速时丢步。
     */
    private fun applyPhysicalStickMouse() {
        val now = System.nanoTime()
        val dt = if (lastPhysicalStickMouseNanos == 0L) 0f else
            ((now - lastPhysicalStickMouseNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
        lastPhysicalStickMouseNanos = now
        val sx = physicalStickMouseX
        val sy = physicalStickMouseY
        if (sx == 0f && sy == 0f) {
            physicalStickMouseAccumX = 0f
            physicalStickMouseAccumY = 0f
            return
        }
        if (dt <= 0f) return
        physicalStickMouseAccumX += sx * PHYSICAL_STICK_MOUSE_SPEED_PX_PER_SEC * dt
        physicalStickMouseAccumY += sy * PHYSICAL_STICK_MOUSE_SPEED_PX_PER_SEC * dt
        val dx = physicalStickMouseAccumX.toInt().coerceIn(-127, 127)
        val dy = physicalStickMouseAccumY.toInt().coerceIn(-127, 127)
        physicalStickMouseAccumX -= dx
        physicalStickMouseAccumY -= dy
        if (dx == 0 && dy == 0) return
        val state = _gamepadState.value
        _gamepadState.value = state.copy(
            mouseDx = (state.mouseDx.toInt() + dx).coerceIn(-32768, 32767).toShort(),
            mouseDy = (state.mouseDy.toInt() + dy).coerceIn(-32768, 32767).toShort(),
        )
    }

    /**
     * 把触摸板快照交给手势识别器，并应用识别出的鼠标事件。
     *
     * 触摸板每帧只有一个稳定快照（最多两个触点），识别器内部按快照差分、时间和位移
     * 判断点击 / 滑动 / 双击拖动。触摸板按压不在手势范围内，仍由按键映射处理。
     */
    private fun applyPhysicalTouchpadGestures(
        touchpadSettings: PhysicalTouchpadSettings,
        touches: List<TouchPoint>,
    ) {
        // 与屏幕鼠标板保持一致：WiFi/USB 的滚轮按 120 计数的高精度单位下发，
        // 蓝牙 / 本机按传统“每单位一格”下发，因此后者的滚轮量要小得多。
        val scrollFactor = if (settings.value.usesHighResScroll) {
            1f
        } else {
            1f / PHYSICAL_TOUCHPAD_TRADITIONAL_WHEEL_DIVISOR
        }
        val config = PhysicalTouchpadGestureRecognizer.Config(
            mouseSensitivity = touchpadSettings.mouseSensitivityScale,
            scrollSensitivity = touchpadSettings.scrollSensitivityScale * scrollFactor,
            invertScrollV = touchpadSettings.invertScrollV,
            invertScrollH = touchpadSettings.invertScrollH,
            singleTapAction = touchpadSettings.singleTapAction,
            twoFingerTapAction = touchpadSettings.twoFingerTapAction,
            doubleTapDragAction = touchpadSettings.doubleTapDragAction,
            oneFingerSwipeAction = touchpadSettings.oneFingerSwipeAction,
            twoFingerSwipeAction = touchpadSettings.twoFingerSwipeAction,
        )
        val events = physicalTouchpadGestures.update(
            touches,
            SystemClock.elapsedRealtime(),
            config,
        )
        for (event in events) applyPhysicalTouchpadEvent(event)
    }

    private fun applyPhysicalTouchpadEvent(event: PhysicalTouchpadGestureRecognizer.Event) {
        when (event) {
            is PhysicalTouchpadGestureRecognizer.Event.Move ->
                addPhysicalTouchpadMouse(event.dx, event.dy, 0, 0)
            is PhysicalTouchpadGestureRecognizer.Event.Scroll ->
                addPhysicalTouchpadMouse(0, 0, event.vertical, event.horizontal)
            is PhysicalTouchpadGestureRecognizer.Event.Tap -> applyPhysicalTouchpadTap(event.action)
            is PhysicalTouchpadGestureRecognizer.Event.DragStart ->
                applyPhysicalTouchpadDragStart(event.action)
            is PhysicalTouchpadGestureRecognizer.Event.DragEnd ->
                applyPhysicalTouchpadDragEnd(event.action)
        }
    }

    private fun addPhysicalTouchpadMouse(dx: Int, dy: Int, wheel: Int, pan: Int) {
        val state = _gamepadState.value
        _gamepadState.value = state.copy(
            mouseDx = (state.mouseDx.toInt() + dx).coerceIn(-32768, 32767).toShort(),
            mouseDy = (state.mouseDy.toInt() + dy).coerceIn(-32768, 32767).toShort(),
            mouseWheel = (state.mouseWheel.toInt() + wheel).coerceIn(-32768, 32767).toShort(),
            mousePan = (state.mousePan.toInt() + pan).coerceIn(-32768, 32767).toShort(),
        )
    }

    /**
     * 轻点：立即按下，稍后释放。
     *
     * 第一次点击只按住很短时间，避免普通单击被双击判定拖慢；若第二击在释放前到达，
     * [applyPhysicalTouchpadDragStart] 会取消这次释放并保持按键，无缝衔接拖拽。
     */
    private fun applyPhysicalTouchpadTap(action: MouseGestureAction) {
        val bit = action.mouseButtonBit
        if (bit == 0) return
        cancelPhysicalTouchpadClick(releasePending = true)
        physicalTouchpadClickBit = bit
        onMouseGestureButton(bit, true)
        physicalTouchpadClickJob = viewModelScope.launch {
            delay(PHYSICAL_TOUCHPAD_CLICK_HOLD_MS)
            if (physicalTouchpadClickBit == bit) {
                physicalTouchpadClickBit = 0
                physicalTouchpadClickJob = null
                onMouseGestureButton(bit, false)
            }
        }
    }

    private fun applyPhysicalTouchpadDragStart(action: MouseGestureAction) {
        val bit = action.mouseButtonBit
        if (bit == 0) return
        // 取消尚未执行的点击释放；若待释放键位与拖拽键位不同，先松开旧键。
        val pendingBit = physicalTouchpadClickBit
        physicalTouchpadClickJob?.cancel()
        physicalTouchpadClickJob = null
        physicalTouchpadClickBit = 0
        if (pendingBit != 0 && pendingBit != bit) {
            onMouseGestureButton(pendingBit, false)
        }
        if (physicalTouchpadDragBit != 0 && physicalTouchpadDragBit != bit) {
            onMouseGestureButton(physicalTouchpadDragBit, false)
        }
        physicalTouchpadDragBit = bit
        onMouseGestureButton(bit, true)
    }

    private fun applyPhysicalTouchpadDragEnd(action: MouseGestureAction) {
        val bit = action.mouseButtonBit
        if (physicalTouchpadDragBit == 0) return
        if (bit != 0 && bit != physicalTouchpadDragBit) return
        onMouseGestureButton(physicalTouchpadDragBit, false)
        physicalTouchpadDragBit = 0
    }

    private fun cancelPhysicalTouchpadClick(releasePending: Boolean) {
        physicalTouchpadClickJob?.cancel()
        physicalTouchpadClickJob = null
        val bit = physicalTouchpadClickBit
        physicalTouchpadClickBit = 0
        if (releasePending && bit != 0) onMouseGestureButton(bit, false)
    }

    /** 触摸板切回原生 / 手柄断开时释放手势键位，避免鼠标键卡住。 */
    private fun releasePhysicalTouchpadGestures() {
        for (event in physicalTouchpadGestures.reset()) applyPhysicalTouchpadEvent(event)
        cancelPhysicalTouchpadClick(releasePending = true)
        if (physicalTouchpadDragBit != 0) {
            onMouseGestureButton(physicalTouchpadDragBit, false)
            physicalTouchpadDragBit = 0
        }
    }

    /**
     * Recomputes the outputs produced by the physical-controller mappings for the current input,
     * then applies the delta: the mapped bitmask replaces the raw physical buttons (so a remapped
     * button no longer emits its original output), while mapped keyboard keys and the
     * gyro-activation flag are toggled on the press/release edges.
     *
     * [leftStickX]/[leftStickY]/[rightStickX]/[rightStickY] are the already-shaped stick values, so
     * a joystick only activates the gyro once it has left its configured dead zone.
     */
    private fun applyPhysicalMappings(
        buttons: UInt,
        leftTrigger: Int, rightTrigger: Int,
        leftStickX: Int, leftStickY: Int,
        rightStickX: Int, rightStickY: Int,
        touchpadTouch: Boolean,
    ) {
        val mappings = _currentPreset.value.physicalInputMappings
        val orderedOutputs = LinkedHashSet<Int>()
        var gyroActive = false
        var physicalComboTiming = ComboTiming.SIMULTANEOUS
        var physicalComboIntervalMs = ComboTiming.DEFAULT_INTERVAL_MS
        // Analog trigger values are routed by the mapping: a trigger only drives the trigger
        // axis it is mapped to. An unmapped/cleared trigger no longer moves its own axis.
        var leftTriggerAnalog = 0
        var rightTriggerAnalog = 0

        for (input in PhysicalInputs.BUTTONS) {
            val isTrigger = input.key == PhysicalInputs.KEY_LT || input.key == PhysicalInputs.KEY_RT
            val rawTrigger = when (input.key) {
                PhysicalInputs.KEY_LT -> leftTrigger
                PhysicalInputs.KEY_RT -> rightTrigger
                else -> 0
            }
            val mapping = mappings[input.key]
            val outputs = mapping?.outputs ?: input.defaultOutputs

            if (isTrigger) {
                for (out in outputs) {
                    if (out == GamepadState.LT) leftTriggerAnalog = maxOf(leftTriggerAnalog, rawTrigger)
                    if (out == GamepadState.RT) rightTriggerAnalog = maxOf(rightTriggerAnalog, rawTrigger)
                }
            }

            val pressed = when (input.key) {
                PhysicalInputs.KEY_LT -> leftTrigger > PHYSICAL_TRIGGER_MAP_THRESHOLD
                PhysicalInputs.KEY_RT -> rightTrigger > PHYSICAL_TRIGGER_MAP_THRESHOLD
                else -> input.bitMask != 0 && (buttons.toInt() and input.bitMask) != 0
            }
            if (!pressed) continue
            if (mapping?.gyroActivate == true) gyroActive = true
            if (outputs.isNotEmpty() && mapping?.comboTiming?.isSequential == true &&
                physicalComboTiming == ComboTiming.SIMULTANEOUS
            ) {
                physicalComboTiming = mapping.comboTiming
                physicalComboIntervalMs = mapping.comboIntervalMs
            }
            for (out in outputs) orderedOutputs.add(out)
        }

        for (input in PhysicalInputs.GYRO_ONLY) {
            if (mappings[input.key]?.gyroActivate != true) continue
            // A joystick activates the gyro only once it has left its dead zone: the shaping above
            // outputs exactly 0 while inside the dead zone.
            val active = when (input.key) {
                PhysicalInputs.KEY_LEFT_JOYSTICK -> leftStickX != 0 || leftStickY != 0
                PhysicalInputs.KEY_RIGHT_JOYSTICK -> rightStickX != 0 || rightStickY != 0
                PhysicalInputs.KEY_TOUCHPAD -> touchpadTouch
                else -> false
            }
            if (active) gyroActive = true
        }

        physicalLeftTriggerAnalog = leftTriggerAnalog
        physicalRightTriggerAnalog = rightTriggerAnalog
        physicalComboSequencer.setTarget(
            PHYSICAL_COMBO_SOURCE,
            orderedOutputs.toList(),
            physicalComboTiming,
            physicalComboIntervalMs,
        )
        if (gyroActive != physicalGyroActive) {
            physicalGyroActive = gyroActive
            if (gyroActive) onGyroActivateButtonDown() else onGyroActivateButtonUp()
        }
    }

    /** Applies one batch of mapped phone-side outputs and emits at most one HID report per layer. */
    private fun applyPhoneComboChanges(down: List<Int>, up: List<Int>) {
        val kbDown = down.filter { it < 0 && !isKeyboardCodeBlocked(-it) }.map { -it }
        val kbUp = up.filter { it < 0 }.map { -it }
        if (kbDown.isNotEmpty() || kbUp.isNotEmpty()) {
            applyKeyboardChanges(down = kbDown, up = kbUp)
        }
        val bitDown = down.filter { it >= 0 && !isOutputBlocked(it) }
        val bitUp = up.filter { it >= 0 }
        if (bitDown.isEmpty() && bitUp.isEmpty()) return
        var pb = phoneButtons
        for (bit in bitUp) pb = pb and bit.toUInt().inv()
        for (bit in bitDown) pb = pb or bit.toUInt()
        phoneButtons = pb
        val b = phoneButtons or physicalMappedButtonBits or macroButtons
        _gamepadState.value = _gamepadState.value.copy(buttons = b)
        if ((bitUp + bitDown).any { dpadDirOf(it) != null }) syncDpadFromButtons()
    }

    /** Applies one batch of mapped physical-controller outputs. */
    private fun applyPhysicalComboChanges() {
        // 物理端有多个并发 source（按键映射 + 每根摇杆的当前方向），同一输出可能同时被
        // 多个 source 持有。这里不再对单个 source 的 up 做增量清除，而是用所有 source 的
        // 已应用并集重建，避免释放一个方向时误松开另一个方向仍按住的键。
        val applied = physicalComboSequencer.appliedOutputs()
        var bits = 0u
        for (item in applied) if (item >= 0) bits = bits or item.toUInt()
        physicalMappedButtonBits = bits
        physicalMappedMouseButtons = mouseButtonsFromPhysicalBits(bits)

        val keys = applied.filter { it < 0 }.map { -it }.toSet()
        val kbDown = keys - physicalComboAppliedKeys
        val kbUp = physicalComboAppliedKeys - keys
        physicalComboAppliedKeys = keys
        if (kbDown.isNotEmpty() || kbUp.isNotEmpty()) {
            applyKeyboardChanges(down = kbDown, up = kbUp, source = KeyboardSource.GAMEPAD)
        }

        // Keep the live state in sync between physical frames (the sequencer may finish a
        // delayed step while the controller is still held).
        _gamepadState.value = _gamepadState.value.copy(
            buttons = phoneButtons or bits or macroButtons
        )
        refreshPhysicalDpadFromMappedBits()
    }

    private fun mouseButtonsFromPhysicalBits(bits: UInt): Int {
        var mouseButtons = 0
        val value = bits.toInt()
        if ((value and GamepadState.MOUSE_LMB) != 0) mouseButtons = mouseButtons or 1
        if ((value and GamepadState.MOUSE_RMB) != 0) mouseButtons = mouseButtons or 2
        if ((value and GamepadState.MOUSE_MMB) != 0) mouseButtons = mouseButtons or 4
        if ((value and GamepadState.MOUSE_BACK) != 0) mouseButtons = mouseButtons or 8
        if ((value and GamepadState.MOUSE_FORWARD) != 0) mouseButtons = mouseButtons or 16
        return mouseButtons
    }

    /** Recomputes the physical D-pad contribution from the currently applied mapped bits. */
    private fun currentCombinedDpadHat(): Int {
        _physicalDpadBits = 0
        if ((physicalMappedButtonBits and GamepadState.DPAD_BIT_UP.toUInt()) != 0u) {
            _physicalDpadBits = _physicalDpadBits or GamepadState.DPAD_UP
        }
        if ((physicalMappedButtonBits and GamepadState.DPAD_BIT_DOWN.toUInt()) != 0u) {
            _physicalDpadBits = _physicalDpadBits or GamepadState.DPAD_DOWN
        }
        if ((physicalMappedButtonBits and GamepadState.DPAD_BIT_LEFT.toUInt()) != 0u) {
            _physicalDpadBits = _physicalDpadBits or GamepadState.DPAD_LEFT
        }
        if ((physicalMappedButtonBits and GamepadState.DPAD_BIT_RIGHT.toUInt()) != 0u) {
            _physicalDpadBits = _physicalDpadBits or GamepadState.DPAD_RIGHT
        }
        return combinedDpadHat(
            _dpadBits or dpadHatFromButtonBits(
                phoneButtons or physicalMappedButtonBits or macroButtons
            )
        )
    }

    /** Recomputes the D-pad after a delayed combo step changed the mapped bits. */
    private fun refreshPhysicalDpadFromMappedBits() {
        _gamepadState.value = _gamepadState.value.copy(dpad = currentCombinedDpadHat())
    }

    private fun combinedDpadHat(bits: Int): Int = when (bits) {
        0 -> 0
        GamepadState.DPAD_UP -> GamepadState.DPAD_UP
        GamepadState.DPAD_DOWN -> GamepadState.DPAD_DOWN
        GamepadState.DPAD_LEFT -> GamepadState.DPAD_LEFT
        GamepadState.DPAD_RIGHT -> GamepadState.DPAD_RIGHT
        GamepadState.DPAD_UP or GamepadState.DPAD_LEFT -> GamepadState.DPAD_UP_LEFT
        GamepadState.DPAD_UP or GamepadState.DPAD_RIGHT -> GamepadState.DPAD_UP_RIGHT
        GamepadState.DPAD_DOWN or GamepadState.DPAD_LEFT -> GamepadState.DPAD_DOWN_LEFT
        GamepadState.DPAD_DOWN or GamepadState.DPAD_RIGHT -> GamepadState.DPAD_DOWN_RIGHT
        else -> 0
    }

    // Raw (unscaled) controller gyro in rad/s, kept for accelerometer->stick gyro fusion.
    private val controllerGyroRaw = FloatArray(3)

    fun onPhysicalControllerGyro(gyroX: Float, gyroY: Float, gyroZ: Float, accelX: Float, accelY: Float, accelZ: Float) {
        controllerGyroRaw[0] = gyroX
        controllerGyroRaw[1] = gyroY
        controllerGyroRaw[2] = gyroZ
        val s = settings.value
        val (worldDx, worldDy) = SensorHandler.computeWorldDelta(gyroX, gyroY, gyroZ, accelX, accelY, accelZ)
        _gamepadState.value = _gamepadState.value.copy(
            gyroX = gyroX * s.gyroSensitivityX / 100f,
            gyroY = gyroY * s.gyroSensitivityY / 100f,
            gyroZ = gyroZ * s.gyroSensitivityZ / 100f,
            accelX = accelX,
            accelY = accelY,
            accelZ = accelZ,
            mouseDx = 0,
            mouseDy = 0,
        )
        _controllerWorldDx = worldDx
        _controllerWorldDy = worldDy
    }

    private var _controllerWorldDx = 0f
    private var _controllerWorldDy = 0f

    // Fractional carry for gyro->mouse so slow rotation is not truncated to zero (no fixed dead zone).
    private var gyroMouseAccumX = 0f
    private var gyroMouseAccumY = 0f

    // Accelerometer -> stick (steering wheel) mappers; one per sensor source.
    private val phoneAccelMapper = AccelSteeringMapper()
    private val controllerAccelMapper = AccelSteeringMapper()
    private var accelMapperKey: String? = null

    fun startServer() {
        sendJob?.cancel()
        sendJob = null
        resetSessionInput()
        connectionManager.onInputSessionReset = ::releaseExternalInput
        connectionManager.startServer(viewModelScope)
        connectionManager.onMouseReport = mouseReport@{ buttons, dx, dy, wheel, hWheel, source ->
            if (macroExclusiveActive) {
                inputReports.reset(keyboardState.snapshot())
                return@mouseReport
            }
            // 累加值不再截断到 ±127：快速滑动会在一个发送周期内累计出上百像素，
            // 旧的 ±127 截断会丢弃溢出部分，导致“滑得越快转得越少”。协议字段是
            // sint32，按 Short 范围保留即可，由每个发送周期整体下发。
            // 注意：这里不再写入 mouseButtons，鼠标键位只由 onButtonDown/onButtonUp
            // 与 onMouseGestureButton 维护，避免移动/滚轮包覆盖按住的键。
            if (source == MouseReportSource.EXTERNAL) {
                inputReports.mouse(MouseReport(buttons, dx, dy, wheel, hWheel))
            } else _gamepadState.value = _gamepadState.value.copy(
                mouseDx = (dx.toInt() + _gamepadState.value.mouseDx.toInt()).coerceIn(-32768, 32767).toShort(),
                mouseDy = (dy.toInt() + _gamepadState.value.mouseDy.toInt()).coerceIn(-32768, 32767).toShort(),
                mouseWheel = (wheel.toInt() + _gamepadState.value.mouseWheel.toInt()).coerceIn(-32768, 32767).toShort(),
                mousePan = (hWheel.toInt() + _gamepadState.value.mousePan.toInt()).coerceIn(-32768, 32767).toShort(),
            )
        }
        val gyroOn = settings.value.gyroMasterEnabledFor(_physicalControllerConnected.value)
        if (settings.value.connectionMode == ConnectionMode.WIFI ||
            settings.value.connectionMode == ConnectionMode.BLUETOOTH ||
            settings.value.connectionMode == ConnectionMode.USB ||
            settings.value.connectionMode == ConnectionMode.LOCAL
        ) {
            if (gyroOn || settings.value.gyroMode != GyroMode.NONE) {
                startSensorSendLoop()
            } else {
                startPeriodicSendLoop()
            }
        }
        if (gyroOn || settings.value.gyroMode != GyroMode.NONE) {
            startSensorDisplay()
        }
    }

    private fun readBattery() {
        val intent = getApplication<Application>().registerReceiver(null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (intent == null) return
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 100)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = (level * 100) / scale
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        _gamepadState.value = _gamepadState.value.copy(
            batteryLevel = pct,
            isCharging = plugged != 0,
        )
    }

    /**
     * 发布合并后的摇杆输出（屏幕触摸 + 实体手柄 + 宏 + 体感），供屏幕摇杆同步显示。
     *
     * 每次输入来源变化（实体手柄、宏、体感）都应调用，而不能只在发送循环里更新：
     * 服务未启动时实体手柄仍会产生 `_gamepadState`，但发送循环不运行，屏幕摇杆会停住。
     */
    private fun publishStickOutput(): StickOutputSnapshot {
        val snapshot = StickOutputSnapshot(
            (phoneStickX.toInt() + physicalStickX.toInt() + macroLeftStickX.toInt() + gyroStickLx)
                .coerceIn(-32768, 32767),
            (phoneStickY.toInt() + physicalStickY.toInt() + macroLeftStickY.toInt() + gyroStickLy)
                .coerceIn(-32768, 32767),
            (phoneRStickX.toInt() + physicalRStickX.toInt() + macroRightStickX.toInt() + gyroStickRx)
                .coerceIn(-32768, 32767),
            (phoneRStickY.toInt() + physicalRStickY.toInt() + macroRightStickY.toInt() + gyroStickRy)
                .coerceIn(-32768, 32767),
        )
        stickOutput.value = snapshot
        return snapshot
    }

    /**
     * BLE GKME is a constrained link: gamepad frames are coalesced into ATT
     * notifications, but sustaining hundreds of updates per second would still
     * build a latency backlog. Cap the phone's input loop at 60 Hz while it
     * runs over BLE GKME; WiFi/USB and other modes keep the user-selected rate.
     */
    private fun effectivePollingRate(s: AppSettings): Int {
        val rate = s.pollingRate.coerceAtLeast(1)
        return if (s.connectionMode == ConnectionMode.BLUETOOTH && s.isBluetoothGkme) {
            rate.coerceAtMost(60)
        } else {
            rate
        }
    }

    private fun startPeriodicSendLoop() {
        sendJob?.cancel()
        sensorSendLoopActive = false
        lastPhysicalStickMouseNanos = 0L
        var lastBatteryRead = 0L
        sendJob = viewModelScope.launch(Dispatchers.IO) {
            var nextSendNanos = System.nanoTime()
            var pollingRate = 0
            var intervalNanos = 0L
            var lastSendNanos = 0L
            var lastSentState: GamepadState? = null
            var lastSentSticks: StickOutputSnapshot? = null
            while (isActive) {
                if (System.currentTimeMillis() - lastBatteryRead > 2000) {
                    readBattery()
                    lastBatteryRead = System.currentTimeMillis()
                }
                applyPhysicalStickMouse()
                gyroStickLx = 0
                gyroStickLy = 0
                gyroStickRx = 0
                gyroStickRy = 0
                val sticks = publishStickOutput()
                val state = _gamepadState.value
                val nowNanos = System.nanoTime()
                // 输入未变化时不重复序列化/发送；空闲时仍按 keep-alive 间隔补发一次。
                if (state != lastSentState || sticks != lastSentSticks ||
                    nowNanos - lastSendNanos >= IDLE_RESEND_INTERVAL_NANOS ||
                    inputReports.hasPending()
                ) {
                    val input = state.copy(
                        leftStickX = sticks.leftX.toShort(),
                        leftStickY = sticks.leftY.toShort(),
                        rightStickX = sticks.rightX.toShort(),
                        rightStickY = sticks.rightY.toShort(),
                    ).toProto()
                    sendInputWithExternalDevices(input)
                    lastSentState = state
                    lastSentSticks = sticks
                    lastSendNanos = nowNanos
                }
                val st = _gamepadState.value
                val pMx = st.mouseDx
                val pMy = st.mouseDy
                val pMw = st.mouseWheel
                val pMp = st.mousePan
                if (settings.value.isBluetoothHid && (pMx != 0.toShort() || pMy != 0.toShort() || pMw != 0.toShort() || pMp != 0.toShort() || st.mouseButtons != 0)) {
                    viewModelScope.launch {
                        connectionManager.sendMouseReport(
                            button = effectiveMouseButtons().toByte(),
                            dx = pMx,
                            dy = pMy,
                            wheel = pMw,
                            hWheel = pMp,
                        )
                    }
                }
                if (pMx != 0.toShort() || pMy != 0.toShort() || pMw != 0.toShort() || pMp != 0.toShort()) {
                    _gamepadState.value = st.copy(
                        mouseDx = 0, mouseDy = 0,
                        mouseWheel = 0, mousePan = 0,
                    )
                    // 增量已消费，基线同步为清零后的状态，避免下一帧仅因清零再发一次。
                    lastSentState = _gamepadState.value
                }
                val rate = effectivePollingRate(settings.value)
                if (rate != pollingRate) {
                    pollingRate = rate
                    intervalNanos = 1_000_000_000L / rate
                }
                nextSendNanos += intervalNanos
                val waitNanos = nextSendNanos - System.nanoTime()
                if (waitNanos > 0) {
                    delay((waitNanos + 999_999L) / 1_000_000L)
                } else {
                    // 超时后重置相位，避免积压的补偿把后续帧变成突发。
                    nextSendNanos = System.nanoTime()
                }
            }
        }
    }

    fun stopServer() {
        releasePhysicalTouchpadGestures()
        sendJob?.cancel()
        sendJob = null
        sensorSendLoopActive = false
        resetSessionInput()
        connectionManager.onMouseReport = null
        connectionManager.onInputSessionReset = null
        connectionManager.stopServer()
    }

    override fun onCleared() {
        stopServer()
        stopSensorDisplay()
        homeGestureDetector.reset()
        onHomeLongPressStart = null
        onHomeLongPressStop = null
        onHomeSelectLongPress = null
        onHapticFeedbackPress = null
        onHapticFeedbackRelease = null
        super.onCleared()
    }

    /** A focus loss keeps the connection, but must not replay queued physical input. */
    internal fun releaseExternalInput() {
        connectionManager.invalidatePendingInput()
        externalKeyboard.releaseAll()
        externalMouse.releaseAll()
        keyboardState.discardPendingReports()
        inputReports.reset(keyboardState.snapshot())
    }

    private fun resetSessionInput() {
        stopAllMacros()
        phoneComboSequencer.releaseAll()
        physicalComboSequencer.releaseAll()
        directButtons = 0u
        mouseGestureRequested = 0
        suspendedOutputs.clear()
        restorableOutputs.clear()
        suspendedTriggerValues.clear()
        suspendedKeyboardCodes.clear()
        clearAllKeyBlocks()
        releaseExternalInput()
        keyboardState.clear()
        keyboardState.discardPendingReports()
        inputReports.reset(keyboardState.snapshot())
        physicalComboAppliedKeys = emptySet()
        phoneButtons = 0u
        phoneTouches = emptyList()
        phoneStickX = 0; phoneStickY = 0; phoneRStickX = 0; phoneRStickY = 0
        phoneLT = 0; phoneRT = 0
        physicalStickX = 0; physicalStickY = 0; physicalRStickX = 0; physicalRStickY = 0
        gyroStickLx = 0; gyroStickLy = 0; gyroStickRx = 0; gyroStickRy = 0
        physicalMappedButtonBits = 0u
        physicalMappedMouseButtons = 0
        physicalLeftTriggerAnalog = 0; physicalRightTriggerAnalog = 0
        _dpadBits = 0; _physicalDpadBits = 0
        _gyroActivateCount = 0
        physicalGyroActive = false
        gyroMouseAccumX = 0f; gyroMouseAccumY = 0f
        _gamepadState.value = GamepadState()
        publishStickOutput()
        updateKeyboardShiftState()
        updateGyroOverrideFromCount()
    }

    /** 更新服务未运行时的状态栏文案（本机模式 Shizuku 授权进度 / 失败）。 */
    fun setLocalModeStatus(text: AppText) {
        connectionManager.setIdleStatus(text)
    }

    private fun startSensorDisplay() {
        sensorHandler.gyroOrientation = currentPresetGyroOrientation ?: settings.value.gyroOrientation
        sensorHandler.start()
        sensorDisplayJob?.cancel()
        sensorDisplayJob = viewModelScope.launch {
            while (true) {
                val sensor = sensorHandler.sensorData.value
                _gyroDisplay.value = Triple(sensor.gyroX, sensor.gyroY, sensor.gyroZ)
                delay(8)
            }
        }
    }

    private fun stopSensorDisplay() {
        sensorDisplayJob?.cancel()
        sensorDisplayJob = null
        sensorHandler.stop()
    }

    /** 当前 [sendJob] 是否为体感发送循环（而非普通周期发送循环）。 */
    private var sensorSendLoopActive = false

    /**
     * 体感处理只取决于陀螺仪设置，与连接服务是否已启动无关。
     *
     * 应用启动、切换布局（预设里可能带 `gyroMode`）时调用：只要陀螺仪映射到鼠标或
     * 摇杆，就提前跑体感循环，保证体感状态立刻写入 [_gamepadState]/[stickOutput]，
     * 布局中的摇杆与视角显示随手机转动，而不用先点“启动服务”。
     *
     * `HANDHELD` 只把原始陀螺仪数据随连接发送，未连接时没有可观察效果，故不提前启动。
     */
    private fun ensureGyroProcessingRunning() {
        val s = settings.value
        val mapped = when (s.gyroMode) {
            GyroMode.MOUSE,
            GyroMode.LEFT_STICK,
            GyroMode.RIGHT_STICK,
            GyroMode.ACCELEROMETER_LEFT_STICK,
            GyroMode.ACCELEROMETER_RIGHT_STICK -> true
            GyroMode.NONE, GyroMode.HANDHELD -> false
        }
        // 设置页的实时数值显示只要体感总开关打开就运行（与启动时的原行为一致）。
        if (mapped || s.gyroMasterEnabledFor(_physicalControllerConnected.value)) {
            startSensorDisplay()
        }
        if (!mapped) return
        if (!sensorSendLoopActive || sendJob?.isActive != true) {
            startSensorSendLoop()
        }
    }

    private fun startSensorSendLoop() {
        sendJob?.cancel()
        sensorSendLoopActive = true
        lastPhysicalStickMouseNanos = 0L
        var lastBatteryRead = 0L
        sendJob = viewModelScope.launch(Dispatchers.IO) {
            var nextSendNanos = System.nanoTime()
            var pollingRate = 0
            var intervalNanos = 0L
            var lastSendNanos = 0L
            var lastSentState: GamepadState? = null
            var lastSentSticks: StickOutputSnapshot? = null
            var lastAccelNanos = System.nanoTime()
            while (isActive) {
                if (System.currentTimeMillis() - lastBatteryRead > 2000) {
                    readBattery()
                    lastBatteryRead = System.currentTimeMillis()
                }
                val s = settings.value
                val sensor = sensorHandler.sensorData.value
                // 逐帧发布，供体感页面按真实采样率显示数值。
                _gyroDisplay.value = Triple(sensor.gyroX, sensor.gyroY, sensor.gyroZ)
                val connected = _physicalControllerConnected.value
                val useControllerGyro = if (connected) s.controllerGyroEnabledConnected else s.controllerGyroEnabled
                val actualGyroEnabled = if (s.gyroActivateMode == GyroActivateMode.BUTTON) {
                    _gyroOverrideEnabled.value
                } else {
                    s.gyroMasterEnabledFor(connected)
                }
                if (!useControllerGyro && actualGyroEnabled) {
                    _gamepadState.value = _gamepadState.value.copy(
                        gyroX = sensor.gyroX * s.gyroSensitivityX / 100f,
                        gyroY = sensor.gyroY * s.gyroSensitivityY / 100f,
                        gyroZ = sensor.gyroZ * s.gyroSensitivityZ / 100f,
                        accelX = sensor.accelX,
                        accelY = sensor.accelY,
                        accelZ = sensor.accelZ,
                    )
                }

                // Apply gyro coordinate system transformation
                // sensor.gyroX = 俯仰(Pitch), sensor.gyroY = 偏航(Yaw), sensor.gyroZ = 滚转(Roll)
                // Original mapping: mouseX = -gyroY(Yaw→水平), mouseY = -gyroX(Pitch→垂直)
                // mappedX = 最终输出到水平轴的值, mappedY = 最终输出到垂直轴的值
                val coordinateSystem = s.gyroCoordinateSystem
                val (gx, gy, gz) = if (actualGyroEnabled) {
                    if (!useControllerGyro) {
                        Triple(
                            sensor.gyroX * s.gyroSensitivityX / 100f,
                            sensor.gyroY * s.gyroSensitivityY / 100f,
                            sensor.gyroZ * s.gyroSensitivityZ / 100f
                        )
                    } else {
                        Triple(
                            _gamepadState.value.gyroX,
                            _gamepadState.value.gyroY,
                            _gamepadState.value.gyroZ
                        )
                    }
                } else {
                    Triple(0f, 0f, 0f)
                }

                var mappedX: Float    // 水平 = 偏航yaw (原始默认行为: gyroMx = -gy = -mappedX)
                var mappedY: Float    // 垂直 = 俯仰pitch (原始默认行为: gyroMy = -gx = -mappedY)

                when (coordinateSystem) {
                    GyroCoordinateSystem.YAW -> {
                        mappedX = gy
                        mappedY = gx
                    }
                    GyroCoordinateSystem.ROLL -> {
                        mappedX = -gz
                        mappedY = gx
                    }
                    GyroCoordinateSystem.YAW_ROLL -> {
                        val yawComponent = gy
                        val rollComponent = -gz
                        mappedX = yawComponent + rollComponent
                        mappedY = gx
                    }
                    GyroCoordinateSystem.WORLD -> {
                        val worldDx = if (!useControllerGyro) sensor.worldDx * s.gyroSensitivityX / 100f
                        else _controllerWorldDx * s.gyroSensitivityX / 100f
                        val worldDy = if (!useControllerGyro) sensor.worldDy * s.gyroSensitivityY / 100f
                        else _controllerWorldDy * s.gyroSensitivityY / 100f
                        mappedX = worldDx
                        mappedY = worldDy
                    }
                }

                // Apply gyro dead zone / reverse dead zone (radial, mirrors joystick behavior)
                val gyroDeadZone = (s.gyroDeadZone / 100f).coerceIn(0f, 0.99f)
                val gyroReverseDeadZone = (s.gyroReverseDeadZone / 100f).coerceIn(0f, 0.99f)
                if (gyroDeadZone > 0f || gyroReverseDeadZone > 0f) {
                    val mag = sqrt(mappedX * mappedX + mappedY * mappedY)
                    if (mag > 0f) {
                        val normalized = (mag / gyroDeadZoneMaxRate).coerceIn(0f, 1f)
                        // 死区优先：死区内恒输出 0，反死区只在死区之外抬升下限。
                        val afterDeadZone = if (normalized <= gyroDeadZone) 0f
                                            else (normalized - gyroDeadZone) / (1f - gyroDeadZone)
                        val afterReverseDeadZone = if (afterDeadZone == 0f) 0f
                                                   else afterDeadZone * (1f - gyroReverseDeadZone) + gyroReverseDeadZone
                        val scale = (afterReverseDeadZone * gyroDeadZoneMaxRate) / mag
                        mappedX *= scale
                        mappedY *= scale
                    }
                }

                // 陀螺仪转摇杆/转鼠标共用的灵敏度曲线：在死区之后、灵敏度之前，按满量程径向映射。
                // 其它模式把 mappedX/Y 当角速度使用，不做曲线。
                if (s.gyroMode == GyroMode.MOUSE ||
                    s.gyroMode == GyroMode.LEFT_STICK ||
                    s.gyroMode == GyroMode.RIGHT_STICK
                ) {
                    val (curvedX, curvedY) = SensitivityCurve.applyRadial(
                        s.gyroStickCurve, mappedX, mappedY, gyroDeadZoneMaxRate,
                    )
                    mappedX = curvedX
                    mappedY = curvedY
                }

                // Apply gyro mapping mode (world coordinate system)
                val sens = s.gyroModeSensitivity / 100f
                if (actualGyroEnabled) {
                    when (s.gyroMode) {
                        GyroMode.MOUSE -> {
                            gyroMouseAccumX += -mappedX * sens * 50f
                            gyroMouseAccumY += -mappedY * sens * 50f
                            val rawMx = gyroMouseAccumX.toInt()
                            val rawMy = gyroMouseAccumY.toInt()
                            val gyroMx = rawMx.coerceIn(-127, 127)
                            val gyroMy = rawMy.coerceIn(-127, 127)
                            gyroMouseAccumX -= rawMx
                            gyroMouseAccumY -= rawMy
                            val totalDx = (gyroMx + _gamepadState.value.mouseDx.toInt()).coerceIn(-32768, 32767).toShort()
                            val totalDy = (gyroMy + _gamepadState.value.mouseDy.toInt()).coerceIn(-32768, 32767).toShort()
                            _gamepadState.value = _gamepadState.value.copy(
                                mouseDx = totalDx,
                                mouseDy = totalDy,
                            )
                        }
                        else -> {}
                    }
                }

                val gyroMode = s.gyroMode
                val accelMode = gyroMode == GyroMode.ACCELEROMETER_LEFT_STICK ||
                    gyroMode == GyroMode.ACCELEROMETER_RIGHT_STICK

                // Re-arm the wheel trackers whenever the hold/orientation/mode changes so the
                // accumulated angle and low-pass state start from the current posture.
                val accelKey = "${s.gyroBaseDirection}|${sensorHandler.gyroOrientation}|" +
                    "${sensorHandler.isDeviceInverted}|$accelMode"
                if (accelKey != accelMapperKey) {
                    phoneAccelMapper.reset()
                    controllerAccelMapper.reset()
                    accelMapperKey = accelKey
                }

                var accelLx = 0f
                var accelLy = 0f
                var accelRx = 0f
                var accelRy = 0f
                if (actualGyroEnabled && accelMode) {
                    val mapper = if (useControllerGyro) controllerAccelMapper else phoneAccelMapper
                    val (aX, aY, aZ) = if (useControllerGyro) {
                        Triple(_gamepadState.value.accelX, _gamepadState.value.accelY, _gamepadState.value.accelZ)
                    } else {
                        Triple(sensor.accelX, sensor.accelY, sensor.accelZ)
                    }
                    // Raw gyro in the same (for the phone: remapped) frame as the accel above,
                    // so translation-only motion is rejected instead of steering the stick.
                    val (accelGyroX, accelGyroY, accelGyroZ) = if (useControllerGyro) {
                        Triple(controllerGyroRaw[0], controllerGyroRaw[1], controllerGyroRaw[2])
                    } else {
                        Triple(sensor.gyroX, sensor.gyroY, sensor.gyroZ)
                    }
                    val nowNanos = System.nanoTime()
                    val dtSec = ((nowNanos - lastAccelNanos) / 1_000_000_000.0)
                        .toFloat().coerceIn(0f, 0.05f)
                    lastAccelNanos = nowNanos
                    val stick = mapper.update(
                        aX, aY, aZ,
                        s.gyroBaseDirection,
                        sensorHandler.gyroOrientation,
                        sensorHandler.isDeviceInverted,
                        s.gyroModeSensitivity,
                        deadZone = s.gyroDeadZone,
                        reverseDeadZone = s.gyroReverseDeadZone,
                        gyroX = accelGyroX,
                        gyroY = accelGyroY,
                        gyroZ = accelGyroZ,
                        curve = s.gyroStickCurve,
                        dt = dtSec,
                    )
                    val ix = (stick.x * 32767f).toInt().coerceIn(-32768, 32767)
                    val iy = (stick.y * 32767f).toInt().coerceIn(-32768, 32767)
                    accelLx = ix.toFloat()
                    accelLy = iy.toFloat()
                    accelRx = ix.toFloat()
                    accelRy = iy.toFloat()
                } else {
                    phoneAccelMapper.reset()
                    controllerAccelMapper.reset()
                }

                // 体感各轴的贡献单独保留，供 publishStickOutput 与实体手柄/宏路径合并。
                gyroStickLx = when (gyroMode) {
                    GyroMode.LEFT_STICK -> (-mappedX * sens * 32767f).toInt().coerceIn(-32768, 32767)
                    GyroMode.ACCELEROMETER_LEFT_STICK -> accelLx.toInt().coerceIn(-32768, 32767)
                    else -> 0
                }
                gyroStickLy = when (gyroMode) {
                    GyroMode.LEFT_STICK -> (-mappedY * sens * 32767f).toInt().coerceIn(-32768, 32767)
                    GyroMode.ACCELEROMETER_LEFT_STICK -> accelLy.toInt().coerceIn(-32768, 32767)
                    else -> 0
                }
                gyroStickRx = when (gyroMode) {
                    GyroMode.RIGHT_STICK -> (-mappedX * sens * 32767f).toInt().coerceIn(-32768, 32767)
                    GyroMode.ACCELEROMETER_RIGHT_STICK -> accelRx.toInt().coerceIn(-32768, 32767)
                    else -> 0
                }
                gyroStickRy = when (gyroMode) {
                    GyroMode.RIGHT_STICK -> (-mappedY * sens * 32767f).toInt().coerceIn(-32768, 32767)
                    GyroMode.ACCELEROMETER_RIGHT_STICK -> accelRy.toInt().coerceIn(-32768, 32767)
                    else -> 0
                }
                val combined = publishStickOutput()
                applyPhysicalStickMouse()
                val currentState = _gamepadState.value
                val sendNanos = System.nanoTime()
                // 与周期循环一致：无变化时跳过序列化，空闲只按 keep-alive 间隔补发。
                if (currentState != lastSentState || combined != lastSentSticks ||
                    sendNanos - lastSendNanos >= IDLE_RESEND_INTERVAL_NANOS ||
                    inputReports.hasPending()
                ) {
                    val input = currentState.copy(
                        leftStickX = combined.leftX.toShort(),
                        leftStickY = combined.leftY.toShort(),
                        rightStickX = combined.rightX.toShort(),
                        rightStickY = combined.rightY.toShort(),
                    ).toProto()
                    sendInputWithExternalDevices(input)
                    lastSentState = currentState
                    lastSentSticks = combined
                    lastSendNanos = sendNanos
                }
                val mDx = _gamepadState.value.mouseDx
                val mDy = _gamepadState.value.mouseDy
                val mWheel = _gamepadState.value.mouseWheel
                val mPan = _gamepadState.value.mousePan
                if (s.isBluetoothHid && (mDx != 0.toShort() || mDy != 0.toShort() || mWheel != 0.toShort() || mPan != 0.toShort() || _gamepadState.value.mouseButtons != 0)) {
                    viewModelScope.launch {
                        connectionManager.sendMouseReport(
                            button = effectiveMouseButtons().toByte(),
                            dx = mDx,
                            dy = mDy,
                            wheel = mWheel,
                            hWheel = mPan,
                        )
                    }
                }
                if (mDx != 0.toShort() || mDy != 0.toShort() || mWheel != 0.toShort() || mPan != 0.toShort()) {
                    _gamepadState.value = _gamepadState.value.copy(
                        mouseDx = 0, mouseDy = 0,
                        mouseWheel = 0, mousePan = 0,
                    )
                    lastSentState = _gamepadState.value
                }
                val rate = effectivePollingRate(s)
                if (rate != pollingRate) {
                    pollingRate = rate
                    intervalNanos = 1_000_000_000L / rate
                }
                nextSendNanos += intervalNanos
                val waitNanos = nextSendNanos - System.nanoTime()
                if (waitNanos > 0) {
                    delay((waitNanos + 999_999L) / 1_000_000L)
                } else {
                    nextSendNanos = System.nanoTime()
                }
            }
        }
    }

    fun onButtonDown(bit: Int) {
        if (bit == GamepadState.HOME) homeGestureDetector.setHomePressed(HOME_SOURCE_VIRTUAL, true)
        if (bit == GamepadState.SELECT) homeGestureDetector.setSelectPressed(HOME_SOURCE_VIRTUAL, true)
        if (macroExclusiveActive) return
        if (isOutputBlocked(bit)) return
        directButtons = directButtons or bit.toUInt()
        applyButtonDown(bit)
    }

    private fun applyButtonDown(bit: Int) {
        val wasDown = (_gamepadState.value.buttons and bit.toUInt()) != 0u
        phoneButtons = phoneButtons or bit.toUInt()
        val newButtons = phoneButtons or physicalMappedButtonBits or macroButtons
        val newMouseButtons = when (bit) {
            GamepadState.MOUSE_LMB -> _gamepadState.value.mouseButtons or 1
            GamepadState.MOUSE_RMB -> _gamepadState.value.mouseButtons or 2
            GamepadState.MOUSE_MMB -> _gamepadState.value.mouseButtons or 4
            GamepadState.MOUSE_BACK -> _gamepadState.value.mouseButtons or 8
            GamepadState.MOUSE_FORWARD -> _gamepadState.value.mouseButtons or 16
            else -> _gamepadState.value.mouseButtons
        } or macroMouseButtons
        _gamepadState.value = _gamepadState.value.copy(
            buttons = newButtons,
            mouseButtons = newMouseButtons,
        )
        val isMouseButton = (bit == GamepadState.MOUSE_LMB || bit == GamepadState.MOUSE_RMB || bit == GamepadState.MOUSE_MMB || bit == GamepadState.MOUSE_BACK || bit == GamepadState.MOUSE_FORWARD)
        if (settings.value.isBluetoothHid && isMouseButton) {
            viewModelScope.launch {
                connectionManager.sendMouseReport(
                    button = effectiveMouseButtons(newMouseButtons).toByte(),
                    dx = 0, dy = 0, wheel = 0, hWheel = 0,
                )
            }
        }
    }

    fun onButtonUp(bit: Int) {
        if (bit == GamepadState.HOME) homeGestureDetector.setHomePressed(HOME_SOURCE_VIRTUAL, false)
        if (bit == GamepadState.SELECT) homeGestureDetector.setSelectPressed(HOME_SOURCE_VIRTUAL, false)
        directButtons = directButtons and bit.toUInt().inv()
        applyButtonUp(bit)
    }

    private fun applyButtonUp(bit: Int) {
        val wasUp = (_gamepadState.value.buttons and bit.toUInt()) == 0u
        phoneButtons = phoneButtons and (bit.toUInt().inv())
        val newButtons = phoneButtons or physicalMappedButtonBits or macroButtons
        var newMouseButtons = when (bit) {
            GamepadState.MOUSE_LMB -> _gamepadState.value.mouseButtons and 1.inv()
            GamepadState.MOUSE_RMB -> _gamepadState.value.mouseButtons and 2.inv()
            GamepadState.MOUSE_MMB -> _gamepadState.value.mouseButtons and 4.inv()
            GamepadState.MOUSE_BACK -> _gamepadState.value.mouseButtons and 8.inv()
            GamepadState.MOUSE_FORWARD -> _gamepadState.value.mouseButtons and 16.inv()
            else -> _gamepadState.value.mouseButtons
        }
        newMouseButtons = newMouseButtons or
            ((phoneButtons and MOUSE_OUTPUT_BITS.toUInt()).toInt()) or
            physicalMappedMouseButtons or macroMouseButtons
        _gamepadState.value = _gamepadState.value.copy(
            buttons = newButtons,
            mouseButtons = newMouseButtons,
        )
        val isMouseButton = (bit == GamepadState.MOUSE_LMB || bit == GamepadState.MOUSE_RMB || bit == GamepadState.MOUSE_MMB || bit == GamepadState.MOUSE_BACK || bit == GamepadState.MOUSE_FORWARD)
        if (settings.value.isBluetoothHid && isMouseButton) {
            viewModelScope.launch {
                connectionManager.sendMouseReport(
                    button = effectiveMouseButtons(newMouseButtons).toByte(),
                    dx = 0, dy = 0, wheel = 0, hWheel = 0,
                )
            }
        }
    }

    /** 上报用的鼠标键位：屏幕按钮/物理映射（[GamepadState.mouseButtons]）与鼠标板
     *  手势键位（[GamepadState.mouseGestureButtons]）取并集。 */
    fun effectiveMouseButtons(userButtons: Int = _gamepadState.value.mouseButtons): Int =
        userButtons or _gamepadState.value.mouseGestureButtons

    /** 鼠标板手势/拖拽键位（bit0=LMB, bit1=RMB, bit2=MMB）的按下/抬起。 */
    fun onMouseGestureButton(bit: Int, down: Boolean) {
        if (macroExclusiveActive && down) return
        if (down && isOutputBlocked(mouseOutputBit(bit))) return
        val nextRequested = if (down) mouseGestureRequested or bit else mouseGestureRequested and bit.inv()
        if (nextRequested == mouseGestureRequested) return
        mouseGestureRequested = nextRequested
        refreshMouseGestureOutput()
    }

    /**
     * 上报一帧精确触摸板状态（原始触点，PC/被控端负责光标、手势与点击）。
     *
     * 触点坐标为精确触摸板描述符的逻辑范围 0..4095；空列表表示所有手指都已
     * 抬起。状态会一直保留在 [GamepadState.precisionTouchpad] 中，由周期发送
     * 循环整帧下发，因此抬手后还会再发若干次空触点帧，确保对端释放。
     */
    fun onPrecisionTouchpad(
        contacts: List<PrecisionTouchpadContact>,
        buttons: Int = 0,
    ) {
        if (macroExclusiveActive) return
        val normalized = if (contacts.size > PrecisionTouchpadState.MAX_CONTACTS) {
            contacts.subList(0, PrecisionTouchpadState.MAX_CONTACTS)
        } else {
            contacts
        }
        _gamepadState.value = _gamepadState.value.copy(
            precisionTouchpad = PrecisionTouchpadState(
                contacts = normalized,
                buttons = buttons and 0x1F,
            ),
        )
    }

    /** 停止精确触摸板上报（切换布局/模式时调用），此后帧内不再携带该消息。 */
    fun clearPrecisionTouchpad() {
        if (_gamepadState.value.precisionTouchpad == null) return
        _gamepadState.value = _gamepadState.value.copy(precisionTouchpad = null)
    }

    fun triggerHapticPress() {
        onHapticFeedbackPress?.invoke()
    }

    fun triggerHapticRelease() {
        onHapticFeedbackRelease?.invoke()
    }

    /**
     * Presses the outputs of a custom button / keypad region. [sourceKey] identifies the mapping
     * so several controls can be held at once; [timing] selects simultaneous vs. sequential output.
     */
    fun onCustomButtonDown(
        sourceKey: String,
        bits: List<Int>,
        timing: ComboTiming = ComboTiming.SIMULTANEOUS,
        intervalMs: Int = ComboTiming.DEFAULT_INTERVAL_MS,
    ) {
        if (macroExclusiveActive) return
        val hadTarget = phoneComboSequencer.hasTarget(sourceKey)
        val hasNormal = bits.any { it >= 0 }
        val shouldPulse = hasNormal && (!hadTarget || bits.any {
            it >= 0 && (phoneButtons and it.toUInt()) == 0u
        })
        phoneComboSequencer.setTarget(sourceKey, bits, timing, intervalMs)
        if (shouldPulse) onHapticFeedbackPress?.invoke()
    }

    fun onCustomButtonUp(
        sourceKey: String,
        bits: List<Int>,
        timing: ComboTiming = ComboTiming.SIMULTANEOUS,
        intervalMs: Int = ComboTiming.DEFAULT_INTERVAL_MS,
    ) {
        val hasNormalDown = bits.any {
            it >= 0 && (phoneButtons and it.toUInt()) != 0u
        }
        phoneComboSequencer.setTarget(sourceKey, emptyList(), timing, intervalMs)
        if (hasNormalDown) onHapticFeedbackRelease?.invoke()
    }

    /** D-pad hat value (GamepadState.DPAD_UP/DOWN/LEFT/�?or 0) for a single output bit,
     *  or null when the bit is not a D-pad direction bit. */
    private fun dpadDirOf(bit: Int): Int? {
        return when (bit) {
            GamepadState.DPAD_BIT_UP -> GamepadState.DPAD_UP
            GamepadState.DPAD_BIT_DOWN -> GamepadState.DPAD_DOWN
            GamepadState.DPAD_BIT_LEFT -> GamepadState.DPAD_LEFT
            GamepadState.DPAD_BIT_RIGHT -> GamepadState.DPAD_RIGHT
            else -> null
        }
    }

    /** Recomputes the D-pad hat value from the currently held output bits. Any bit that maps to a
     *  D-pad direction (DPAD_BIT_UP/DOWN/LEFT/RIGHT, held by any button or keypad region) is folded
     *  into the combined hat value so Android/Linux HID outputs react despite a single-flight
     *  `dpad` field. Corner states (e.g. up|left) produce their diagonal hat value. */
    private fun syncDpadFromButtons() {
        val b = _gamepadState.value.buttons
        val combined = _dpadBits or _physicalDpadBits or dpadHatFromButtonBits(b)
        _gamepadState.value = _gamepadState.value.copy(
            dpad = combinedDpadHat(filterBlockedDpadMask(combined))
        )
    }

    /**
     * Presses the outputs mapped to a volume key. [sourceKey] must distinguish volume-up from
     * volume-down so holding one does not cancel the other's chord sequence.
     */
    fun onVolumeKeyDown(
        sourceKey: String,
        bits: List<Int>,
        timing: ComboTiming = ComboTiming.SIMULTANEOUS,
        intervalMs: Int = ComboTiming.DEFAULT_INTERVAL_MS,
    ) {
        if (macroExclusiveActive) return
        phoneComboSequencer.setTarget(sourceKey, bits, timing, intervalMs)
    }

    fun onVolumeKeyUp(
        sourceKey: String,
        bits: List<Int>,
        timing: ComboTiming = ComboTiming.SIMULTANEOUS,
        intervalMs: Int = ComboTiming.DEFAULT_INTERVAL_MS,
    ) {
        phoneComboSequencer.setTarget(sourceKey, emptyList(), timing, intervalMs)
    }

    

    fun onLeftStick(x: Short, y: Short) {
        if (macroExclusiveActive) return
        phoneStickX = x
        phoneStickY = y
    }

    fun onRightStick(x: Short, y: Short) {
        if (macroExclusiveActive) return
        phoneRStickX = x
        phoneRStickY = y
    }

    fun onDpad(dir: Int, pressed: Boolean) {
        if (macroExclusiveActive && pressed) return
        val dirValue = when (dir) {
            GamepadState.DPAD_BIT_UP -> GamepadState.DPAD_UP
            GamepadState.DPAD_BIT_DOWN -> GamepadState.DPAD_DOWN
            GamepadState.DPAD_BIT_LEFT -> GamepadState.DPAD_LEFT
            GamepadState.DPAD_BIT_RIGHT -> GamepadState.DPAD_RIGHT
            else -> dir
        }
        if (pressed) {
            if (isDpadDirectionBlocked(dirValue)) return
            _dpadBits = _dpadBits or dirValue
            onHapticFeedbackPress?.invoke()
        } else {
            _dpadBits = _dpadBits and dirValue.inv()
            onHapticFeedbackRelease?.invoke()
        }
        syncDpadFromButtons()
    }
    /** Batched D-pad update for multi-direction controls (e.g. the integrated d-pad). Fires the
     *  press haptic whenever the reported direction changes to another non-zero direction
     *  (including corner �?cardinal switches), never on release to zero. */
    fun updateDpad(pressed: Int, released: Int) {
        if (macroExclusiveActive) {
            if (pressed == 0) updateDpadLocked(0, released) else return
            return
        }
        updateDpadLocked(pressed, released)
    }

    private fun updateDpadLocked(pressed: Int, released: Int) {
        _dpadBits = (_dpadBits or filterBlockedDpadMask(pressed)) and released.inv()
        if (_dpadBits != 0) onHapticFeedbackPress?.invoke()
        syncDpadFromButtons()
    }

    /** Full release of a multi-direction control: plays the key-release haptic and clears all
     *  D-pad bits. Only invoked by the control when a direction was actually being held. */
    fun updateDpadRelease() {
        onHapticFeedbackRelease?.invoke()
        if (_dpadBits != 0) {
            _dpadBits = 0
            syncDpadFromButtons()
        }
    }

    fun onLeftTrigger(value: Int) {
        if (macroExclusiveActive && value > 0) return
        if (isOutputBlocked(GamepadState.LT)) {
            // 阻止期间不产生输出；若该扳机在阻止前已被按下，同步记录最新行程，
            // 松开阻止按键后按最新值恢复；抬手则取消恢复。
            if (suspendedTriggerValues.containsKey(GamepadState.LT)) {
                if (value == 0) suspendedTriggerValues.remove(GamepadState.LT)
                else suspendedTriggerValues[GamepadState.LT] = value
            }
            phoneLT = 0
            val restored = maxOf(physicalLeftTriggerAnalog, macroLeftTrigger)
            if (_gamepadState.value.leftTrigger != restored) {
                _gamepadState.value = _gamepadState.value.copy(leftTrigger = restored)
            }
            return
        }
        phoneLT = value.toShort()
        _gamepadState.value = _gamepadState.value.copy(
            leftTrigger = maxOf(phoneLT.toInt(), physicalLeftTriggerAnalog, macroLeftTrigger)
        )
    }

    fun onRightTrigger(value: Int) {
        if (macroExclusiveActive && value > 0) return
        if (isOutputBlocked(GamepadState.RT)) {
            if (suspendedTriggerValues.containsKey(GamepadState.RT)) {
                if (value == 0) suspendedTriggerValues.remove(GamepadState.RT)
                else suspendedTriggerValues[GamepadState.RT] = value
            }
            phoneRT = 0
            val restored = maxOf(physicalRightTriggerAnalog, macroRightTrigger)
            if (_gamepadState.value.rightTrigger != restored) {
                _gamepadState.value = _gamepadState.value.copy(rightTrigger = restored)
            }
            return
        }
        phoneRT = value.toShort()
        _gamepadState.value = _gamepadState.value.copy(
            rightTrigger = maxOf(phoneRT.toInt(), physicalRightTriggerAnalog, macroRightTrigger)
        )
    }

    fun onKeyDown(code: Int, source: Any = KeyboardSource.VIRTUAL) {
        if (macroExclusiveActive && source != KeyboardSource.MACRO) return
        if (source == KeyboardSource.VIRTUAL && isKeyboardCodeBlocked(code)) return
        applyKeyboardChanges(down = listOf(code), up = emptyList(), source = source)
    }

    fun onKeyUp(code: Int, source: Any = KeyboardSource.VIRTUAL) {
        applyKeyboardChanges(down = emptyList(), up = listOf(code), source = source)
    }

    /** Emits a single HID report for a mapped chord, including the modifier keys. */
    private fun applyKeyboardChanges(
        down: Collection<Int>,
        up: Collection<Int>,
        source: Any = KeyboardSource.VIRTUAL,
    ) {
        if (!keyboardState.applyChanges(down, up, source)) return
        updateKeyboardShiftState()
        sendKeyboardReport()
    }

    private fun updateKeyboardShiftState() {
        _keyboardShiftActive.value = keyboardState.snapshot().modifier and 0x22 != 0
    }

    fun clearAllKeyboardKeys() {
        externalKeyboard.releaseAll()
        keyboardState.clear()
        updateKeyboardShiftState()
        sendKeyboardReport()
    }

    private fun sendKeyboardReport() {
        heldKeys.value = keyboardState.heldKeys()
        // WiFi/USB drain the queued snapshots in sendInputWithExternalDevices. A keyboard-only
        // GamepadInput would overwrite the host's gamepad/mouse fields with zeroes.
        if (!settings.value.isBluetoothHid) {
            if (!connectionState.value.connected) {
                keyboardState.discardPendingReports()
                inputReports.reset(keyboardState.snapshot())
            } else {
                for (report in keyboardState.drainReports()) inputReports.keyboard(report)
            }
            return
        }
        val report = keyboardState.snapshot()
        keyboardState.discardPendingReports()
        inputReports.reset(report)
        val keys = ByteArray(6)
        report.keys.forEachIndexed { index, key -> keys[index] = key.toByte() }
        viewModelScope.launch {
            connectionManager.sendKeyboardReport(report.modifier.toByte(), keys)
        }
    }

    private suspend fun sendInputWithExternalDevices(input: com.zyz4.gkme.proto.GamepadInput) {
        val generation = connectionManager.inputGeneration
        val reports = inputReports.drain()
        for ((index, report) in reports.withIndex()) {
            if (connectionManager.canForwardExternalInput &&
                (report.keyboard.modifier != 0 || report.keyboard.keys.isNotEmpty())) keyboardFrameAttempts++
            connectionManager.sendGamepadState(input.withExternalInput(report, includeMouseDelta = index == 0), generation)
        }
    }

    fun onTouchpadTouches(touches: List<TouchPoint>) {
        if (macroExclusiveActive) return
        phoneTouches = touches
        val primary = touches.firstOrNull { it.active }
        _gamepadState.value = _gamepadState.value.copy(
            touches = touches,
            touchpadX = primary?.x ?: 0,
            touchpadY = primary?.y ?: 0,
            touchpadTouch = primary != null
        )
    }

    
}

/** Trigger value (0..255) above which a remapped LT/RT counts as pressed. */
private const val PHYSICAL_TRIGGER_MAP_THRESHOLD = 128
private const val PHYSICAL_COMBO_SOURCE = "physical"

/** Home / Select 手势的两个输入来源；同一次按压可能同时来自实体手柄与屏幕按键。 */
private const val HOME_SOURCE_PHYSICAL = "home:physical"
private const val HOME_SOURCE_VIRTUAL = "home:virtual"

/** 宏录制采样间隔（毫秒）。 */
private const val MACRO_SAMPLE_INTERVAL_MS = 12L

/**
 * 输入未变化时的重发间隔。主机端依赖持续输入做保活/丢包恢复，因此空闲也不能完全停发；
 * 500 ms 足够覆盖 UDP 丢包与 HID 空闲，同时把空载发送量降到原来的 1/20（500 Hz 时）。
 */
private const val IDLE_RESEND_INTERVAL_NANOS = 500_000_000L

/** 手柄输出中的鼠标键位掩码（与 GamepadState 的 MOUSE_* 位一致）。 */
private val MOUSE_OUTPUT_BITS =
    GamepadState.MOUSE_LMB or GamepadState.MOUSE_RMB or GamepadState.MOUSE_MMB or
        GamepadState.MOUSE_BACK or GamepadState.MOUSE_FORWARD

/** 4/8 向按钮模式下，每根摇杆各用一个组合键 source，方向切换即整体替换目标。 */
private const val PHYSICAL_LEFT_STICK_SOURCE = "stick:left"
private const val PHYSICAL_RIGHT_STICK_SOURCE = "stick:right"

/** 摇杆映射为鼠标时的最大速度（满偏转，px/s）。 */
private const val PHYSICAL_STICK_MOUSE_SPEED_PX_PER_SEC = 2000f

/** Short-axis magnitude that maps to full deflection for physical stick shaping. */
private const val PHYSICAL_STICK_FULL_SCALE = 32767f

/** 触摸板轻点模拟按键的按住时长；第二击在此时间前到达会取消释放并衔接拖拽。 */
private const val PHYSICAL_TOUCHPAD_CLICK_HOLD_MS = 40L

/**
 * 蓝牙 / 本机模式仍按传统滚轮单位（1 单位 = 1 格）下发，WiFi/USB 则是 120 计数
 * 的高精度单位。触摸板手势以高精度单位计算，因此前者需要除以该系数。
 * 与屏幕鼠标板 `doScroll` 的 `scrollFactor` 保持一致。
 */
private const val PHYSICAL_TOUCHPAD_TRADITIONAL_WHEEL_DIVISOR = 33f
