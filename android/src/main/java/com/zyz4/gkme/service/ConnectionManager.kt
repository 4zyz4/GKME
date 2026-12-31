package com.zyz4.gkme.service

import com.zyz4.gkme.log.GkLog

import com.zyz4.gkme.R
import com.zyz4.gkme.i18n.AppStrings
import com.zyz4.gkme.i18n.AppText
import android.annotation.SuppressLint

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import com.zyz4.gkme.controlled.GamepadInjector
import com.zyz4.gkme.controlled.HapticInjector
import com.zyz4.gkme.data.PairingStateRepository
import com.zyz4.gkme.data.SettingsRepository
import com.zyz4.gkme.haptic.HdPcmStreamer
import com.zyz4.gkme.haptic.PhoneHdHaptics
import com.zyz4.gkme.model.AppSettings
import com.zyz4.gkme.input.MouseReportSource
import com.zyz4.gkme.input.InputSession
import com.zyz4.gkme.model.BluetoothTransport
import com.zyz4.gkme.model.ConnectionMode
import com.zyz4.gkme.model.UsbTransport
import com.zyz4.gkme.model.isBluetoothGkme
import com.zyz4.gkme.model.isBluetoothHid
import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.model.TargetPlatform
import com.zyz4.gkme.model.VibrationDeviceType
import com.zyz4.gkme.model.gameVibrationDeviceFor
import com.zyz4.gkme.model.virtualGamepadNativeBackend
import com.zyz4.gkme.model.virtualGamepadUhidProfile
import com.zyz4.gkme.model.voiceCoilDeviceFor
import com.zyz4.gkme.proto.ClientToServer
import com.zyz4.gkme.proto.GamepadInput
import com.zyz4.gkme.proto.Hello
import com.zyz4.gkme.proto.MicrophoneFrame
import com.zyz4.gkme.proto.ServerToClient
import com.zyz4.gkme.proto.TriggerEffects
import com.google.protobuf.ByteString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.withContext
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private enum class ActiveProtocol { NONE, WIFI, EMOTION, USB, AOA, BT_GKME }

data class ConnectionState(
    val connected: Boolean = false,
    val status: AppText = AppText.Res(R.string.i18n_not_started),
    val batteryLevel: Int = 100,
    val phase: ConnectionPhase = ConnectionPhase.IDLE,
    val transportType: BluetoothTransportType? = null,
    val restartToken: Int = 0,
) {
    /** Resolved on every read so it always reflects the currently selected language. */
    val statusText: String get() = status.resolve()
}

/** LED state of the emulated controller as reported by the PC. [color] is 0xRRGGBB
 *  (0x000000 for controllers without an LED, e.g. Xbox 360). [playerLed] is the
 *  player-indicator bitmask (bit0 = LED 1 …). */
data class LedState(
    val color: Int = 0,
    val playerLed: Int = 0,
)

