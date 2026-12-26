package com.zyz4.gkme

import com.zyz4.gkme.i18n.AppLocale
import com.zyz4.gkme.R
import androidx.lifecycle.lifecycleScope

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.view.Display
import android.media.session.MediaSession
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.net.toUri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.zyz4.gkme.controlled.GamepadInjector
import com.zyz4.gkme.controlled.HapticInjector
import com.zyz4.gkme.haptic.HapticSource
import com.zyz4.gkme.haptic.PhoneHdHaptics
import com.zyz4.gkme.model.AudioDevice
import com.zyz4.gkme.model.AdaptiveTriggerDevice
import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.model.AppSettings
import com.zyz4.gkme.model.ComboTiming
import com.zyz4.gkme.model.ConnectionMode
import com.zyz4.gkme.model.ControlType
import com.zyz4.gkme.model.HapticEffect
import com.zyz4.gkme.model.Macro
import com.zyz4.gkme.model.SettingsButtonDirection
import com.zyz4.gkme.model.VibrationType
import com.zyz4.gkme.service.ConnectionPhase
import com.zyz4.gkme.service.FloatingOverlayService
import com.zyz4.gkme.service.SessionKeepAliveService
import com.zyz4.gkme.view.FloatingEditorPanel
import com.zyz4.gkme.view.AutoHoldController
import com.zyz4.gkme.view.GamepadLayout
import com.zyz4.gkme.view.ExternalInputFrameLayout
import com.zyz4.gkme.view.LayoutGlobalSettingsPanel
import com.zyz4.gkme.view.SettingsButtonWheelView
import com.zyz4.gkme.view.addComboTimingControls
import com.zyz4.gkme.input.AdaptiveTriggerHandler
import com.zyz4.gkme.input.ExternalKeyboardPassthrough
import com.zyz4.gkme.input.PhysicalControllerHandler
import com.zyz4.gkme.input.SdlPlatform
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    internal val viewModel: GkViewModel by viewModels()
    internal lateinit var gamepadLayout: GamepadLayout
    internal lateinit var floatingController: FloatingModeController
    internal val floatingEditor: FloatingEditorPanel by lazy { createFloatingEditor() }
    internal var layoutGlobalSettingsPanel: LayoutGlobalSettingsPanel? = null
    internal var curveZoomOverlay: com.zyz4.gkme.view.CurveZoomOverlay? = null
    /** 编辑模式下重叠控件的澄清选择弹窗。 */
    internal var overlapSelectionPopup: com.zyz4.gkme.view.OverlapSelectionPopup? = null
    /** 设置按钮轮盘（仅屏幕中心显示，不拦截触摸）。 */
    internal var settingsButtonWheel: SettingsButtonWheelView? = null
    /** 杂项页中每个方向的操作下拉框。 */
    internal val settingsButtonActionSpinners = mutableMapOf<SettingsButtonDirection, Spinner>()
    /** 杂项页中每个方向对应的整行，用于 4/8 方向模式切换时隐藏斜向行。 */
    internal val settingsButtonActionRows = mutableMapOf<SettingsButtonDirection, View>()
    /** 同步下拉框选中项时抑制回调，避免把同步写回设置。 */
    internal var settingsButtonActionsSyncing = false
    internal val controlViews = mutableMapOf<String, View>()
    /** 自动保持锁存的共享状态：同一输出（手柄位/键盘键值）上的普通控件松开时同步取消。 */
    internal val autoHoldController = AutoHoldController()
    internal val touchpadLabels = mutableListOf<TextView>()
    internal val mousepadLabels = mutableListOf<TextView>()
    internal var discoverableRequested = false
    internal var vibrationPollingJob: kotlinx.coroutines.Job? = null
    internal var audioPollingJob: kotlinx.coroutines.Job? = null
    internal var shizukuPollingJob: kotlinx.coroutines.Job? = null
    internal var localStartPending = false
    /** 用户点击“启动服务”后因缺少蓝牙权限而挂起的蓝牙模式启动请求。 */
    internal var pendingBluetoothStart = false
    internal var pendingForwardMicrophone = false
    /** 是否有一次更新检查正在进行，避免手动连点重复请求。 */
    internal var updateCheckRunning = false
    internal var lastAppliedSettings: AppSettings? = null
    internal var lastPresetInfos: Any? = null
    internal var lastPresetCurrentName: String? = null

    // ── 宏：录制按钮 / 详情页 / 导出 ──
    internal var macroRecordingMode = false
    internal var macroRecordingActive = false
    internal var macroDetailRoot: View? = null
    /** 详情页的侧栏 + 内容外壳，用于入场/退场时做轻微上滑。 */
    internal var macroDetailShell: View? = null
    internal var macroDetailList: FrameLayout? = null
    internal var macroDetailContent: View? = null
    internal var macroDetailDraft: Macro? = null
    internal var macroDetailPage = 0
    internal var macroDetailChips: MutableList<Button> = mutableListOf()
    internal var macroDetailChipDrawables: MutableList<com.zyz4.gkme.view.SidebarItemDrawable> = mutableListOf()
    internal var macroDetailChipAnimators: MutableList<android.animation.AnimatorSet?> = mutableListOf()
    internal var macroDetailTitle: TextView? = null
    internal var pendingMacroExport: Macro? = null

    private var floatingStartedAt = 0L
    private var pendingFloatingStart = false
    // Set when this launch was started by an AOA attach intent; auto-start
    // must not race it into the saved (possibly WiFi) mode.
    internal var pendingAoaIntent = false
    private val FLOATING_RESUME_GUARD_MS = 2000L

    internal var audioControllerDeviceEntries: List<AudioDevice> = emptyList()
    internal var adaptiveTriggerDeviceEntries: List<AdaptiveTriggerDevice> = emptyList()
    internal var adaptiveTriggerUserSelecting = false

    private var mediaSession: MediaSession? = null

    private val keyboardInputManager by lazy { getSystemService(InputManager::class.java) }
    internal val externalMouseController by lazy { ExternalMouseController(this) }
    internal val externalKeyboardDiagnostics = ExternalKeyboardDiagnostics()
    internal val physicalControllerDiagnostics by lazy { PhysicalControllerDiagnostics(this) }
    private val keyboardDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = externalMouseController.updateCapture()
        override fun onInputDeviceRemoved(deviceId: Int) {
            viewModel.externalKeyboard.releaseDevice(deviceId)
            viewModel.externalMouse.releaseDevice(deviceId)
            externalMouseController.updateCapture()
        }
        // A changed layout/source must not leave the previous usages held.
        override fun onInputDeviceChanged(deviceId: Int) {
            viewModel.externalKeyboard.releaseDevice(deviceId)
            viewModel.externalMouse.releaseDevice(deviceId)
            externalMouseController.updateCapture()
        }
    }

    /** 自适应扳机的手机马达是否已被 HD 通路接管。 */
    private var phoneHdAdaptiveOwned = false

    internal val vibrator: Vibrator by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as Vibrator
        }
    }

    internal val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.all { it.value }) {
            // 仅在“启动蓝牙模式”流程中申请：授权成功后继续启动服务。
            if (pendingBluetoothStart) {
                pendingBluetoothStart = false
                checkBluetoothOnAndStart()
            }
        } else {
            pendingBluetoothStart = false
            showToast(getString(R.string.i18n_bluetooth_permission_is_required_for_blu))
        }
    }

    private val joyConLightPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && physicalControllerHandler.driver == com.zyz4.gkme.model.ControllerDriver.JOY_CON_PAIR) {
            physicalControllerHandler.reconnect()
        }
    }

    internal fun requestJoyConLightPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val permission = android.Manifest.permission.BLUETOOTH_CONNECT
        if (ContextCompat.checkSelfPermission(this, permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            joyConLightPermissionLauncher.launch(permission)
        }
    }

    /** 蓝牙运行时权限（Android 12+）是否已全部授予。低版本安装时即授予，无需申请。 */
    internal fun hasBluetoothRuntimePermissions(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return android.Manifest.permission.BLUETOOTH_CONNECT.let {
            ContextCompat.checkSelfPermission(this, it) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        } && android.Manifest.permission.BLUETOOTH_ADVERTISE.let {
            ContextCompat.checkSelfPermission(this, it) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }

    /**
     * 启动蓝牙模式：应用启动时不申请蓝牙权限，只有用户启动蓝牙模式时才在此处按需申请；
     * 已授权则直接检查蓝牙开关并启动服务。
     */
    // BLUETOOTH_CONNECT / BLUETOOTH_ADVERTISE 是编译期内联常量，低版本读取不会崩溃。
    @SuppressLint("InlinedApi")
    internal fun startBluetoothModeWithPermission() {
        if (hasBluetoothRuntimePermissions()) {
            checkBluetoothOnAndStart()
        } else {
            pendingBluetoothStart = true
            bluetoothPermissionLauncher.launch(
                arrayOf(
                    android.Manifest.permission.BLUETOOTH_CONNECT,
                    android.Manifest.permission.BLUETOOTH_ADVERTISE,
                )
            )
        }
    }

    /**
     * 服务未启动时 Home + Select 长按 3 秒：立即切到蓝牙模式、取消当前配对，
     * 并在配对信息清理完成后启动蓝牙服务进入可发现/配对新设备流程。
     */
    internal fun switchToBluetoothNewPairing() {
        val a = this
        if (!a.viewModel.connectionManager.settingsLoaded.value) return
        if (a.viewModel.connectionState.value.phase != ConnectionPhase.IDLE) return
        // 取消进行中的本机 / 蓝牙挂起启动，避免稍后仍按旧模式把服务拉起。
        a.localStartPending = false
        a.stopShizukuPolling()
        a.pendingBluetoothStart = false
        a.discoverableRequested = false
        a.viewModel.updateConnectionMode(ConnectionMode.BLUETOOTH)
        if (a.settingsInflated) {
            a.selectChipGroup(
                listOf(R.id.btnConnWifi, R.id.btnConnBluetooth, R.id.btnConnUsb, R.id.btnConnLocal),
                ConnectionMode.BLUETOOTH.ordinal,
            )
            a.updateSettingsVisibility(ConnectionMode.BLUETOOTH)
        }
        a.viewModel.unpairDevice {
            // 必须等配对地址清理完成后再启动，否则蓝牙传输会按旧地址回连。
            a.startBluetoothModeWithPermission()
        }
    }

    internal val bluetoothEnableLauncher = registerForActivityResult(
        NoUserLeaveHintContract(ActivityResultContracts.StartActivityForResult())
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            viewModel.startServer()
        } else {
            showToast(getString(R.string.i18n_turn_on_bluetooth_to_use_bluetooth_mode))
        }
    }

    internal val discoverableLauncher = registerForActivityResult(
        NoUserLeaveHintContract(ActivityResultContracts.StartActivityForResult())
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_CANCELED) {
            discoverableRequested = false
            if (viewModel.settings.value.connectionMode == ConnectionMode.BLUETOOTH) {
                showToast(getString(R.string.i18n_bluetooth_discoverable_denied))
            }
        }
    }

    internal val importPresetLauncher = registerForActivityResult(
        NoUserLeaveHintContract(ActivityResultContracts.OpenDocument())
    ) { uri ->
        uri?.let { importPresetFromUri(it) }
    }

    internal val exportPresetLauncher = registerForActivityResult(
        NoUserLeaveHintContract(ActivityResultContracts.CreateDocument("application/json"))
    ) { uri ->
        uri?.let { exportPresetToUri(it) }
    }

    internal val importMacroLauncher = registerForActivityResult(
        NoUserLeaveHintContract(ActivityResultContracts.OpenDocument())
    ) { uri ->
        uri?.let { importMacroFromUri(it) }
    }

    internal val exportMacroLauncher = registerForActivityResult(
        NoUserLeaveHintContract(ActivityResultContracts.CreateDocument("application/json"))
    ) { uri ->
        uri?.let { exportMacroToUri(it) }
    }

    internal val exportAppearanceLauncher = registerForActivityResult(
        NoUserLeaveHintContract(ActivityResultContracts.CreateDocument("application/zip"))
    ) { uri ->
        uri?.let { exportAppearanceToUri(it) }
    }

    internal val importAppearanceLauncher = registerForActivityResult(
        NoUserLeaveHintContract(ActivityResultContracts.OpenDocument())
    ) { uri ->
        uri?.let { importAppearanceFromUri(it) }
    }

    internal val overlayPermissionLauncher = registerForActivityResult(
        NoUserLeaveHintContract(ActivityResultContracts.StartActivityForResult())
    ) {
        if (Settings.canDrawOverlays(this)) {
            continueEnterFloating()
        } else {
            showToast(getString(R.string.i18n_overlay_permission_is_required_for_float))
        }
    }

    internal val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        if (pendingFloatingStart) {
            pendingFloatingStart = false
            startFloatingMode()
        }
    }

    internal val microphonePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val wasPending = pendingForwardMicrophone
        pendingForwardMicrophone = false
        if (granted) {
            if (wasPending) viewModel.updateForwardMicrophone(true)
        } else {
            if (wasPending) {
                showToast(getString(R.string.i18n_microphone_permission_is_required))
            }
            syncAudioUI()
        }
    }

    private val displayManager by lazy { getSystemService(DISPLAY_SERVICE) as DisplayManager }

    internal lateinit var physicalControllerHandler: PhysicalControllerHandler

    internal val adaptiveTriggerHandler: AdaptiveTriggerHandler by lazy {
        AdaptiveTriggerHandler(
            physicalControllerHandler,
            phoneVibration = { left, right, leftFreqHz, rightFreqHz ->
                vibratePhoneForAdaptive(left, right, leftFreqHz, rightFreqHz)
            },
            controllerVibration = { index, left, right, leftFreqHz, rightFreqHz ->
                vibrateControllerForAdaptive(index, left, right, leftFreqHz, rightFreqHz)
            },
        )
    }

    internal val audioPlaybackService: com.zyz4.gkme.service.AudioPlaybackService
        get() = viewModel.connectionManager.audioPlaybackService

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            checkDeviceRotation()
        }
    }

    @Suppress("DEPRECATION")
    internal fun checkDeviceRotation() {
        val inverted = windowManager.defaultDisplay.rotation == Surface.ROTATION_270
        viewModel.setDeviceInverted(inverted)
        if (inSettings) updateGyroLandscapeInvertedNote(inverted)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        hideSystemBars()
        // Register the appearance image-picker launchers before the activity is resumed. This
        // must stay ahead of the license gate because the gate may defer the main UI until the
        // user taps "agree" (too late for registerForActivityResult).
        setupAppearanceImageLaunchers()
        // 首次启动必须先接受 GPLv3；未接受时不构建主界面，也不会启动任何服务。
        if (!ensureLicenseAgreement(onAccepted = { startMainContent() })) return
        startMainContent()
    }

    private fun startMainContent() {
        setContentView(R.layout.activity_main)
        gamepadLayout = findViewById(R.id.gamepadLayout)
        findViewById<ExternalInputFrameLayout>(R.id.externalInputRoot).onExternalKeyPreIme = { event ->
            dispatchJoyConKeyEvent(event) || dispatchExternalKeyboardEvent(event, "pre_ime")
        }
        floatingController = FloatingModeController(this)
        physicalControllerHandler = PhysicalControllerHandler(this)
        // 后台 evdev 源不经过 Activity 的 dispatch，状态变化后主动同步给 ViewModel。
        physicalControllerHandler.onStateChanged = { syncPhysicalControllerState() }
        if (BuildConfig.DEBUG) {
            physicalControllerDiagnostics.start(lifecycleScope, physicalControllerHandler, viewModel.connectionState)
        }
        setupMediaSession()
        keyboardInputManager.registerInputDeviceListener(keyboardDeviceListener, Handler(Looper.getMainLooper()))
        setupGamepadLayoutListener()
        externalMouseController.install()
        viewModel.onHapticFeedbackPress = { performHaptic(isPress = true) }
        viewModel.onHapticFeedbackRelease = { performHaptic(isPress = false) }
        // Home 键手势（实体手柄 / 屏幕按键）：未启动时 1 秒启动；已启动时 5 秒停止；
        // 未启动时 Home + Select 3 秒切换到蓝牙模式、取消当前配对并开始配对新设备。
        viewModel.onHomeLongPressStart = { startServiceOnly() }
        viewModel.onHomeLongPressStop = { stopServiceOnly() }
        viewModel.onHomeSelectLongPress = { switchToBluetoothNewPairing() }
        gamepadLayout.applyAppearance(viewModel.withEffectiveAppearance(viewModel.settings.value))
        Handler(Looper.getMainLooper()).postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            // 首帧之后再初始化 Shizuku 监听与 RichTap 预置资源，避免拖慢启动。
            // 注册 Shizuku 监听（本机模式使用），以便连接页正确显示授权条目状态。
            GamepadInjector.init(this)
            // 高清震动（HD）进程内 RichTap；本机不支持时自动回退普通震动。
            HapticInjector.init(this)
            physicalControllerHandler.start()
            ensureSettingsInflated()
        }, 500L)
        Handler(Looper.getMainLooper()).postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            // 每 3 天通过 GitHub Releases API 静默检查一次更新；失败或已是最新时不打扰用户。
            if (!isScreenOff && !floatingController.isActive) maybeCheckForUpdates()
        }, AUTO_UPDATE_CHECK_START_DELAY_MS)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    isScreenOff -> exitScreenOffMode()
                    macroDetailRoot?.visibility == View.VISIBLE -> hideMacroDetail()
                    macroRecordingMode -> {
                        if (macroRecordingActive) finishMacroRecording()
                        else cancelMacroRecordingFlow()
                    }
                    previewZoomVisible -> hidePreviewZoom()
                    isCurveZoomVisible() -> hideCurveZoom()
                    layoutGlobalSettingsPanel?.isCurveOverlayVisible() == true -> layoutGlobalSettingsPanel?.hideCurveOverlay()
                    isLayoutGlobalSettingsVisible() -> hideLayoutGlobalSettings()
                    gamepadLayout.isEditModeActive() -> {
                        CustomDialog.showConfirm(
                            context = this@MainActivity,
                            title = getString(R.string.i18n_exit_editing),
                            message = getString(R.string.i18n_discard_changes_17a8d0),
                            positiveText = getString(R.string.i18n_discard),
                            onPositive = {
                                discardLayoutEdits()
                            }
                        )
                    }
                    inSettings -> hideSettings()
                }
            }
        })
        observeState()
        // An explicit accessory attach must win over the saved auto-start
        // mode: the PC already switched the phone, so USB mode is started
        // first and autoStartService then sees a live service and backs off.
        handleAoaAccessoryIntent(intent)
        autoStartService()
        setupUsbAudioCallbacks()
        displayManager.registerDisplayListener(displayListener, null)
        checkDeviceRotation()
        // Bring up the SDL Java glue (without claiming USB HID). Phone audio uses
        // AAudio directly (see AudioOutput) and never touches SDL.
        runCatching { SdlPlatform.ensureCore(this) }
    }

    private fun setupUsbAudioCallbacks() {
        val a = this
        a.audioPlaybackService.supportsVoiceCoilPcm = { index ->
            a.physicalControllerHandler.controllerSupportsVoiceCoilPcm(index)
        }
        a.audioPlaybackService.supportsControllerAudio = { index ->
            a.physicalControllerHandler.controllerSupportsAudio(index)
        }
        a.audioPlaybackService.onVoiceCoilPcm = { index, frame ->
            a.physicalControllerHandler.submitVoiceCoilFrame(index, frame)
        }
        a.audioPlaybackService.onControllerAudioPcm = { index, frame ->
            a.physicalControllerHandler.submitControllerAudioFrame(index, frame)
        }
        a.audioPlaybackService.supportsHdRumble = { index ->
            a.physicalControllerHandler.controllerSupportsHdRumble(index)
        }
        a.audioPlaybackService.onHdRumble = { index, bands ->
            a.physicalControllerHandler.setControllerHdRumble(
                index,
                bands.leftHighFreq, bands.leftHighAmp, bands.leftLowFreq, bands.leftLowAmp,
                bands.rightHighFreq, bands.rightHighAmp, bands.rightLowFreq, bands.rightLowAmp,
            )
        }
    }

    @SuppressLint("ObsoleteSdkInt")
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.hide(WindowInsets.Type.navigationBars())
            window.insetsController?.systemBarsBehavior =
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
        }
    }

    override fun onDestroy() {
        dismissOverlapSelectionPicker()
        stopLogPageUpdates()
        if (macroRecordingMode) {
            viewModel.cancelMacroRecording()
            macroRecordingMode = false
            macroRecordingActive = false
        }
        if (isFinishing) viewModel.stopAllMacros()
        if (::gamepadLayout.isInitialized) {
            if (BuildConfig.DEBUG) physicalControllerDiagnostics.stop()
            viewModel.releaseExternalInput()
            externalMouseController.updateCapture(paused = true)
            keyboardInputManager.unregisterInputDeviceListener(keyboardDeviceListener)
            if (floatingController.isActive) {
                runCatching { floatingController.exit() }
                stopService(Intent(this, FloatingOverlayService::class.java))
            }
            physicalControllerHandler.stop()
            mediaSession?.release()
            displayManager.unregisterDisplayListener(displayListener)
        }
        // 只有用户真正结束页面时才停止保活；系统回收/配置变化导致的 onDestroy
        // 不应把前台服务一起停掉，否则进程会立刻退回 cached 状态。
        if (isFinishing) SessionKeepAliveService.stop(this)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // 从系统设置返回：刷新保活卡片，并给已在运行的会话保活服务补挂悬浮窗。
        if (settingsInflated) renderKeepAliveSettingsUI()
        SessionKeepAliveService.ensureOverlay(this)
        if (viewModel.connectionState.value.phase != ConnectionPhase.IDLE) {
            // Shizuku 监听在首帧后 500ms 才初始化；首次同步可能失败，这里兜底重试。
            ensureKeepAliveGranted()
        }
        if (!::gamepadLayout.isInitialized) return
        // 回到前台：Activity 的 dispatch 会重新驱动手柄状态，交还输入。
        if (::physicalControllerHandler.isInitialized) {
            physicalControllerHandler.setBackgroundInputActive(false)
        }
        gamepadLayout.post { externalMouseController.updateCapture() }
        if (::floatingController.isInitialized && floatingController.isActive &&
            android.os.SystemClock.elapsedRealtime() - floatingStartedAt > FLOATING_RESUME_GUARD_MS
        ) {
            exitFloatingMode()
        }
    }

    override fun onPause() {
        // 手指按住设置按钮时若窗口失焦（返回桌面、权限弹窗等），避免轮盘残留在屏幕上。
        hideSettingsButtonWheel()
        dismissOverlapSelectionPicker()
        // 悬浮模式/切后台后 Activity 不再收到 key/motion 事件，改由后台状态源接管：
        //  - 轮询型 backend（USB / SDL3 HIDAPI）继续更新 controllerState，由 facade 推给
        //    ViewModel；
        //  - 事件型 backend（InputManager / DualSense 蓝牙）由 evdev 读取补齐。
        if (::physicalControllerHandler.isInitialized) {
            physicalControllerHandler.setBackgroundInputActive(true)
        }
        if (::gamepadLayout.isInitialized) {
            viewModel.releaseExternalInput()
            physicalControllerHandler.releaseJoyConInput()
            externalMouseController.updateCapture(paused = true)
            // 没有悬浮窗时要靠前台服务把进程保持在 FOREGROUND_SERVICE 优先级，
            // 否则系统会把它当成 cached 进程回收，输入转发随之中断。
            syncSessionKeepAlive()
        }
        super.onPause()
    }

    /**
     * 本机模式下服务已启动时，用户每次最小化应用（Home / 最近任务）都自动进入悬浮模式，
     * 无需再手动点按悬浮按钮。
     *
     * 注意：本应用自己启动其他 Activity（图片/文件选择、系统设置、外部链接等）时，
     * 系统同样会回调 [onUserLeaveHint]。这些跳转的 Intent 必须带上
     * [Intent.FLAG_ACTIVITY_NO_USER_ACTION]（见 [noUserLeaveHint] 与
     * [NoUserLeaveHintContract]），否则会被误判成用户最小化应用。
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        maybeAutoEnterFloating()
    }

    private fun maybeAutoEnterFloating() {
        // 协议门槛尚未通过时主界面还没构建，此时不要初始化 ViewModel 或触碰手柄布局。
        if (!::gamepadLayout.isInitialized) return
        if (viewModel.settings.value.connectionMode != ConnectionMode.LOCAL) return
        if (!viewModel.settings.value.autoEnterFloating) return
        if (viewModel.connectionState.value.phase == ConnectionPhase.IDLE) return
        if (!::floatingController.isInitialized || floatingController.isActive) return
        // 悬浮启动的权限流程进行中时不再重复触发，避免权限对话框反复弹出。
        if (pendingFloatingStart) return
        // 缺少悬浮窗权限时 enterFloatingMode 会跳转授权页；这里不主动触发，避免
        // 每次最小化都弹出授权流程。授权后由启动服务/手动入口进入。
        if (!Settings.canDrawOverlays(this)) return
        if (gamepadLayout.isEditModeActive()) return
        enterFloatingMode()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAoaAccessoryIntent(intent)
        if (intent.getBooleanExtra(FloatingOverlayService.EXTRA_EXIT_FLOATING, false)) {
            exitFloatingMode()
        }
    }

    /**
     * AOA cold start / re-attach: Android delivers
     * `USB_ACCESSORY_ATTACHED` to this activity when the PC sends the AOA START
     * handshake and the manifest accessory filter matches GKME.
     */
    private fun handleAoaAccessoryIntent(intent: Intent?) {
        if (intent?.action != UsbManager.ACTION_USB_ACCESSORY_ATTACHED) return
        val accessory = IntentCompat.getParcelableExtra(
            intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java,
        ) ?: (getSystemService(Context.USB_SERVICE) as? UsbManager)?.accessoryList?.firstOrNull()
        accessory ?: return
        pendingAoaIntent = true
        // A cold start may deliver the attach intent before DataStore has
        // loaded the saved connection mode; starting the service then would
        // persist a default-valued settings object over the user's choices.
        lifecycleScope.launch {
            viewModel.connectionManager.settingsLoaded.first { it }
            viewModel.onAoaAccessoryAttached(accessory)
        }
    }

    // ── Floating mode ──────────────────────────────────────

    internal fun enterFloatingMode() {
        if (::floatingController.isInitialized && floatingController.isActive) return
        if (gamepadLayout.isEditModeActive()) {
            showToast(getString(R.string.i18n_exit_edit_mode_first))
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                "package:$packageName".toUri(),
            )
            overlayPermissionLauncher.launch(intent)
            return
        }
        continueEnterFloating()
    }

    private fun continueEnterFloating() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            pendingFloatingStart = true
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startFloatingMode()
    }

    private fun startFloatingMode() {
        if (floatingController.isActive) return
        if (isScreenOff) exitScreenOffMode()
        if (inSettings) hideSettings()
        ContextCompat.startForegroundService(this, Intent(this, FloatingOverlayService::class.java))
        floatingController.enter()
        // 悬浮模式自己的前台服务已接管保活，避免出现两条常驻通知。
        SessionKeepAliveService.stop(this)
        floatingStartedAt = android.os.SystemClock.elapsedRealtime()
        moveTaskToBack(true)
        showToast(getString(R.string.i18n_floating_mode_enabled_tap_the_floating_b))
    }

    internal fun exitFloatingMode() {
        if (!::floatingController.isInitialized || !floatingController.isActive) return
        runCatching { floatingController.exit() }
        stopService(Intent(this, FloatingOverlayService::class.java))
        // 退出悬浮后如果会话仍在运行，交回会话保活服务。
        syncSessionKeepAlive()
        showToast(getString(R.string.i18n_exited_floating_mode))
    }

    /**
     * 让 [SessionKeepAliveService] 与当前会话状态保持一致。
     *
     * 会话（本机虚拟手柄 / 控制端连接）运行期间保持一个前台服务，使进程在应用切到
     * 后台、且没有悬浮窗时仍处于 `FOREGROUND_SERVICE` 优先级，避免被系统按 cached
     * 进程回收。被控端与悬浮模式已经有自己的前台服务，此时不再重复启动。
     */
    internal fun syncSessionKeepAlive() {
        val settings = viewModel.settings.value
        val sessionActive = viewModel.connectionState.value.phase != ConnectionPhase.IDLE
        val hasOwnForegroundService =
            (settings.connectionMode == ConnectionMode.WIFI && settings.controlType == ControlType.CONTROLLED) ||
                (::floatingController.isInitialized && floatingController.isActive)
        if (sessionActive && !hasOwnForegroundService) {
            SessionKeepAliveService.start(this)
            // 用 Shizuku 直接补齐悬浮窗/电池白名单，避免用户手动去系统设置。
            ensureKeepAliveGranted()
        } else {
            SessionKeepAliveService.stop(this)
        }
    }

    internal var pointerCaptureNeeded = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!::gamepadLayout.isInitialized) return
        if (!hasFocus) {
            viewModel.releaseExternalInput()
            if (::physicalControllerHandler.isInitialized) physicalControllerHandler.releaseJoyConInput()
        }
        externalMouseController.updateCapture(paused = !hasFocus)
        if (hasFocus) {
            hideSystemBars()
            if (pointerCaptureNeeded) {
                Handler(Looper.getMainLooper()).postDelayed({
                    externalMouseController.updateCapture()
                }, 500)
            }
        }
    }

    // ── MediaSession (intercept volume keys before system) ──

    private fun setupMediaSession() {
        mediaSession = MediaSession(this, "GKME").apply {
            isActive = true
        }
    }

    // ── Dialog fields ──────────────────────────────────────

    internal var addDialog: Dialog? = null
    internal var addCounter = 0
    internal var inSettings = false
    internal var isScreenOff = false
    internal var currentSettingsCategory = 0
    internal var settingsInflated = false
    internal var settingsLogListener: ((String) -> Unit)? = null
    internal var settingsLogRefreshPending = false
    internal val settingsLogHandler = Handler(Looper.getMainLooper())

    /** 保活授权请求是否在途，避免重复跑 Shizuku 授权流程。 */
    internal var keepAliveGrantInFlight = false
    internal var outputPickerDialog: Dialog? = null
    internal val sidebarItemDrawables = mutableMapOf<Int, com.zyz4.gkme.view.SidebarItemDrawable>()
    internal val sidebarAnimators = mutableMapOf<Int, android.animation.AnimatorSet>()
    internal var settingsRevealAnimator: android.animation.Animator? = null

    internal var gameVibrationDeviceEntries: List<com.zyz4.gkme.model.VibrationDevice> =
        listOf(com.zyz4.gkme.model.VibrationDevice.PHONE, com.zyz4.gkme.model.VibrationDevice.NONE)

    /** Controller indices backing the physical-controller input spinner; -1 = 不使用手柄. */
    internal var inputControllerIndices: List<Int> = listOf(-1)

    /** True while the user is picking a physical-controller input from the spinner. */
    internal var inputControllerUserSelecting = false

    /** True while the user is picking the physical-controller driver from the spinner. */
    internal var controllerDriverUserSelecting = false

    /** Drivers backing the physical-controller driver spinner; AUTO is the default choice. */
    internal var controllerDriverEntries: List<com.zyz4.gkme.model.ControllerDriver> =
        listOf(com.zyz4.gkme.model.ControllerDriver.AUTO) +
            com.zyz4.gkme.model.ControllerDriver.entries.filter {
                it != com.zyz4.gkme.model.ControllerDriver.AUTO
            }

    /** True while the user is picking a game-rumble device from the spinner. */
    internal var gameVibrationUserSelecting = false

    /** True while the user is picking a voice-coil device from the spinner. */
    internal var voiceCoilUserSelecting = false

    /** True while the user is picking a controller-audio device from the spinner. */
    internal var controllerAudioUserSelecting = false

    /** True while the user is picking a gyro source from the spinner. */
    internal var gyroSourceUserSelecting = false

    /** Devices backing the voice-coil spinner. */
    internal var voiceCoilDeviceEntries: List<com.zyz4.gkme.model.AudioDevice> =
        listOf(com.zyz4.gkme.model.AudioDevice.PHONE_MOTOR)

    /** Sources backing the gyro-source spinner. */
    internal var gyroSourceEntries: List<com.zyz4.gkme.model.GyroSource> =
        listOf(com.zyz4.gkme.model.GyroSource.PHONE, com.zyz4.gkme.model.GyroSource.NONE)

    // Appearance image pickers
    internal var bgImagePickerLauncher: androidx.activity.result.ActivityResultLauncher<String>? = null
    internal var btnImagePickerLauncher: androidx.activity.result.ActivityResultLauncher<String>? = null
    internal var joyBaseImagePickerLauncher: androidx.activity.result.ActivityResultLauncher<String>? = null
    internal var joyCapImagePickerLauncher: androidx.activity.result.ActivityResultLauncher<String>? = null
    internal var tpImagePickerLauncher: androidx.activity.result.ActivityResultLauncher<String>? = null
    internal var padImagePickerLauncher: androidx.activity.result.ActivityResultLauncher<String>? = null

    // ── Input dispatch ─────────────────────────────────────

    private fun isPhysicalGamepadKey(code: Int): Boolean = code == KeyEvent.KEYCODE_BUTTON_1 ||
        code == KeyEvent.KEYCODE_DPAD_UP ||
        code == KeyEvent.KEYCODE_DPAD_DOWN ||
        code == KeyEvent.KEYCODE_DPAD_LEFT ||
        code == KeyEvent.KEYCODE_DPAD_RIGHT ||
        code == KeyEvent.KEYCODE_BUTTON_A ||
        code == KeyEvent.KEYCODE_BUTTON_B ||
        code == KeyEvent.KEYCODE_BUTTON_X ||
        code == KeyEvent.KEYCODE_BUTTON_Y ||
        code == KeyEvent.KEYCODE_BUTTON_L1 ||
        code == KeyEvent.KEYCODE_BUTTON_R1 ||
        code == KeyEvent.KEYCODE_BUTTON_L2 ||
        code == KeyEvent.KEYCODE_BUTTON_R2 ||
        code == KeyEvent.KEYCODE_BUTTON_SELECT ||
        code == KeyEvent.KEYCODE_BUTTON_START ||
        code == KeyEvent.KEYCODE_BUTTON_THUMBL ||
        code == KeyEvent.KEYCODE_BUTTON_THUMBR ||
        code == KeyEvent.KEYCODE_BUTTON_MODE ||
        code == KeyEvent.KEYCODE_MEDIA_RECORD

    /** True when [event] is a BACK key coming from a gamepad/joystick rather than the
     *  system back key or back gesture. Some controllers report their B button as
     *  KEYCODE_BACK, which would otherwise leave screen-off mode. */
    // 这里只是识别手柄来源的 BACK，不拦截系统返回手势/返回键，故与手势返回无关。
    @SuppressLint("GestureBackNavigation")
    private fun isGamepadBackEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return false
        val source = event.source
        if (source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD) return true
        if (source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK) return true
        val device = InputDevice.getDevice(event.deviceId) ?: return false
        return device.sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
            device.sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
    }

    private fun dispatchJoyConKeyEvent(event: KeyEvent): Boolean {
        // A Joy-Con direction key can reach Android as KEYCODE_UNKNOWN with a Linux scan code.
        if (!::physicalControllerHandler.isInitialized ||
            !physicalControllerHandler.handleJoyConKeyEvent(event)
        ) return false
        syncPhysicalControllerState()
        return true
    }

    // AppCompatActivity/ComponentActivity 将该方法标记为 RestrictTo，但自定义物理手柄按键
    // 分发（含 screen-off 模式下吞掉手柄 BACK）必须在 Activity 层拦截，重写是唯一入口。
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Before accepting the license, let the agreement page handle its own keys.
        if (!::gamepadLayout.isInitialized) return super.dispatchKeyEvent(event)
        if (dispatchJoyConKeyEvent(event)) return true
        if (externalMouseController.consumeSideButtonKey(event)) return true
        if (dispatchExternalKeyboardEvent(event, "activity")) return true
        // In screen-off mode the gamepad is meant for gameplay: swallow controller
        // BACK events (e.g. the B button) so only the real back key/gesture exits.
        if (isScreenOff && isGamepadBackEvent(event)) return true
        if (::physicalControllerHandler.isInitialized &&
            isPhysicalGamepadKey(event.keyCode) &&
            physicalControllerHandler.handleKeyEvent(event)
        ) {
            syncPhysicalControllerState()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun dispatchExternalKeyboardEvent(event: KeyEvent, stage: String): Boolean {
        val device = event.device
        val reason = if (device == null) "missing_device" else ExternalKeyboardPassthrough.rejectionReason(
            event.source, device.sources, device.isExternalKeyboardDevice(), device.isVirtual, event.flags,
            device.keyboardType, event.keyCode,
        )
        val enabled = hasWindowFocus() && !inSettings && !gamepadLayout.isEditModeActive() &&
            viewModel.connectionManager.canForwardExternalInput
        val handled = viewModel.externalKeyboard.handle(event.deviceId, event.keyCode, event.action,
            event.repeatCount, reason == null, enabled)
        if (BuildConfig.DEBUG) externalKeyboardDiagnostics.record(stage, event, device, enabled, reason, handled)
        return handled
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && ::physicalControllerHandler.isInitialized &&
            physicalControllerHandler.handleKeyEvent(event)
        ) {
            syncPhysicalControllerState()
            return true
        }
        // 协议门槛尚未通过时主界面还没构建，不要让音量键提前创建 ViewModel。
        if (!::gamepadLayout.isInitialized) return super.onKeyDown(keyCode, event)
        val preset = viewModel.currentPreset.value
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (preset.volumeUpBits.isNotEmpty()) {
                    viewModel.onVolumeKeyDown(
                        "volume_up",
                        preset.volumeUpBits,
                        preset.volumeUpComboTiming,
                        preset.volumeUpComboIntervalMs,
                    )
                    return true
                }
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (preset.volumeDownBits.isNotEmpty()) {
                    viewModel.onVolumeKeyDown(
                        "volume_down",
                        preset.volumeDownBits,
                        preset.volumeDownComboTiming,
                        preset.volumeDownComboIntervalMs,
                    )
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && ::physicalControllerHandler.isInitialized &&
            physicalControllerHandler.handleKeyEvent(event)
        ) {
            syncPhysicalControllerState()
            return true
        }
        if (!::gamepadLayout.isInitialized) return super.onKeyUp(keyCode, event)
        val preset = viewModel.currentPreset.value
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (preset.volumeUpBits.isNotEmpty()) {
                    viewModel.onVolumeKeyUp(
                        "volume_up",
                        preset.volumeUpBits,
                        preset.volumeUpComboTiming,
                        preset.volumeUpComboIntervalMs,
                    )
                    return true
                }
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (preset.volumeDownBits.isNotEmpty()) {
                    viewModel.onVolumeKeyUp(
                        "volume_down",
                        preset.volumeDownBits,
                        preset.volumeDownComboTiming,
                        preset.volumeDownComboIntervalMs,
                    )
                    return true
                }
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent?): Boolean {
        if (event != null && ::gamepadLayout.isInitialized &&
            externalMouseController.onUncapturedEvent(event)
        ) return true
        if (event != null && ::physicalControllerHandler.isInitialized &&
            physicalControllerHandler.handleMotionEvent(event)
        ) {
            syncPhysicalControllerState()
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent?): Boolean {
        if (event != null && ::gamepadLayout.isInitialized &&
            externalMouseController.onUncapturedEvent(event)
        ) return true
        if (event != null && ::physicalControllerHandler.isInitialized &&
            event.device?.vendorId == 0x054c &&
            physicalControllerHandler.handleMotionEvent(event)
        ) {
            syncPhysicalControllerState()
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    internal fun syncPhysicalControllerState() {
        val state = physicalControllerHandler.controllerState.value
        val connected = physicalControllerHandler.isConnected.value
        val stickX = if (connected) state.leftStickX else 0
        val stickY = if (connected) state.leftStickY else 0
        val rStickX = if (connected) state.rightStickX else 0
        val rStickY = if (connected) state.rightStickY else 0
        val lTrigger = if (connected) state.leftTrigger else 0
        val rTrigger = if (connected) state.rightTrigger else 0

        viewModel.onPhysicalControllerInput(
            state.buttons,
            stickX, stickY,
            rStickX, rStickY,
            lTrigger, rTrigger,
            state.dpad,
            state.touchpadX, state.touchpadY,
            state.touchpadTouch, state.touchpadClick,
            state.touches,
        )
    }

    // ── Toast ──────────────────────────────────────────────

    internal fun showToast(msg: String) {
        CustomDialog.showToast(this, msg)
    }

    // ── Screen off mode ────────────────────────────────────

    /** Enters screen-off mode: the screen is covered with pure black while the invisible
     *  touch gamepad keeps working. The settings button is disabled until the user leaves
     *  with the back key or back gesture. */
    internal fun enterScreenOffMode() {
        val a = this
        if (a.isScreenOff || a.gamepadLayout.isEditModeActive()) return
        if (a.inSettings) a.hideSettings()
        a.isScreenOff = true
        a.findViewById<View>(R.id.screenOffOverlay).visibility = View.VISIBLE
        a.setSettingsButtonEnabled(false)
        // Force the screen on while in screen-off mode, regardless of the user setting.
        a.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        a.showToast(getString(R.string.i18n_press_back_or_use_the_back_gesture_to_ex))
    }

    internal fun exitScreenOffMode() {
        val a = this
        if (!a.isScreenOff) return
        a.isScreenOff = false
        a.findViewById<View>(R.id.screenOffOverlay).visibility = View.GONE
        a.setSettingsButtonEnabled(true)
        // Restore the user's own keep-screen-on preference.
        if (a.viewModel.settings.value.keepScreenOn) {
            a.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            a.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    internal fun setSettingsButtonEnabled(enabled: Boolean) {
        val a = this
        for (i in 0 until a.gamepadLayout.childCount) {
            val child = a.gamepadLayout.getChildAt(i)
            if (child.tag == GamepadLayout.SETTINGS_BUTTON_ID) {
                child.isEnabled = enabled
                child.isClickable = enabled
            }
        }
    }

    // ── Haptic ─────────────────────────────────────────────
internal fun performHaptic(isPress: Boolean) {
        val s = viewModel.settings.value
        val type = if (isPress) s.vibrationPressType else s.vibrationReleaseType
        when (type) {
            VibrationType.NONE -> return
            VibrationType.VIEW -> {
                val effect = if (isPress) s.vibrationPressViewEffect else s.vibrationReleaseViewEffect
                // 启用高清震动后，RichTap 动态效果会占用马达，导致系统 performHapticFeedback()
                // 失效；因此用 RichTap 预置效果（PrebakedEffect）替换系统效果，HD 不可用时回退。
                if (PhoneHdHaptics.playPrebaked(effect.prebakedId)) return
                gamepadLayout.performHapticFeedback(hapticEffectToConstant(effect))
            }
            VibrationType.VIBRATION_EFFECT -> {
                val duration = (if (isPress) s.vibrationPressDuration else s.vibrationReleaseDuration).coerceAtLeast(1)
                val intensity = if (isPress) s.vibrationPressIntensity else s.vibrationReleaseIntensity
                val frequency = if (isPress) s.vibrationPressFrequency else s.vibrationReleaseFrequency
                if (PhoneHdHaptics.playEffect(intensity, duration, frequency)) return
                val effect = VibrationEffect.createOneShot(duration.toLong(), intensity.coerceIn(0, 255))
                vibrator.cancel()
                vibrator.vibrate(effect)
            }
        }
    }

    internal fun hapticEffectToConstant(effect: HapticEffect): Int {
        val fallback = HapticFeedbackConstants.KEYBOARD_TAP
        return when (effect) {
            HapticEffect.KEYBOARD_TAP -> HapticFeedbackConstants.KEYBOARD_TAP
            HapticEffect.CONFIRM -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else fallback
            HapticEffect.REJECT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT else fallback
            HapticEffect.CLOCK_TICK -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CLOCK_TICK else fallback
            HapticEffect.CONTEXT_CLICK -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONTEXT_CLICK else fallback
            HapticEffect.LONG_PRESS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.LONG_PRESS else fallback
            HapticEffect.KEYBOARD_PRESS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.KEYBOARD_PRESS else fallback
            HapticEffect.KEYBOARD_RELEASE -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.KEYBOARD_RELEASE else fallback
            HapticEffect.GESTURE_START -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.GESTURE_START else fallback
            HapticEffect.GESTURE_END -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.GESTURE_END else fallback
            HapticEffect.VIRTUAL_KEY -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.VIRTUAL_KEY else fallback
            HapticEffect.VIRTUAL_KEY_RELEASE -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.VIRTUAL_KEY_RELEASE else fallback
        }
    }

    /** Drives the phone motors for adaptive-trigger conversion. Left/right map to the two
     *  actuators when the device exposes multiple vibrators, otherwise the loudest side is used.
     *  [leftFrequencyHz]/[rightFrequencyHz] are each trigger's native cycling frequency (0 when
     *  unspecified); the phone LRA is a single actuator so the louder side's rate is used. */
    internal fun vibratePhoneForAdaptive(
        left: Int,
        right: Int,
        leftFrequencyHz: Double = 0.0,
        rightFrequencyHz: Double = 0.0,
    ) {
        val l = left.coerceIn(0, 255)
        val r = right.coerceIn(0, 255)
        if (l <= 0 && r <= 0) {
            phoneHdAdaptiveOwned = false
            PhoneHdHaptics.stop(HapticSource.ADAPTIVE_TRIGGER)
            try { vibrator.cancel() } catch (_: Exception) {}
            return
        }
        val frequencyHz = if (l >= r) {
            if (leftFrequencyHz > 0.0) leftFrequencyHz else rightFrequencyHz
        } else {
            if (rightFrequencyHz > 0.0) rightFrequencyHz else leftFrequencyHz
        }
        // The fallback path below drives the same system Vibrator that RichTap HD uses.
        // Clear its residue *before* submitting HD: the HD effect is committed synchronously
        // by playMotors(), so cancelling afterwards raced and dropped the first frame.
        if (!phoneHdAdaptiveOwned) {
            try { vibrator.cancel() } catch (_: Exception) {}
        }
        if (PhoneHdHaptics.playMotors(l, r, frequencyHz, HapticSource.ADAPTIVE_TRIGGER)) {
            phoneHdAdaptiveOwned = true
            return
        }
        phoneHdAdaptiveOwned = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            val ids = vm?.vibratorIds
            if (vm != null && ids != null && ids.size >= 2) {
                try {
                    vm.cancel()
                    val combo = android.os.CombinedVibration.startParallel()
                    if (l > 0) combo.addVibrator(ids[0], VibrationEffect.createOneShot(60000, l))
                    if (r > 0) combo.addVibrator(ids[1], VibrationEffect.createOneShot(60000, r))
                    vm.vibrate(combo.combine())
                } catch (_: Exception) {}
                return
            }
        }
        try {
            vibrator.cancel()
            vibrator.vibrate(VibrationEffect.createOneShot(60000, maxOf(l, r)))
        } catch (_: Exception) {}
    }

    /** Drives the adaptive-trigger target controller's grip haptics. Controllers with native
     *  HD rumble (Switch Pro / Pro 2) or voice-coil audio haptics (DualSense) receive each
     *  trigger's own native frequency through [audioPlaybackService]; anything else falls back to
     *  the amplitude-only motor path. The DualSense voice coil also synthesises a tone for
     *  effects that carry no native frequency (Feedback/Weapon/Bow), at a default rate. */
    internal fun vibrateControllerForAdaptive(
        controllerIndex: Int,
        left: Int,
        right: Int,
        leftFrequencyHz: Double = 0.0,
        rightFrequencyHz: Double = 0.0,
    ) {
        val l = left.coerceIn(0, 255)
        val r = right.coerceIn(0, 255)
        if (l <= 0 && r <= 0) {
            physicalControllerHandler.setAdaptiveTriggerActive(controllerIndex, false)
            audioPlaybackService.clearAdaptiveTriggerHaptic()
            physicalControllerHandler.setControllerMotorsVibration(controllerIndex, 0, 0)
            return
        }
        val supportsHd = physicalControllerHandler.controllerSupportsHdRumble(controllerIndex)
        val supportsVc = physicalControllerHandler.controllerSupportsVoiceCoilPcm(controllerIndex)
        // A voice-coil target (DualSense, USB driver) can synthesise a tone even without a
        // native frequency, so it always takes the PCM path; HD rumble still needs the rate.
        if (supportsVc || ((leftFrequencyHz > 0.0 || rightFrequencyHz > 0.0) && supportsHd)) {
            // The trigger's HD/voice-coil output takes priority over the game's motor rumble.
            physicalControllerHandler.setAdaptiveTriggerActive(controllerIndex, true)
            audioPlaybackService.setAdaptiveTriggerHaptic(
                controllerIndex, l, r, leftFrequencyHz, rightFrequencyHz,
            )
        } else {
            physicalControllerHandler.setAdaptiveTriggerActive(controllerIndex, false)
            audioPlaybackService.clearAdaptiveTriggerHaptic()
            physicalControllerHandler.setControllerMotorsVibration(controllerIndex, l, r)
        }
    }

    // ── Chip Group ─────────────────────────────────────────

    /** Applies appearance only when the settings actually changed, to skip redundant
     *  full-tree restyles when opening/closing settings or on duplicate emissions.
     *  LED-bound colors follow the current LED simulation without being persisted. */
    internal fun applyAppearanceIfChanged(settings: AppSettings) {
        val effective = viewModel.withEffectiveAppearance(settings)
        if (lastAppliedSettings != effective) {
            gamepadLayout.applyAppearance(effective)
            lastAppliedSettings = effective
        }
    }

    internal fun selectChipGroup(ids: List<Int>, selected: Int) {
        ids.forEachIndexed { i, id ->
            findViewById<Button>(id).setBackgroundResource(
                if (i == selected) R.drawable.bg_chip_selected else R.drawable.bg_chip
            )
        }
    }

    // ── Volume mapping helpers ─────────────────────────────

    /** Persists the volume-key remapping into the layout being edited. */
    internal fun updateVolumeBits(volumeUp: List<Int>, volumeDown: List<Int>) {
        gamepadLayout.setVolumeBits(volumeUp, volumeDown)
        viewModel.updatePresetButtons(gamepadLayout.getPreset())
    }

    /** Persists the volume-key chord timing into the layout being edited. */
    internal fun updateVolumeComboTiming(
        upTiming: ComboTiming,
        upIntervalMs: Int,
        downTiming: ComboTiming,
        downIntervalMs: Int,
    ) {
        gamepadLayout.setVolumeComboTiming(upTiming, upIntervalMs, downTiming, downIntervalMs)
        viewModel.updatePresetButtons(gamepadLayout.getPreset())
    }

    internal fun populateVolumeMapping(container: LinearLayout) {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        container.removeAllViews()

        container.addView(TextView(this).apply {
            text = getString(R.string.i18n_volume_key_mapping)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })

        fun currentUp() = gamepadLayout.currentVolumeUpBits
        fun currentDown() = gamepadLayout.currentVolumeDownBits
        fun buildCard(
            label: String,
            bits: List<Int>,
            timing: ComboTiming,
            intervalMs: Int,
            onAdd: () -> Unit,
            onClear: () -> Unit,
            onRemove: (Int) -> Unit,
            onTimingChanged: (ComboTiming, Int) -> Unit,
        ): View {
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            card.addView(
                buildVolumeMappingRow(
                    label = label,
                    bits = bits,
                    density = density,
                    onAdd = onAdd,
                    onClear = onClear,
                    onRemove = onRemove,
                ),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ),
            )
            if (bits.isNotEmpty()) {
                card.addComboTimingControls(timing, intervalMs, onTimingChanged)
            }
            return card
        }

        container.addView(
            buildCard(
                label = getString(R.string.i18n_volume),
                bits = currentUp(),
                timing = gamepadLayout.currentVolumeUpComboTiming,
                intervalMs = gamepadLayout.currentVolumeUpComboIntervalMs,
                onAdd = {
                    showOutputValuePicker(currentUp()) { newBits ->
                        updateVolumeBits(newBits, currentDown())
                        populateVolumeMapping(container)
                    }
                },
                onClear = {
                    updateVolumeBits(emptyList(), currentDown())
                    populateVolumeMapping(container)
                },
                onRemove = { bit ->
                    updateVolumeBits(currentUp() - bit, currentDown())
                    populateVolumeMapping(container)
                },
                onTimingChanged = { newTiming, newInterval ->
                    updateVolumeComboTiming(
                        newTiming,
                        newInterval,
                        gamepadLayout.currentVolumeDownComboTiming,
                        gamepadLayout.currentVolumeDownComboIntervalMs,
                    )
                },
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            },
        )

        container.addView(
            buildCard(
                label = getString(R.string.i18n_volume_80d5c3),
                bits = currentDown(),
                timing = gamepadLayout.currentVolumeDownComboTiming,
                intervalMs = gamepadLayout.currentVolumeDownComboIntervalMs,
                onAdd = {
                    showOutputValuePicker(currentDown()) { newBits ->
                        updateVolumeBits(currentUp(), newBits)
                        populateVolumeMapping(container)
                    }
                },
                onClear = {
                    updateVolumeBits(currentUp(), emptyList())
                    populateVolumeMapping(container)
                },
                onRemove = { bit ->
                    updateVolumeBits(currentUp(), currentDown() - bit)
                    populateVolumeMapping(container)
                },
                onTimingChanged = { newTiming, newInterval ->
                    updateVolumeComboTiming(
                        gamepadLayout.currentVolumeUpComboTiming,
                        gamepadLayout.currentVolumeUpComboIntervalMs,
                        newTiming,
                        newInterval,
                    )
                },
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    private fun buildVolumeMappingRow(
        label: String,
        bits: List<Int>,
        density: Float,
        onAdd: () -> Unit,
        onClear: () -> Unit,
        onRemove: (Int) -> Unit,
    ): View {
        fun dp(v: Int) = (v * density).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            text = label
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            textSize = 14f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(8)
        })

        val chips = com.zyz4.gkme.view.FlowLayout(this)
        row.addView(chips, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(8)
        })
        fillVolumeChips(chips, bits, density, onRemove)

        row.addView(Button(this, null, 0, R.style.GamepadChip).apply {
            text = getString(R.string.i18n_add_b58c75)
            setOnClickListener { onAdd() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply {
            rightMargin = dp(4)
        })

        row.addView(Button(this, null, 0, R.style.GamepadChip).apply {
            text = getString(R.string.i18n_clear)
            setOnClickListener { onClear() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))

        return row
    }

    private fun fillVolumeChips(
        container: com.zyz4.gkme.view.FlowLayout,
        bits: List<Int>,
        density: Float,
        onRemove: (Int) -> Unit,
    ) {
        container.removeAllViews()
        if (bits.isEmpty()) {
            container.addView(TextView(this).apply {
                text = getString(R.string.i18n_unmapped)
                setTextColor(-0x777778)
                textSize = 13f
                setPadding(0, (4f * density).toInt(), 0, (4f * density).toInt())
            })
            return
        }
        bits.forEach { bit ->
            container.addView(TextView(this).apply {
                text = BitNameMapper.getBitName(bit)
                setTextColor(-0x1)
                textSize = 11f
                gravity = android.view.Gravity.CENTER
                setBackgroundResource(R.drawable.bg_chip)
                setPadding((6f * density).toInt(), (2f * density).toInt(), (6f * density).toInt(), (2f * density).toInt())
                setOnClickListener { onRemove(bit) }
            }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }
}