@Singleton
class ConnectionManager @Inject constructor(
    private val context: Context,
    private val pairingStateRepository: PairingStateRepository,
    private val settingsRepository: SettingsRepository,
    val audioPlaybackService: AudioPlaybackService,
) {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    /**
     * 持久化设置是否已加载完成。在此之前 [settings] 仍是默认 [AppSettings]；任何
     * 基于它构造的 [updateSettings] 都会把默认值写回磁盘、覆盖用户配置，因此必须
     * 丢弃（各调用方在加载完成后会重新应用，见 GkViewModel 的 settingsLoaded 等待）。
     */
    private val _settingsLoaded = MutableStateFlow(false)
    val settingsLoaded: StateFlow<Boolean> = _settingsLoaded.asStateFlow()

    val pairedDeviceName: StateFlow<String?> = pairingStateRepository.pairedDeviceName
        .stateIn(scope, SharingStarted.Eagerly, null)
    private val udpService = UdpService()
    private val usbService = UsbService()
    private val aoaService = AoaService(context)
    // An attach intent can arrive before startServer() has finished bringing
    // the AOA listener up; hold it here and let startAoaServer consume it.
    @Volatile private var pendingAoaAccessory: android.hardware.usb.UsbAccessory? = null
    private var aoaHelloJob: Job? = null
    private var bluetoothService: BluetoothHidService? = null
    private var bluetoothGkmeService: BluetoothGkmeService? = null
    private var bluetoothGkmeHelloJob: Job? = null
    val isBluetoothRunning: Boolean
        get() = bluetoothService != null || bluetoothGkmeService != null
    private var dsuService: DsuService? = null
    private var serverJob: Job? = null
    private var btPhaseJob: Job? = null
    private var watchdogJob: Job? = null
    private var reconnectJob: Job? = null
    private var localRumbleJob: Job? = null
    private var teardownJob: Job? = null
    private var runningMode: ConnectionMode? = null
    @Volatile private var transportGeneration = 0L
    private val inputSession = InputSession()
    internal val inputGeneration: Long get() = inputSession.generation

    /**
     * 设置写盘是防抖的：拖动弹窗滑杆/曲线时每帧都会调用 [updateSettings]，逐帧整份写
     * DataStore 会把主线程和磁盘都拖住。这里只保留最后一次设置，静默一段时间后写一次；
     * 退出/停止服务时由 [flushSettings] 立即落盘。
     */
    private var settingsSaveJob: Job? = null
    @Volatile private var pendingSettingsSave: AppSettings? = null

    internal fun invalidatePendingInput() = inputSession.invalidate()
    internal var onInputSessionReset: (() -> Unit)? = null

    /**
     * 当前生效的传输协议。WiFi(UDP) 与 Emotion(DSU) 在设计上互斥（只有一个生效），
     * 后连接的真实客户端会接管；@Volatile 保证跨线程可见性。
     */
    @Volatile
    private var activeProtocol = ActiveProtocol.NONE

    // 持久化的鼠标按键电平状态。普通手柄状态包会以较高速率持续发送，
    // 若其中包含 mouse_buttons=0 会把 Windows 端"按住"的按键清零，造成连点。
    // 因此在每次发送普通状态包时注入当前真实电平。
    // 鼠标状态更新回调 —— sendMouseReport 通过它把鼠标字段写入 ViewModel 的
    // _gamepadState，使鼠标数据跟普通手柄数据合并到同一个 UDP 包里发送。
    var onMouseReport: ((button: Int, dx: Int, dy: Int, wheel: Int, hWheel: Int, source: MouseReportSource) -> Unit)? = null

    /** 仅用于宏录制：观察所有实际发出的鼠标报文（含蓝牙与直通鼠标）。 */
    var onMouseOutputObserved: ((button: Int, dx: Int, dy: Int, wheel: Int, hWheel: Int, source: MouseReportSource) -> Unit)? = null

    private var _lastMouseButtonsBt = 0

    private val _connectionState = MutableStateFlow(ConnectionState())
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    /** DSU/Emotion and the controlled-device role do not carry keyboard input. */
    val canForwardExternalInput: Boolean
        get() = _connectionState.value.connected &&
            _settings.value.controlType == com.zyz4.gkme.model.ControlType.CONTROLLER &&
            when (_settings.value.connectionMode) {
                ConnectionMode.WIFI -> activeProtocol == ActiveProtocol.WIFI && udpService.pcAddress != null
                ConnectionMode.USB ->
                    (activeProtocol == ActiveProtocol.USB && usbService.peerConnected) ||
                        (activeProtocol == ActiveProtocol.AOA && aoaService.peerConnected)
                ConnectionMode.BLUETOOTH ->
                    _settings.value.isBluetoothGkme &&
                        activeProtocol == ActiveProtocol.BT_GKME &&
                        bluetoothGkmeService?.peerConnected == true
                else -> false
            }

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    /** Whether a physical gamepad is currently connected; selects the active device set. */
    @Volatile
    var physicalControllerConnected: Boolean = false
        private set

    private val _ledState = MutableStateFlow(LedState())
    val ledState: StateFlow<LedState> = _ledState.asStateFlow()

    /** 本次连接会话是否收到过被控端下发的 LED。收到后由 PC 完全接管，不再拟真。 */
    private val _hostLedActive = MutableStateFlow(false)
    val hostLedActive: StateFlow<Boolean> = _hostLedActive.asStateFlow()

    /** 当前是否处于拟真状态（被控端未接管 LED）。外观绑定据此决定是否跟随拟真颜色。 */
    private val _simulatedLedActive = MutableStateFlow(false)
    val simulatedLedActive: StateFlow<Boolean> = _simulatedLedActive.asStateFlow()

    /** 当前拟真样式，供界面决定重绘节奏（三连闪需要逐帧跟随）。 */
    private val _simulatedLedPattern = MutableStateFlow(LedSimulationPattern.OFF)
    val simulatedLedPattern: StateFlow<LedSimulationPattern> = _simulatedLedPattern.asStateFlow()

    /** 手机电量（百分比），用于低电量橙色呼吸提示。 */
    private val batteryPercent = MutableStateFlow(readBatteryPercent())

    private val ledSimulator = LedSimulator(scope) { color ->
        // 拟真直接写入 LEDState；被控端已经接管时，动画帧不能覆盖它。
        if (!_hostLedActive.value) _ledState.value = LedState(color = color, playerLed = 0)
    }

    /** Phone microphone capture + uplink. Capture runs whenever the setting is
     * on (so the settings meter still works while disconnected); frames are only
     * transmitted while a WiFi/USB controller link is live. */
    private val microphoneForwarder = MicrophoneForwarder(context) { pcm, rate, channels, bits, index ->
        sendMicrophoneFrame(pcm, rate, channels, bits, index)
    }

    /** Latest captured microphone level (0..255) for the settings meter. */
    val microphoneAmplitude: Int get() = microphoneForwarder.amplitude

    // Audio DSP runs on its own thread so a burst of audio frames can never block
    // the UDP receive loop (which also carries vibration/LED/control messages).
    // The write into AudioTrack is blocking, so this thread now paces itself to
    // real time. The queue absorbs WiFi bursts; DiscardOldestPolicy stays as a
    // last-resort latency bound (drop the stalest frame, not the newest).
    private val audioExecutor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(16),
        { r -> Thread(r, "GkmeAudioDsp").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    )

    // Controller HID output (rumble / adaptive triggers) also performs a blocking
    // bulkTransfer. On a DualSense whose audio-haptics endpoint is streaming, that
    // write can sit in the USB stack until its 1 s timeout. Running it on the
    // receive loop stalled every following frame — including the PCM stream — so it
    // gets its own writer thread. Only the latest state matters, hence DiscardOldest.
    private val controllerOutputExecutor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(8),
        { r -> Thread(r, "GkmeHidOut").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    )

    init {
        // 异步读取持久化设置，避免在主线程 runBlocking 读 DataStore 触发 ANR。
        scope.launch {
            val loaded = try {
                settingsRepository.settings.first()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 读取失败不应卡住整个应用：退回默认值并继续，避免 settingsLoaded 永假。
                AppSettings()
            }
            _settings.value = loaded
            _settingsLoaded.value = true
            // 先让设置收集方（MainActivity 的 collect / GkViewModel 的初始化）应用加载结果，
            // 再执行这几个可能阻塞主线程的硬件/音频副作用，避免恢复用户设置被拖慢。
            yield()
            PhoneHdHaptics.enabled = loaded.hdVibrationEnabled
            GamepadInjector.configure(
                loaded.virtualGamepadNativeBackend(),
                loaded.virtualGamepadUhidProfile(),
            )
            applyEffectiveAudioSettings()
        }
        audioPlaybackService.onControllerMotorOutput = { controllerIndex, leftAmp, rightAmp ->
            onControllerVibrationRequest?.invoke(controllerIndex, leftAmp, rightAmp)
        }
        audioPlaybackService.onVoiceCoilAmplitudes = { leftAmp, rightAmp ->
            onVoiceCoilMotorOutputUpdate?.invoke(leftAmp, rightAmp)
        }
        // Capture is tied to the setting, not the link: the audio page must be
        // able to show a live microphone level before the user connects. The
        // send path below independently drops frames when no controller link is
        // active.
        scope.launch {
            _settings.collect { settings ->
                microphoneForwarder.setEnabled(settings.forwardMicrophone)
            }
        }
        // 低电量提示不需要跟随输入循环，独立轮询即可。
        scope.launch {
            while (isActive) {
                val percent = readBatteryPercent()
                if (batteryPercent.value != percent) batteryPercent.value = percent
                delay(BATTERY_POLL_INTERVAL_MS)
            }
        }
        // LED 拟真：被控端未下发 LED 时，用实体手柄灯条表达服务/连接状态。
        scope.launch {
            combine(
                _connectionState,
                _settings,
                pairedDeviceName,
                batteryPercent,
                _hostLedActive,
            ) { state, settings, paired, battery, hostActive ->
                LedSnapshot(state, settings, paired, battery, hostActive)
            }.collect { snapshot ->
                // 连接断开意味着被控端已不能再控制 LED，交回拟真逻辑。
                if (!snapshot.state.connected && _hostLedActive.value) {
                    _hostLedActive.value = false
                    return@collect
                }
                if (snapshot.hostActive) {
                    setSimulatedLedPattern(LedSimulationPattern.OFF)
                    return@collect
                }
                // 快照与当前值之间可能刚收到被控端 LED，避免用旧状态覆盖它。
                if (_hostLedActive.value) return@collect
                val running = snapshot.state.phase != ConnectionPhase.IDLE &&
                    snapshot.state.phase != ConnectionPhase.ERROR
                val pattern = LedSimulation.patternFor(
                    serviceRunning = running,
                    bluetoothMode = snapshot.settings.isBluetoothHid,
                    paired = snapshot.paired != null,
                    connected = snapshot.state.connected,
                    batteryLevel = snapshot.battery,
                    hostLedActive = false,
                )
                setSimulatedLedPattern(pattern)
            }
        }
    }

    private fun setSimulatedLedPattern(pattern: LedSimulationPattern) {
        _simulatedLedPattern.value = pattern
        _simulatedLedActive.value = pattern != LedSimulationPattern.OFF
        ledSimulator.setPattern(pattern)
    }

    private data class LedSnapshot(
        val state: ConnectionState,
        val settings: AppSettings,
        val paired: String?,
        val battery: Int,
        val hostActive: Boolean,
    )

    private fun readBatteryPercent(): Int {
        return try {
            val intent = context.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ) ?: return 100
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 100)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (scale <= 0) 100 else (level * 100 / scale).coerceIn(0, 100)
        } catch (_: Exception) {
            100
        }
    }

    private val vibrator: Vibrator by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }

    fun updateSettings(newSettings: AppSettings) {
        // 首次加载完成前，内存/磁盘都是默认值；此时调用方拿到的 settings.value 也是
        // 默认值，写回会覆盖用户配置。直接丢弃，加载完成后各初始化逻辑会重新应用。
        if (!_settingsLoaded.value) return
        // 拖动类调用每帧都会传入同一个对象（值替换但内容不变），无需重复应用副作用。
        if (newSettings == _settings.value) return
        _settings.value = newSettings
        GamepadInjector.configure(
            newSettings.virtualGamepadNativeBackend(),
            newSettings.virtualGamepadUhidProfile(),
        )
        if (PhoneHdHaptics.enabled != newSettings.hdVibrationEnabled) {
            if (!newSettings.hdVibrationEnabled) {
                PhoneHdHaptics.stop()
                HdPcmStreamer.stop()
            }
            PhoneHdHaptics.enabled = newSettings.hdVibrationEnabled
        }
        applyEffectiveAudioSettings()
        stopVibrationIfDisabled()
        scheduleSettingsSave(newSettings)
    }

    private fun scheduleSettingsSave(settings: AppSettings) {
        pendingSettingsSave = settings
        if (settingsSaveJob?.isActive == true) return
        settingsSaveJob = scope.launch {
            delay(SETTINGS_SAVE_DEBOUNCE_MS)
            val pending = pendingSettingsSave ?: return@launch
            pendingSettingsSave = null
            withContext(Dispatchers.IO) { settingsRepository.saveSettings(pending) }
        }
    }

    /** 立即写入尚未落盘的设置；用于停止服务、切平台、进程退出等需要持久化的时机。 */
    fun flushSettings() {
        val pending = pendingSettingsSave ?: return
        pendingSettingsSave = null
        settingsSaveJob?.cancel()
        settingsSaveJob = null
        scope.launch(Dispatchers.IO) { settingsRepository.saveSettings(pending) }
    }

    /** Called when a physical controller connects/disconnects so the audio/vibration
     *  settings switch to the matching saved set. */
    fun setPhysicalControllerConnected(connected: Boolean) {
        if (physicalControllerConnected == connected) return
        physicalControllerConnected = connected
        applyEffectiveAudioSettings()
        stopVibrationIfDisabled()
    }

    fun clearTriggerEffects() {
        triggerRumbleStopped = true
        triggerEffectStopped = true
        onTriggerEffectsRequest?.invoke(
            byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
            byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
        )
    }

    private fun applyEffectiveAudioSettings() {
        val s = _settings.value
        audioPlaybackService.setSettings(
            voiceCoilDevice = s.voiceCoilDeviceFor(physicalControllerConnected),
            voiceCoilSwap = s.swapVoiceCoilMotors,
            controllerAudioDevice = s.controllerAudioDevice,
        )
    }

    private fun stopVibrationIfDisabled() {
        if (_settings.value.gameVibrationDeviceFor(physicalControllerConnected).type == VibrationDeviceType.NONE) {
            vibrator.cancel()
        }
    }

    /**
     * Switches the HID target platform while the Bluetooth service is running. The saved paired
     * device (software-level) is cleared and the HID profile is unregistered/re-registered with the
     * new descriptor — no app restart required.
     */
    fun switchTargetPlatform(platform: TargetPlatform) {
        val newSettings = _settings.value.copy(targetPlatform = platform)
        // 丢弃防抖中的旧值，避免它在本次写入之后落地把平台改回去。
        pendingSettingsSave = null
        settingsSaveJob?.cancel()
        settingsSaveJob = null
        _settings.value = newSettings
        _connectionState.value = _connectionState.value.copy(
            restartToken = _connectionState.value.restartToken + 1
        )
        scope.launch {
            settingsRepository.saveSettings(newSettings)
            pairingStateRepository.clearPairedDevice()
            bluetoothService?.restart(newSettings) { outputReport -> handleBtOutputReport(outputReport) }
        }
    }

    /** 服务未运行时更新状态栏文案（例如本机模式等待 Shizuku 授权 / 授权失败）。 */
    fun setIdleStatus(text: AppText) {
        val st = _connectionState.value
        if (st.phase == ConnectionPhase.IDLE) {
            _connectionState.value = st.copy(status = text)
        }
    }

    fun startServer(ownerScope: CoroutineScope) {
        val s = _settings.value
        // The application-scoped teardown survives Activity/ViewModel destruction.
        // Reopening must wait for the old sockets to release their ports first.
        stopServer()
        val pendingTeardown = teardownJob
        val generation = transportGeneration
        _connectionState.value = ConnectionState(status = AppText.Res(R.string.i18n_starting_service), phase = ConnectionPhase.LISTENING)
        serverJob = ownerScope.launch {
            pendingTeardown?.join()
            if (generation != transportGeneration) return@launch
            runningMode = s.connectionMode
            when (s.connectionMode) {
                ConnectionMode.WIFI -> {
                    // Start both WiFi UDP and DSU servers simultaneously for auto-detection
                    startWifiServer(s, generation)
                    startDsuServer(s, generation)
                    watchdogJob = launch { watchdogLoop() }
                }
                ConnectionMode.BLUETOOTH -> {
                    if (s.bluetoothTransport == BluetoothTransport.GKME) {
                        startBluetoothGkmeServer(generation)
                    } else {
                        startBluetooth(ownerScope, s)
                    }
                }
                ConnectionMode.USB -> {
                    startUsbServer(generation)
                    watchdogJob = launch { watchdogLoop() }
                }
                ConnectionMode.LOCAL -> {
                    // 本机模式：虚拟手柄由 GamepadInjector（Shizuku + uinput）创建，
                    // 输入直接在本机注入，不经过网络传输；震动从虚拟手柄读回后按
                    // 振动器设置转发给手机/实体手柄。
                    startLocalRumblePump()
                    _connectionState.value = _connectionState.value.copy(
                        connected = true,
                        phase = ConnectionPhase.CONNECTED,
                        status = AppText.Res(R.string.i18n_local_virtual_gamepad_is_ready),
                    )
                }
            }
        }
    }

    companion object {
        const val POLLING_INTERVAL_MS = 8
        const val CONNECTION_TIMEOUT_MS = 3000L
        const val EMOTION_TIMEOUT_MS = 5000L
        private const val BATTERY_POLL_INTERVAL_MS = 15_000L
        private const val SETTINGS_SAVE_DEBOUNCE_MS = 300L

        fun getAllLocalIpAddressesInternal(): List<String> {
            return try {
                val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
                val addresses = mutableListOf<String>()
                while (interfaces.hasMoreElements()) {
                    val intf = interfaces.nextElement()
                    if (intf.isLoopback || !intf.isUp) continue
                    val addrs = intf.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is java.net.Inet4Address) {
                            addresses.add(addr.hostAddress ?: "")
                        }
                    }
                }
                addresses
            } catch (_: Exception) { emptyList() }
        }
    }

    private suspend fun watchdogLoop() {
        while (true) {
            delay(1000)
            when (activeProtocol) {
                ActiveProtocol.WIFI -> {
                    if (udpService.pcAddress != null &&
                        System.currentTimeMillis() - udpService.lastReceiveTime > CONNECTION_TIMEOUT_MS) {
                        activeProtocol = ActiveProtocol.NONE
                        // 保留 pcAddress 用于自动重连握手，同时恢复广播让主机端可重新发现
                        udpService.resumeBroadcast()
                        startAutoReconnect()
                        _connectionState.value = _connectionState.value.copy(
                            connected = false, phase = ConnectionPhase.LISTENING,
                            status = AppText.Res(R.string.i18n_disconnected_reconnecting)
                        )
                    }
                }
                ActiveProtocol.EMOTION -> {
                    val dsu = dsuService
                    if (dsu != null && dsu.lastPacketTime != 0L &&
                        System.currentTimeMillis() - dsu.lastPacketTime > EMOTION_TIMEOUT_MS) {
                        activeProtocol = ActiveProtocol.NONE
                        _connectionState.value = _connectionState.value.copy(
                            connected = false, phase = ConnectionPhase.LISTENING,
                            status = AppText.Res(R.string.i18n_disconnected_waiting_to_reconnect)
                        )
                    }
                }
                ActiveProtocol.USB -> {
                    if (usbService.peerConnected && usbService.lastReceiveTime != 0L &&
                        System.currentTimeMillis() - usbService.lastReceiveTime > CONNECTION_TIMEOUT_MS) {
                        activeProtocol = ActiveProtocol.NONE
                        _connectionState.value = _connectionState.value.copy(
                            connected = false, phase = ConnectionPhase.LISTENING,
                            status = AppText.Res(R.string.i18n_disconnected_8439c1)
                        )
                    }
                }
                ActiveProtocol.AOA -> {
                    if (aoaService.peerConnected && aoaService.lastReceiveTime != 0L &&
                        System.currentTimeMillis() - aoaService.lastReceiveTime > CONNECTION_TIMEOUT_MS) {
                        activeProtocol = ActiveProtocol.NONE
                        _connectionState.value = _connectionState.value.copy(
                            connected = false, phase = ConnectionPhase.LISTENING,
                            status = AppText.Res(R.string.i18n_disconnected_8439c1)
                        )
                    }
                }
                else -> {}
            }
        }
    }

    private suspend fun startWifiServer(settings: AppSettings, generation: Long) {
        try {
            val ip = getServerIp()
            if (ip.isEmpty()) {
                if (activeProtocol == ActiveProtocol.NONE) {
                    _connectionState.value = _connectionState.value.copy(
                        phase = ConnectionPhase.ERROR,
                        status = AppText.Res(R.string.i18n_failed_to_get_local_ip_address)
                    )
                }
                return
            }
            udpService.start(getRealDeviceName(), getDeviceId()) { msg ->
                if (generation == transportGeneration) handleServerToClient(msg)
            }
            if (udpService.portInUse) {
                _connectionState.value = _connectionState.value.copy(
                    phase = ConnectionPhase.ERROR,
                    status = AppText.Res(R.string.i18n_port_0_is_in_use_another_instance_may_al, listOf(UdpService.PORT))
                )
                return
            }
            if (activeProtocol == ActiveProtocol.NONE) {
                _connectionState.value = _connectionState.value.copy(
                    phase = ConnectionPhase.LISTENING,
                    status = AppText.Res(R.string.i18n_service_started_waiting_for_connection)
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (activeProtocol == ActiveProtocol.NONE) {
                _connectionState.value = _connectionState.value.copy(
                    connected = false, phase = ConnectionPhase.ERROR,
                    status = AppText.Res(R.string.i18n_service_error_0, listOf(e.message))
                )
            }
        }
    }

    private suspend fun startDsuServer(settings: AppSettings, generation: Long) {
        try {
            val ip = getServerIp()
            if (ip.isEmpty()) return
            dsuService = DsuService(
                scope = scope,
                serverIp = ip,
                onRumble = { largeMotor, smallMotor ->
                    onRumbleRequest?.invoke(largeMotor, smallMotor)
                },
                onError = { msg ->
                    if (activeProtocol == ActiveProtocol.EMOTION) {
                        _connectionState.value = _connectionState.value.copy(
                            status = AppText.Res(R.string.i18n_emotion_error_0, listOf(msg))
                        )
                    }
                },
                onConnected = {
                    if (generation != transportGeneration) return@DsuService
                    activeProtocol = ActiveProtocol.EMOTION
                    _connectionState.value = _connectionState.value.copy(
                        connected = true,
                        phase = ConnectionPhase.CONNECTED,
                        status = AppText.Res(R.string.i18n_connected_emotion_compatible)
                    )
                }
            )
            dsuService?.start()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /**
     * USB mode runs exactly one of the two parallel transports, selected by
     * [AppSettings.usbTransport]: the ADB loopback TCP listener or the AOA
     * accessory listener. Keeping them exclusive matches the phone-side chip
     * and avoids both links fighting for the same cable.
     */
    private suspend fun startUsbServer(generation: Long) {
        when (_settings.value.usbTransport) {
            UsbTransport.ADB -> startUsbTcpServer(generation)
            UsbTransport.AOA -> startAoaServer(generation)
        }
    }

    private suspend fun startUsbTcpServer(generation: Long) {
        val ok = usbService.start(
            onMessage = { msg -> if (generation == transportGeneration) handleUsbServerToClient(msg) },
            onPeerClosed = {
                if (generation == transportGeneration && activeProtocol == ActiveProtocol.USB) {
                    activeProtocol = ActiveProtocol.NONE
                    _connectionState.value = _connectionState.value.copy(
                        connected = false, phase = ConnectionPhase.LISTENING,
                        status = AppText.Res(R.string.i18n_disconnected_8439c1)
                    )
                }
            },
        )
        if (!ok) {
            _connectionState.value = _connectionState.value.copy(
                connected = false, phase = ConnectionPhase.ERROR,
                status = AppText.Res(R.string.i18n_port_0_is_in_use_another_instance_may_al, listOf(UsbService.PORT))
            )
            return
        }
        if (activeProtocol == ActiveProtocol.NONE) {
            _connectionState.value = _connectionState.value.copy(
                phase = ConnectionPhase.LISTENING,
                status = AppText.Res(R.string.i18n_service_started_waiting_for_connection)
            )
        }
    }

    private fun startAoaServer(generation: Long) {
        val ok = aoaService.start(
            onMessage = { msg -> if (generation == transportGeneration) handleAoaServerToClient(msg) },
            onPeerClosed = {
                aoaHelloJob?.cancel()
                aoaHelloJob = null
                if (generation == transportGeneration && activeProtocol == ActiveProtocol.AOA) {
                    activeProtocol = ActiveProtocol.NONE
                    _connectionState.value = _connectionState.value.copy(
                        connected = false, phase = ConnectionPhase.LISTENING,
                        status = AppText.Res(R.string.i18n_disconnected_8439c1)
                    )
                }
            },
            onPeerOpened = {
                // The phone may already have an accessory open from a previous
                // PC link, so neither side starts talking until one announces
                // itself. Repeat the Hello until the PC's ServerToClient
                // arrives (which flips activeProtocol to AOA). A slow USB
                // permission prompt is covered by the same loop.
                if (generation == transportGeneration) {
                    aoaHelloJob?.cancel()
                    aoaHelloJob = scope.launch(Dispatchers.IO) {
                        repeat(30) {
                            if (generation != transportGeneration ||
                                activeProtocol == ActiveProtocol.AOA
                            ) return@launch
                            try { aoaService.sendClientToServer(buildDeviceHello()) } catch (_: Exception) {}
                            delay(1000)
                        }
                    }
                }
            },
        )
        if (!ok) {
            GkLog.w("ConnectionManager", "AOA accessory listener unavailable")
            _connectionState.value = _connectionState.value.copy(
                connected = false, phase = ConnectionPhase.ERROR,
                status = AppText.Res(R.string.i18n_usb_device_access_is_blocked_by_system_p)
            )
            return
        }
        // The activity may have forwarded the attach intent before the
        // listener existed.
        pendingAoaAccessory?.let {
            pendingAoaAccessory = null
            aoaService.attachAccessory(it)
        }
    }

    /** Called by the activity when Android delivers a USB accessory attach
     *  intent (including the cold-start intent that launched the app). */
    fun onAoaAccessoryAttached(accessory: android.hardware.usb.UsbAccessory) {
        if (aoaService.isActive) {
            aoaService.attachAccessory(accessory)
        } else {
            pendingAoaAccessory = accessory
        }
    }

    private fun startBluetooth(scope: CoroutineScope, settings: AppSettings) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            _connectionState.value = _connectionState.value.copy(
                connected = false, status = AppText.Res(R.string.i18n_bluetooth_hid_requires_android_9)
            )
            return
        }
        if (bluetoothService != null) return

        val transport: BluetoothHidService = if (settings.bluetoothTransport == BluetoothTransport.XBOX_BLE) {
            XboxBleTransport(context, batteryPercent)
        } else {
            ClassicHidTransport(context, pairingStateRepository)
        }
        bluetoothService = transport

        _connectionState.value = _connectionState.value.copy(
            transportType = transport.transportType
        )

        transport.start(settings) { outputReport -> handleBtOutputReport(outputReport) }

        btPhaseJob = scope.launch {
            transport.connectionPhase.collect { phase ->
                updateBtState(phase)
            }
        }
    }

    private fun startBluetoothGkmeServer(generation: Long) {
        if (bluetoothGkmeService != null) return
        val service = BluetoothGkmeService(context)
        bluetoothGkmeService = service
        _connectionState.value = _connectionState.value.copy(
            transportType = BluetoothTransportType.GKME,
            phase = ConnectionPhase.LISTENING,
            status = AppText.Res(R.string.i18n_waiting_for_gkme_connection),
        )
        var startError: String? = null
        val ok = service.start(
            onMessage = { msg ->
                if (generation == transportGeneration) handleBluetoothGkmeServerToClient(msg)
            },
            onPeerClosed = {
                scope.launch {
                    if (generation != transportGeneration) return@launch
                    bluetoothGkmeHelloJob?.cancel()
                    bluetoothGkmeHelloJob = null
                    if (activeProtocol == ActiveProtocol.BT_GKME) {
                        activeProtocol = ActiveProtocol.NONE
                        _connectionState.value = _connectionState.value.copy(
                            connected = false,
                            phase = ConnectionPhase.LISTENING,
                            status = AppText.Res(R.string.i18n_waiting_for_gkme_connection),
                        )
                        clearTriggerEffects()
                    }
                }
            },
            onPeerOpened = {
                if (generation == transportGeneration) {
                    // 与 AOA 一致：电脑端可能刚打开链路，手机先循环发送 Hello，
                    // 直到收到电脑端的 ServerToClient 并进入已连接状态。
                    scope.launch {
                        bluetoothGkmeHelloJob?.cancel()
                        bluetoothGkmeHelloJob = launch(Dispatchers.IO) {
                            repeat(30) {
                                if (generation != transportGeneration ||
                                    activeProtocol == ActiveProtocol.BT_GKME
                                ) return@launch
                                try { service.sendClientToServer(buildDeviceHello()) } catch (_: Exception) {}
                                delay(1000)
                            }
                        }
                    }
                }
            },
            onError = { reason ->
                startError = reason
                if (generation == transportGeneration && activeProtocol != ActiveProtocol.BT_GKME) {
                    _connectionState.value = _connectionState.value.copy(
                        connected = false,
                        phase = ConnectionPhase.ERROR,
                        status = AppText.Res(R.string.i18n_bluetooth_error_0, listOf(reason)),
                    )
                }
            },
        )
        if (!ok) {
            bluetoothGkmeService = null
            service.stop()
            val reason = startError
            _connectionState.value = _connectionState.value.copy(
                connected = false,
                phase = ConnectionPhase.ERROR,
                status = if (reason != null) {
                    AppText.Res(R.string.i18n_bluetooth_error_0, listOf(reason))
                } else {
                    AppText.Res(R.string.i18n_bluetooth_permission_is_required_for_blu)
                },
            )
        }
    }

    private fun handleBluetoothGkmeServerToClient(msg: ServerToClient) {
        if (msg.payloadCase == ServerToClient.PayloadCase.DISCONNECT ||
            activeProtocol != ActiveProtocol.BT_GKME
        ) {
            val generation = transportGeneration
            scope.launch {
                if (generation == transportGeneration) handleBluetoothGkmeControlMessage(msg)
            }
        } else {
            processServerToClientPayload(msg)
        }
    }

    private fun handleBluetoothGkmeControlMessage(msg: ServerToClient) {
        if (msg.payloadCase != ServerToClient.PayloadCase.DISCONNECT &&
            activeProtocol != ActiveProtocol.BT_GKME
        ) {
            doBluetoothGkmeConnect()
        }
        if (msg.payloadCase == ServerToClient.PayloadCase.DISCONNECT) {
            activeProtocol = ActiveProtocol.NONE
            _connectionState.value = _connectionState.value.copy(
                connected = false,
                phase = ConnectionPhase.LISTENING,
                status = AppText.Res(R.string.i18n_waiting_for_gkme_connection),
            )
            clearTriggerEffects()
            return
        }
        processServerToClientPayload(msg)
    }

    private fun doBluetoothGkmeConnect() {
        onInputSessionReset?.invoke()
        inputSession.invalidate(primeWithNeutral = true)
        activeProtocol = ActiveProtocol.BT_GKME
        bluetoothGkmeHelloJob?.cancel()
        bluetoothGkmeHelloJob = null
        _connectionState.value = _connectionState.value.copy(
            connected = true,
            phase = ConnectionPhase.CONNECTED,
            status = AppText.Res(R.string.i18n_connected_bluetooth_gkme),
        )
        sendDeviceHelloBluetoothGkme()
    }

    private fun sendDeviceHelloBluetoothGkme() {
        val generation = transportGeneration
        scope.launch(Dispatchers.IO) {
            if (generation == transportGeneration) {
                bluetoothGkmeService?.sendClientToServer(buildDeviceHello())
            }
        }
    }

    private fun updateBtState(phase: ConnectionPhase) {
        val (connected, status) = when (phase) {
            ConnectionPhase.IDLE -> false to AppText.Res(R.string.i18n_not_started)
            ConnectionPhase.REGISTERING_PROFILE -> false to AppText.Res(R.string.i18n_registering_hid_profile)
            ConnectionPhase.RECONNECTING -> false to AppText.Res(R.string.i18n_reconnecting_to_paired_device)
            ConnectionPhase.LISTENING -> false to AppText.Res(R.string.i18n_waiting_for_host_connection)
            ConnectionPhase.DISCOVERABLE -> false to AppText.Res(R.string.i18n_waiting_for_host_phone_is_discoverable_b)
            ConnectionPhase.CONNECTED -> true to AppText.Res(R.string.i18n_connected_bluetooth)
            ConnectionPhase.DISCONNECTED -> false to AppText.Res(R.string.i18n_host_disconnected)
            ConnectionPhase.ERROR -> {
                val reason = bluetoothService?.lastError?.value
                false to if (reason.isNullOrBlank()) {
                    AppText.Res(R.string.i18n_bluetooth_error)
                } else {
                    AppText.Res(R.string.i18n_bluetooth_error_0, listOf(reason))
                }
            }
        }
        _connectionState.value = _connectionState.value.copy(
            connected = connected,
            status = status,
            phase = phase,
        )
    }

    private fun sendBluetoothGamepad(input: GamepadInput) {
        val transport = bluetoothService ?: return
        if (transport.transportType == BluetoothTransportType.BLE) {
            transport.sendReport(GamepadStateMapper.mapXbox(input))
        } else {
            val target = _settings.value.targetPlatform
            if (target != TargetPlatform.UNIVERSAL_KM) transport.sendReport(GamepadStateMapper.map(input, target))
        }
    }

    private fun handleBtOutputReport(data: ByteArray) {
        if (bluetoothService?.transportType != BluetoothTransportType.BLE || data.size != 8) return
        controllerOutputExecutor.execute {
            onRumbleRequest?.invoke(XboxRumble.amplitude(data[3]), XboxRumble.amplitude(data[4]))
            onTriggerRumbleRequest?.invoke(XboxRumble.amplitude(data[1]), XboxRumble.amplitude(data[2]))
        }
    }

    /**
     * Clears the saved Bluetooth pairing and tears down any running HID transport.
     * [onComplete] runs on the main dispatcher after the saved address has been removed,
     * so callers can immediately start a fresh Bluetooth session that enters discoverable
     * mode instead of reconnecting to the old host.
     */
    fun unpairDevice(onComplete: (() -> Unit)? = null) {
        scope.launch {
            pairingStateRepository.clearPairedDevice()
            stopBluetooth()
            _connectionState.value = ConnectionState()
            onComplete?.invoke()
        }
    }

    fun stopServer() {
        flushSettings()
        val oldProtocol = activeProtocol
        val oldMode = runningMode
        transportGeneration++
        inputSession.invalidate(primeWithNeutral = true)
        activeProtocol = ActiveProtocol.NONE
        runningMode = null
        _connectionState.value = ConnectionState()
        _hostLedActive.value = false
        setSimulatedLedPattern(LedSimulationPattern.OFF)
        _ledState.value = LedState()
        serverJob?.cancel()
        serverJob = null
        aoaHelloJob?.cancel()
        aoaHelloJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        btPhaseJob?.cancel()
        btPhaseJob = null
        localRumbleJob?.cancel()
        localRumbleJob = null
        stopAutoReconnect()
        dsuService?.stop()
        dsuService = null
        vibrator.cancel()
        audioPlaybackService.stop()
        clearTriggerEffects()
        val previousTeardown = teardownJob
        teardownJob = scope.launch {
            previousTeardown?.join()
            try {
                inputSession.finish(release = {
                    // Complete any in-flight write, then hand a full release to the old
                    // transport before closing it. UDP cannot acknowledge delivery.
                    withContext(Dispatchers.IO) {
                        val neutral = GamepadInput.getDefaultInstance()
                        when {
                            oldProtocol == ActiveProtocol.WIFI ||
                                (oldProtocol == ActiveProtocol.NONE && oldMode == ConnectionMode.WIFI) ->
                                udpService.sendGamepadInput(neutral)
                            oldProtocol == ActiveProtocol.AOA -> aoaService.sendGamepadInput(neutral)
                            oldMode == ConnectionMode.USB -> {
                                usbService.sendGamepadInput(neutral)
                                aoaService.sendGamepadInput(neutral)
                            }
                            oldProtocol == ActiveProtocol.BT_GKME ->
                                bluetoothGkmeService?.sendGamepadInput(neutral)
                            oldMode == ConnectionMode.BLUETOOTH -> {
                                val gkme = bluetoothGkmeService
                                if (gkme != null) {
                                    gkme.sendGamepadInput(neutral)
                                } else {
                                    bluetoothService?.sendKeyboardReport(0, ByteArray(6))
                                    bluetoothService?.sendMouseReport(0, 0, 0, 0, 0)
                                    sendBluetoothGamepad(neutral)
                                }
                            }
                        }
                    }
                }, close = {
                    udpService.stop()
                    usbService.stop()
                    aoaService.stop()
                    stopBluetooth()
                    if (oldMode == ConnectionMode.LOCAL) GamepadInjector.releaseLocal()
                })
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                GkLog.w("ConnectionManager", "Input release/transport teardown failed", e)
            }
        }
    }

    /**
     * 本机模式：轮询虚拟手柄的震动数据，并按配置转发给手机或实体手柄。
     *
     * 系统设置 `vibrate_input_devices=1` 时系统会把手机振动器的输出重定向到输入设备；
     * 若再用系统振动器驱动手机，震动会被送回虚拟手柄形成回环，因此默认不再转发。
     * 若手机实际走 RichTap HD（不经系统振动器），仍继续转发。读取完成前先不转发，
     * 避免启动瞬间进入回环。
     */
    private fun startLocalRumblePump() {
        localRumbleJob?.cancel()
        localRumbleJob = scope.launch(Dispatchers.Default) {
            // 虚拟手柄刚创建：先经 Shizuku 读取 vibrate_input_devices。读取完成前
            // shouldForwardLocalRumble() 返回 false，避免启动瞬间触发系统振动器回环。
            GamepadInjector.refreshSystemVibrateInputDevices()
            var lastLeft = -1
            var lastRight = -1
            fun emit(left: Int, right: Int) {
                if (left == lastLeft && right == lastRight) return
                lastLeft = left
                lastRight = right
                onRumbleRequest?.invoke(left, right)
            }
            try {
                while (isActive) {
                    if (!GamepadInjector.isReady() || !shouldForwardLocalRumble()) {
                        emit(0, 0)
                    } else {
                        val packed = GamepadInjector.pumpRumble()
                        val left = (((packed ushr 16) and 0xFFFF).toInt() * 255 + 32767) / 65535
                        val right = ((packed and 0xFFFF).toInt() * 255 + 32767) / 65535
                        emit(left, right)
                    }
                    delay(8)
                }
            } finally {
                emit(0, 0)
            }
        }
    }

    /**
     * 本机模式是否由 GKME 转发虚拟手柄的震动。
     *
     * 实体手柄马达不受系统输入设备震动设置影响，始终转发；手机马达在
     * `vibrate_input_devices` 关闭/不存在时转发，开启时仅在手机实际走 RichTap HD
     * 的情况下转发（RichTap 不经系统振动器，不会被重定向回虚拟手柄）。
     */
    private fun shouldForwardLocalRumble(): Boolean {
        val target = _settings.value.gameVibrationDeviceFor(physicalControllerConnected)
        return when (target.type) {
            VibrationDeviceType.NONE -> false
            VibrationDeviceType.CONTROLLER -> true
            VibrationDeviceType.PHONE -> when (GamepadInjector.systemVibratesInputDevices) {
                null -> false
                false -> true
                true -> PhoneHdHaptics.enabled && HapticInjector.isHapticReady()
            }
        }
    }

    private fun stopBluetooth() {
        btPhaseJob?.cancel()
        btPhaseJob = null
        bluetoothGkmeHelloJob?.cancel()
        bluetoothGkmeHelloJob = null
        bluetoothService?.stop()
        bluetoothService = null
        bluetoothGkmeService?.stop()
        bluetoothGkmeService = null
        vibrator.cancel()
    }

    private fun handleServerToClient(msg: ServerToClient) {
        if (msg.payloadCase == ServerToClient.PayloadCase.DISCONNECT || activeProtocol != ActiveProtocol.WIFI) {
            val generation = transportGeneration
            scope.launch {
                if (generation == transportGeneration) handleWifiControlMessage(msg)
            }
        } else {
            processServerToClientPayload(msg)
        }
    }

    /** Connection boundaries are processed in order on Main, including the input reset. */
    private fun handleWifiControlMessage(msg: ServerToClient) {
        // 电脑发来 Hello（或任何非断开消息）而手机尚未进入 WiFi 协议时，手机再次
        // 发送带设备名和 MAC 的 Hello 完成握手；手动输入 IP 连接时电脑端就是从
        // 这里读取设备名和 MAC。已连接后不再回应，避免与电脑的 Hello 应答形成循环。
        if (msg.payloadCase != ServerToClient.PayloadCase.DISCONNECT &&
            activeProtocol != ActiveProtocol.WIFI
        ) {
            doReconnect()
        }
        if (msg.payloadCase == ServerToClient.PayloadCase.DISCONNECT) {
            stopAutoReconnect()
            udpService.clearPcAddress()
            udpService.resumeBroadcast()
            activeProtocol = ActiveProtocol.NONE
            _connectionState.value = ConnectionState(status = AppText.Res(R.string.i18n_disconnected))
            clearTriggerEffects()
            return
        }
        processServerToClientPayload(msg)
    }

    private fun handleUsbServerToClient(msg: ServerToClient) {
        if (msg.payloadCase == ServerToClient.PayloadCase.DISCONNECT || activeProtocol != ActiveProtocol.USB) {
            val generation = transportGeneration
            scope.launch {
                if (generation == transportGeneration) handleUsbControlMessage(msg)
            }
        } else {
            processServerToClientPayload(msg)
        }
    }

    private fun handleUsbControlMessage(msg: ServerToClient) {
        if (msg.payloadCase != ServerToClient.PayloadCase.DISCONNECT &&
            activeProtocol != ActiveProtocol.USB
        ) {
            doUsbConnect()
        }
        if (msg.payloadCase == ServerToClient.PayloadCase.DISCONNECT) {
            activeProtocol = ActiveProtocol.NONE
            _connectionState.value = _connectionState.value.copy(
                connected = false, phase = ConnectionPhase.LISTENING,
                status = AppText.Res(R.string.i18n_disconnected_8439c1)
            )
            clearTriggerEffects()
            return
        }
        processServerToClientPayload(msg)
    }

    private fun handleAoaServerToClient(msg: ServerToClient) {
        if (msg.payloadCase == ServerToClient.PayloadCase.DISCONNECT || activeProtocol != ActiveProtocol.AOA) {
            val generation = transportGeneration
            scope.launch {
                if (generation == transportGeneration) handleAoaControlMessage(msg)
            }
        } else {
            processServerToClientPayload(msg)
        }
    }

    private fun handleAoaControlMessage(msg: ServerToClient) {
        if (msg.payloadCase != ServerToClient.PayloadCase.DISCONNECT &&
            activeProtocol != ActiveProtocol.AOA
        ) {
            doAoaConnect()
        }
        if (msg.payloadCase == ServerToClient.PayloadCase.DISCONNECT) {
            activeProtocol = ActiveProtocol.NONE
            _connectionState.value = _connectionState.value.copy(
                connected = false, phase = ConnectionPhase.LISTENING,
                status = AppText.Res(R.string.i18n_disconnected_8439c1)
            )
            clearTriggerEffects()
            return
        }
        processServerToClientPayload(msg)
    }

    /** 被控端下发的 LED 优先于拟真，并立即写入实体手柄。 */
    private fun applyHostLed(color: Int, playerLed: Int) {
        val led = LedState(color = color, playerLed = playerLed)
        _ledState.value = led
        _hostLedActive.value = true
        setSimulatedLedPattern(LedSimulationPattern.OFF)
    }

    private fun processServerToClientPayload(msg: ServerToClient) {
        when (msg.payloadCase) {
            ServerToClient.PayloadCase.COMPACT_FRAME -> {
                val cf = msg.compactFrame
                val rumbleLow = if (cf.hasVibration()) cf.vibration.largeMotor.toInt() else 0
                val rumbleHigh = if (cf.hasVibration()) cf.vibration.smallMotor.toInt() else 0
                val hasVibration = cf.hasVibration() &&
                    _settings.value.gameVibrationDeviceFor(physicalControllerConnected).type != VibrationDeviceType.NONE
                // Rumble and adaptive triggers reach the pad through a blocking HID
                // bulkTransfer; keep them off the receive loop so a slow write cannot
                // hold up the rest of the stream (see controllerOutputExecutor).
                val triggerEffects = if (cf.hasTriggerEffects()) cf.triggerEffects else null
                controllerOutputExecutor.execute {
                    if (hasVibration) {
                        val active = rumbleLow != 0 || rumbleHigh != 0
                        // 仅在非 0 或由动到静时下发；持续重复的 0 不再每帧发停止指令。
                        if (active || !gameRumbleStopped) {
                            gameRumbleStopped = !active
                            onRumbleRequest?.invoke(rumbleLow, rumbleHigh)
                        }
                    }
                    triggerEffects?.let { dispatchTriggerEffects(it) }
                }
                if (cf.hasLedState()) {
                    applyHostLed(
                        color = cf.ledState.color.toInt() and 0xFFFFFF,
                        playerLed = cf.ledState.playerLed.toInt(),
                    )
                }
                if (cf.hasTestTone()) {
                    audioPlaybackService.setTestTone(cf.testTone.enabled)
                }
            }
            ServerToClient.PayloadCase.AUDIO_FRAME -> {
                val af = msg.audioFrame
                val pcm = af.pcm.toByteArray()
                if (af.codec.toInt() == BleAudioCodec.CODEC_BLE_ADPCM) {
                    val rate = af.sampleRateHz.toInt()
                    val samples = af.sampleCount.toInt()
                    val decoded = BleAudioCodec.decodeFrame(pcm, samples)
                    if (decoded != null) {
                        logAudioFrameDiag(af.frameIndex, samples, rate, 4, decoded.size)
                        audioExecutor.execute {
                            audioPlaybackService.submitAudio(decoded, rate, 4, 16)
                        }
                    }
                    return
                }
                logAudioFrameDiag(af.frameIndex, af.sampleCount, af.sampleRateHz.toInt(),
                    af.channels.toInt(), pcm.size)
                if (pcm.isNotEmpty()) {
                    val rate = af.sampleRateHz.toInt()
                    val ch = af.channels.toInt()
                    val bits = af.bitsPerSample.toInt()
                    audioExecutor.execute {
                        audioPlaybackService.submitAudio(pcm, rate, ch, bits)
                    }
                }
            }
            ServerToClient.PayloadCase.HD_RUMBLE -> {
                val hr = msg.hdRumble
                // Run on the audio thread so it is serialised with the PCM frames
                // and never blocks the UDP receive loop on a HID write.
                audioExecutor.execute {
                    audioPlaybackService.setHdRumble(
                        hr.leftHighFreqHz, hr.leftHighAmp, hr.leftLowFreqHz, hr.leftLowAmp,
                        hr.rightHighFreqHz, hr.rightHighAmp, hr.rightLowFreqHz, hr.rightLowAmp,
                    )
                }
            }
            ServerToClient.PayloadCase.LED_STATE -> {
                val led = msg.ledState
                applyHostLed(
                    color = led.color.toInt() and 0xFFFFFF,
                    playerLed = led.playerLed.toInt(),
                )
            }
            ServerToClient.PayloadCase.TEST_TONE -> {
                audioPlaybackService.setTestTone(msg.testTone.enabled)
            }
            ServerToClient.PayloadCase.TRIGGER_EFFECTS -> {
                val triggerEffects = msg.triggerEffects
                controllerOutputExecutor.execute { dispatchTriggerEffects(triggerEffects) }
            }
            else -> {}
        }
    }

    /** Routes a TriggerEffects payload to the adaptive-trigger (DualSense effect bytes)
     *  or the trigger-rumble (Xbox amplitudes) callback depending on which fields are set.
     *  Runs on [controllerOutputExecutor]; repeated all-zero (stopped) payloads are dropped
     *  so a PC streaming 0 values does not re-issue a stop every frame. */
    private fun dispatchTriggerEffects(te: TriggerEffects) {
        if (te.hasLeftTriggerRumble() || te.hasRightTriggerRumble()) {
            val active = te.leftTriggerRumble != 0 || te.rightTriggerRumble != 0
            if (active || !triggerRumbleStopped) {
                triggerRumbleStopped = !active
                onTriggerRumbleRequest?.invoke(te.leftTriggerRumble, te.rightTriggerRumble)
            }
        } else {
            val left = te.leftTriggerEffect.toByteArray()
            val right = te.rightTriggerEffect.toByteArray()
            val active = left.any { it != 0.toByte() } || right.any { it != 0.toByte() }
            if (active || !triggerEffectStopped) {
                triggerEffectStopped = !active
                onTriggerEffectsRequest?.invoke(left, right)
            }
        }
    }

    private var lastAudioDiagAt = 0L
    private var audioFramesSinceDiag = 0
    private var audioBytesSinceDiag = 0L
    private var lastAudioFrameIndex = -1
    private var missingAudioFrames = 0L

    private fun logAudioFrameDiag(frameIndex: Int, sampleCount: Int, rate: Int, channels: Int, bytes: Int) {
        audioFramesSinceDiag++
        audioBytesSinceDiag += bytes
        if (lastAudioFrameIndex >= 0) {
            val gap = frameIndex - lastAudioFrameIndex - 1
            if (gap in 1..10000) missingAudioFrames += gap
        }
        lastAudioFrameIndex = frameIndex
        val now = System.currentTimeMillis()
        if (lastAudioDiagAt == 0L) {
            lastAudioDiagAt = now
            return
        }
        if (now - lastAudioDiagAt < 2000) return
        val elapsed = now - lastAudioDiagAt
        GkLog.i(
            "GkmeAudio",
            "Audio in: ${audioFramesSinceDiag * 1000L / elapsed}/s ${audioBytesSinceDiag * 1000L / elapsed} B/s " +
                "missing=$missingAudioFrames frameIndex=$frameIndex samples=$sampleCount rate=$rate ch=$channels pcm=$bytes"
        )
        audioFramesSinceDiag = 0
        audioBytesSinceDiag = 0
        missingAudioFrames = 0
        lastAudioDiagAt = now
    }

    private fun doReconnect() {
        // Reset physical holds on the UI thread before enabling the new channel.
        onInputSessionReset?.invoke()
        inputSession.invalidate(primeWithNeutral = true)
        activeProtocol = ActiveProtocol.WIFI
        udpService.setConnected(true)
        stopAutoReconnect()
        _connectionState.value = _connectionState.value.copy(
            connected = true, phase = ConnectionPhase.CONNECTED,
            status = AppText.Res(R.string.i18n_connected_wifi)
        )
        sendDeviceHello()
    }

    private fun doUsbConnect() {
        onInputSessionReset?.invoke()
        inputSession.invalidate(primeWithNeutral = true)
        activeProtocol = ActiveProtocol.USB
        _connectionState.value = _connectionState.value.copy(
            connected = true, phase = ConnectionPhase.CONNECTED,
            status = AppText.Res(R.string.i18n_connected_usb)
        )
        sendDeviceHelloUsb()
    }

    private fun doAoaConnect() {
        onInputSessionReset?.invoke()
        inputSession.invalidate(primeWithNeutral = true)
        activeProtocol = ActiveProtocol.AOA
        _connectionState.value = _connectionState.value.copy(
            connected = true, phase = ConnectionPhase.CONNECTED,
            status = AppText.Res(R.string.i18n_connected_usb)
        )
        sendDeviceHelloAoa()
    }

    /** Sends the ClientToServer Hello carrying the device name and MAC. Sent when
     *  the PC's Hello establishes the connection (handshake) and on auto-reconnect,
     *  so the PC can learn the phone identity even for manual IP connections. */
    private fun sendDeviceHello() {
        val generation = transportGeneration
        scope.launch(Dispatchers.IO) {
            if (generation == transportGeneration) udpService.sendClientToServer(buildDeviceHello())
        }
    }

    private fun sendDeviceHelloUsb() {
        val generation = transportGeneration
        scope.launch(Dispatchers.IO) {
            if (generation == transportGeneration) usbService.sendClientToServer(buildDeviceHello())
        }
    }

    private fun sendDeviceHelloAoa() {
        val generation = transportGeneration
        scope.launch(Dispatchers.IO) {
            if (generation == transportGeneration) aoaService.sendClientToServer(buildDeviceHello())
        }
    }

    private fun buildDeviceHello(): ClientToServer {
        val hello = Hello.newBuilder()
            .setProtocolVersion(1)
            .setDeviceName(getRealDeviceName())
            .setMacAddress(getDeviceId())
            .build()
        return ClientToServer.newBuilder()
            .setHello(hello)
            .build()
    }

    private fun startAutoReconnect() {
        if (reconnectJob != null) return
        reconnectJob = scope.launch {
            while (true) {
                // 网络/IP 变化时旧 socket 不再收发，先重新绑定本地 IP 恢复通道
                udpService.refresh()
                val addr = udpService.pcAddress
                if (addr != null && activeProtocol != ActiveProtocol.WIFI) {
                    sendDeviceHello()
                }
                delay(2000)
            }
        }
    }

    private fun stopAutoReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
    }

    var onRumbleRequest: ((largeMotor: Int, smallMotor: Int) -> Unit)? = null
    var onControllerVibrationRequest: ((controllerIndex: Int, leftAmp: Int, rightAmp: Int) -> Unit)? = null
    var onVoiceCoilMotorOutputUpdate: ((leftAmp: Int, rightAmp: Int) -> Unit)? = null
    var onTriggerEffectsRequest: ((left: ByteArray?, right: ByteArray?) -> Unit)? = null
    var onTriggerRumbleRequest: ((left: Int, right: Int) -> Unit)? = null

    // PC 无震动时仍会每帧下发 0 值。这里缓存每条震动通路的“已停止”状态，只在由动到静
    // （下落沿）时下发一次停止，之后重复的 0 直接丢弃，避免每帧都重复发停止指令。非 0 值
    // 仍每帧下发，保留各后端既有的保活/刷新行为。主要由 controllerOutputExecutor 单线程访问。
    @Volatile
    private var gameRumbleStopped = true

    @Volatile
    private var triggerRumbleStopped = true

    @Volatile
    private var triggerEffectStopped = true

    suspend fun sendGamepadState(state: GamepadInput) {
        sendGamepadState(state, inputGeneration)
    }

    internal suspend fun sendGamepadState(state: GamepadInput, generation: Long) {
        inputSession.send(generation, state, ::sendGamepadStateOrdered)
    }

    private suspend fun sendGamepadStateOrdered(state: GamepadInput) {
        when (_settings.value.connectionMode) {
            ConnectionMode.WIFI -> {
                when (activeProtocol) {
                    ActiveProtocol.EMOTION -> {
                        val gs = GamepadState(
                            buttons = state.buttons.toUInt(),
                            leftStickX = state.leftStickX.toShort(),
                            leftStickY = state.leftStickY.toShort(),
                            rightStickX = state.rightStickX.toShort(),
                            rightStickY = state.rightStickY.toShort(),
                            leftTrigger = state.leftTrigger,
                            rightTrigger = state.rightTrigger,
                            dpad = state.dpad,
                            gyroX = state.gyroX,
                            gyroY = state.gyroY,
                            gyroZ = state.gyroZ,
                            accelX = state.accelX,
                            accelY = state.accelY,
                            accelZ = state.accelZ,
                            batteryLevel = state.batteryLevel,
                            isCharging = state.isCharging,
                            touches = state.touchesList.map { tp ->
                                com.zyz4.gkme.model.TouchPoint(
                                    id = tp.id, x = tp.x, y = tp.y, active = tp.active
                                )
                            }
                        )
                        dsuService?.updateGamepadState(gs)
                    }
                    else -> {
                        if (activeProtocol != ActiveProtocol.WIFI) return
                        if (udpService.pcAddress == null) return
                        udpService.sendGamepadInput(state)
                    }
                }
            }
            ConnectionMode.BLUETOOTH -> {
                if (_settings.value.isBluetoothGkme) {
                    if (activeProtocol != ActiveProtocol.BT_GKME) return
                    bluetoothGkmeService?.sendGamepadInput(state)
                    return
                }
                val phase = _connectionState.value.phase
                if (phase != ConnectionPhase.CONNECTED) return
                sendBluetoothGamepad(state)
            }
            ConnectionMode.USB -> {
                when (activeProtocol) {
                    ActiveProtocol.USB -> if (usbService.peerConnected) usbService.sendGamepadInput(state)
                    ActiveProtocol.AOA -> if (aoaService.peerConnected) aoaService.sendGamepadInput(state)
                    else -> return
                }
            }
            ConnectionMode.LOCAL -> {
                if (GamepadInjector.isReady()) GamepadInjector.update(state)
            }
        }
    }

    /**
     * Sends one mono microphone window to the PC over the active controller
     * transport. Only WiFi (protobuf/UDP) and USB (protobuf/TCP) carry the
     * ClientToServer envelope; other modes have no PC microphone endpoint.
     */
    private fun isMicrophoneLinkActive(settings: AppSettings): Boolean = when (settings.connectionMode) {
        ConnectionMode.WIFI -> activeProtocol == ActiveProtocol.WIFI && udpService.pcAddress != null
        ConnectionMode.USB ->
            (activeProtocol == ActiveProtocol.USB && usbService.peerConnected) ||
                (activeProtocol == ActiveProtocol.AOA && aoaService.peerConnected)
        ConnectionMode.BLUETOOTH ->
            settings.isBluetoothGkme &&
                activeProtocol == ActiveProtocol.BT_GKME &&
                bluetoothGkmeService?.peerConnected == true
        else -> false
    }

    private fun sendMicrophoneFrame(
        pcm: ByteArray,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        frameIndex: Int,
    ) {
        val settings = _settings.value
        if (!settings.forwardMicrophone) return
        if (!isMicrophoneLinkActive(settings)) return
        val frame = MicrophoneFrame.newBuilder()
            .setSampleRateHz(sampleRate)
            .setChannels(channels)
            .setBitsPerSample(bitsPerSample)
            .setFrameIndex(frameIndex)
            .setSampleCount(pcm.size / (channels * (bitsPerSample / 8)).coerceAtLeast(1))
            .setPcm(ByteString.copyFrom(pcm))
            .build()
        val message = ClientToServer.newBuilder().setMicrophoneFrame(frame).build()
        // BLE microphone frames are sent synchronously on the capture thread
        // so concurrent Dispatchers.IO launches cannot reorder or delay them.
        // The transport only enqueues small frames and drops mic data when the
        // link is already backlogged, so this does not stall audio capture.
        if (settings.connectionMode == ConnectionMode.BLUETOOTH) {
            if (settings.isBluetoothGkme && activeProtocol == ActiveProtocol.BT_GKME) {
                bluetoothGkmeService?.sendClientToServer(message)
            }
            return
        }
        val generation = transportGeneration
        scope.launch(Dispatchers.IO) {
            if (generation != transportGeneration) return@launch
            when (settings.connectionMode) {
                ConnectionMode.WIFI -> {
                    if (activeProtocol == ActiveProtocol.WIFI) {
                        udpService.sendClientToServer(message)
                    }
                }
                ConnectionMode.USB -> {
                    when (activeProtocol) {
                        ActiveProtocol.USB -> if (usbService.peerConnected) usbService.sendClientToServer(message)
                        ActiveProtocol.AOA -> if (aoaService.peerConnected) aoaService.sendClientToServer(message)
                        else -> {}
                    }
                }
                else -> {}
            }
        }
    }

    /** Send a mouse report for WiFi/UDP or USB mode. */
    fun sendMouseReport(
        button: Byte, dx: Short, dy: Short, wheel: Short, hWheel: Short = 0,
        source: MouseReportSource = MouseReportSource.VIRTUAL,
    ) {
        onMouseOutputObserved?.invoke(
            button.toInt(), dx.toInt(), dy.toInt(), wheel.toInt(), hWheel.toInt(), source
        )
        when (_settings.value.connectionMode) {
            ConnectionMode.BLUETOOTH -> {
                if (_settings.value.isBluetoothGkme) {
                    if (activeProtocol != ActiveProtocol.BT_GKME) return
                    onMouseReport?.invoke(
                        button.toInt(), dx.toInt(), dy.toInt(), wheel.toInt(), hWheel.toInt(), source
                    )
                    return
                }
                val phase = _connectionState.value.phase
                if (phase != ConnectionPhase.CONNECTED) return
                var btn = button.toInt()
                if (btn == 0 && (dx != 0.toShort() || dy != 0.toShort())) {
                    btn = _lastMouseButtonsBt
                } else {
                    _lastMouseButtonsBt = btn
                }
                // 蓝牙描述符不再声明 Resolution Multiplier Feature，滚轮原始单位
                // 就是“1 = 1 格”，因此这里不做任何换算。
                bluetoothService?.sendMouseReport(btn.toByte(), dx, dy, wheel, hWheel)
            }
            ConnectionMode.WIFI -> {
                // 鼠标数据不再走独立 UDP 包，而是写入 ViewModel 的 _gamepadState。
                // 普通手柄循环包（每 ~10ms）自动带上最新的鼠标字段，合并为一个包。
                if (activeProtocol != ActiveProtocol.WIFI) return
                onMouseReport?.invoke(
                    button.toInt(), dx.toInt(), dy.toInt(), wheel.toInt(), hWheel.toInt(), source
                )
            }
            ConnectionMode.USB -> {
                if (activeProtocol != ActiveProtocol.USB && activeProtocol != ActiveProtocol.AOA) return
                onMouseReport?.invoke(
                    button.toInt(), dx.toInt(), dy.toInt(), wheel.toInt(), hWheel.toInt(), source
                )
            }
            // 本机模式的虚拟鼠标只接收 GamepadInput 帧内的鼠标字段（实体手柄映射 /
            // 陀螺仪），屏幕触摸板产生的独立鼠标报告不注入，避免与屏幕触摸冲突。
            ConnectionMode.LOCAL -> {}
        }
    }

    fun sendKeyboardReport(modifier: Byte, keys: ByteArray) {
        when (_settings.value.connectionMode) {
            ConnectionMode.BLUETOOTH -> {
                if (_settings.value.isBluetoothGkme) return
                val phase = _connectionState.value.phase
                if (phase != ConnectionPhase.CONNECTED) return
                bluetoothService?.sendKeyboardReport(modifier, keys)
            }
            ConnectionMode.WIFI -> {
                if (activeProtocol != ActiveProtocol.WIFI) return
                scope.launch(Dispatchers.IO) {
                    udpService.sendKeyboardReport(modifier, keys)
                }
            }
            // USB carries the keyboard inside the regular GamepadInput frame
            // (see GkViewModel); no separate HID report is needed.
            ConnectionMode.USB -> {}
            // LOCAL also carries the keyboard inside the GamepadInput frame.
            ConnectionMode.LOCAL -> {}
        }
    }

    private fun getRealDeviceName(): String {
        // minSdk 26，Settings.Global.DEVICE_NAME（API 25+）始终可用。
        return Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?: Build.MODEL
    }

    /** Stable identity of the physical phone, broadcast to the PC. Despite the
     *  protocol field being named the "MAC" (`Hello.mac_address` / `GKME|name|mac`),
     *  it actually carries ANDROID_ID, which survives reboots and app updates and
     *  is unique per app-signing-key + user. Renamed from `getMacAddress` to avoid
     *  the false implication of a real hardware MAC. */
    // ANDROID_ID 用作被控端稳定标识（默认值），这是该字段的预期用途。
    @SuppressLint("HardwareIds")
    fun getDeviceId(): String {
        return try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
                ?.uppercase()
                ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    fun getServerIp(): String {
        return getAllLocalIpAddresses().firstOrNull() ?: ""
    }

    fun getAllLocalIpAddresses(): List<String> {
        return getAllLocalIpAddressesInternal()
    }
}
