package com.zyz4.gkme.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothHidDeviceAppQosSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.zyz4.gkme.data.PairingStateRepository
import com.zyz4.gkme.model.AppSettings
import com.zyz4.gkme.model.TargetPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import android.util.Log
import androidx.annotation.RequiresApi
import kotlin.time.Duration.Companion.milliseconds

@SuppressLint("MissingPermission")
@RequiresApi(Build.VERSION_CODES.P)
class ClassicHidTransport(
    private val context: Context,
    private val pairingStateRepository: PairingStateRepository,
) : BluetoothHidService {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private val bluetoothManager: BluetoothManager by lazy {
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    }
    private val bluetoothAdapter: BluetoothAdapter by lazy {
        bluetoothManager.adapter
    }

    @Volatile
    private var hidDevice: BluetoothHidDevice? = null
    @Volatile
    private var connectedDevice: BluetoothDevice? = null
    private var lastReport: ByteArray = ByteArray(0)
    /** Resolution Multiplier feature value for the mouse (Report ID 20): bits0-1 vertical,
     *  bits2-3 horizontal. The descriptor's Logical Max is 1 (Physical Max 120), so 1 means
     *  high-resolution (120 raw units per WHEEL_DELTA detent) on both axes. */
    private var resolutionFeature: Byte = 0x05  // vertical 1, horizontal 1 => high-res on
    private var currentSettings: AppSettings? = null
    private var onOutputReport: ((ByteArray) -> Unit)? = null

    private val started = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)

    /** True while we are waiting for the unregister callback before registering. */
    private var pendingUnregisterThenRegister = false
    private var registerAttempts = 0

    /**
     * True once the system confirmed a registration during this session. A registration timeout is
     * only retryable after that point: the very first timeout on a stack that never registered
     * anything means the ROM's HID Device service failed to start, which a retry cannot fix.
     */
    private var everRegistered = false
    private var registerJob: Job? = null
    private var unregisterJob: Job? = null
    private val registerExecutor = Executors.newSingleThreadExecutor()

    /**
     * Compact, ordered trace of every registration stage. It survives retries so the final
     * status line can show *where* the pipeline stalled instead of only "no callback".
     */
    private val registrationTrace = CopyOnWriteArrayList<String>()

    /** True during an explicit re-registration (e.g. target platform switch) to ignore disconnect callbacks. */
    private var restarting = false
    private val sendFailedCounter = AtomicInteger(0)

    override val transportType: BluetoothTransportType = BluetoothTransportType.CLASSIC

    private val _connectionPhase = MutableStateFlow(ConnectionPhase.IDLE)
    override val connectionPhase: StateFlow<ConnectionPhase> = _connectionPhase.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val deviceCallback by lazy {
        object : BluetoothHidDevice.Callback() {
            override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                if (stopping.get()) return
                if (registered) {
                    addTrace("callback=registered")
                    registerAttempts = 0
                    everRegistered = true
                    _lastError.value = null
                    pendingUnregisterThenRegister = false
                    cancelUnregisterTimeout()
                    restarting = false
                    cancelRegisterWatchdog()
                    scope.launch { tryAutoReconnect() }
                } else {
                    if (!started.get()) return
                    addTrace("callback=unregistered(pending=$pendingUnregisterThenRegister)")
                    if (pendingUnregisterThenRegister) {
                        // Unregister finished — now (re)register with a clean slate.
                        pendingUnregisterThenRegister = false
                        cancelUnregisterTimeout()
                        scope.launch {
                            delay(300.milliseconds)
                            if (started.get() && !stopping.get() &&
                                _connectionPhase.value == ConnectionPhase.REGISTERING_PROFILE
                            ) {
                                registerApp()
                            }
                        }
                    } else {
                        if (_lastError.value == null) {
                            _lastError.value = "HID app was unregistered by the system"
                        }
                        handleRegisterFailure()
                    }
                }
            }

            override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
                if (stopping.get()) return
                when (state) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        connectedDevice = device
                        _connectionPhase.value = ConnectionPhase.CONNECTED
                        scope.launch { pairingStateRepository.savePairedDevice(device) }
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        if (!started.get()) return
                        connectedDevice = null
                        if (restarting || _connectionPhase.value == ConnectionPhase.REGISTERING_PROFILE) return
                        _connectionPhase.value = ConnectionPhase.DISCONNECTED
                        scope.launch {
                            delay(500.milliseconds)
                            if (started.get() && !stopping.get() && _connectionPhase.value == ConnectionPhase.DISCONNECTED) {
                                tryAutoReconnect()
                            }
                        }
                    }
                }
            }

            override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
                // The only Feature report in this descriptor is the mouse Resolution
                // Multiplier (Report ID 20); reply with the current value.
                if (type == BluetoothHidDevice.REPORT_TYPE_FEATURE && id == MULTIPLIER_REPORT_ID.toByte()) {
                    try {
                        hidDevice?.replyReport(device, type, id, byteArrayOf(resolutionFeature))
                    } catch (_: Exception) {}
                    return
                }
                val size = bufferSize.coerceIn(1, 64)
                val data = lastReport.copyOf(size)
                try {
                    hidDevice?.replyReport(device, type, id, data)
                } catch (_: Exception) {}
            }

            override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
                if (type == BluetoothHidDevice.REPORT_TYPE_FEATURE && id == MULTIPLIER_REPORT_ID.toByte() && data.isNotEmpty()) {
                    resolutionFeature = data[0]
                    try {
                        hidDevice?.replyReport(device, type, id, data)
                    } catch (_: Exception) {}
                    return
                }
                onOutputReport?.invoke(data)
            }

            override fun onSetProtocol(device: BluetoothDevice, protocol: Byte) {}

            override fun onVirtualCableUnplug(device: BluetoothDevice) {
                if (stopping.get()) return
                connectedDevice = null
                if (restarting || _connectionPhase.value == ConnectionPhase.REGISTERING_PROFILE) return
                scope.launch {
                    delay(500.milliseconds)
                    if (started.get() && !stopping.get()) {
                        tryAutoReconnect()
                    }
                }
            }
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (!started.get() || stopping.get()) {
                bluetoothAdapter.closeProfileProxy(profile, proxy)
                return
            }
            addTrace("proxy=connected")
            cancelRegisterWatchdog()
            hidDevice = proxy as BluetoothHidDevice
            if (restarting) {
                // Target-platform switch: the old descriptor must be unregistered first.
                unregisterThenRegister()
            } else {
                // First registration for this start: go straight to registerApp(). Waiting for
                // an unregister callback that may never arrive could otherwise stall forever.
                registerApp()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (stopping.get()) return
            hidDevice = null
            if (started.get() && _connectionPhase.value != ConnectionPhase.IDLE) {
                scope.launch {
                    delay(500.milliseconds)
                    if (started.get() && !stopping.get() && hidDevice == null) {
                        requestProfileProxy()
                    }
                }
            }
        }
    }

    override fun start(settings: AppSettings, onOutputReport: (ByteArray) -> Unit) {
        if (!started.compareAndSet(false, true)) return
        stopping.set(false)
        if (!isBluetoothEnabled()) {
            _lastError.value = "Bluetooth adapter is turned off"
            Log.e("ClassicHid", "start aborted: Bluetooth adapter is off")
            started.set(false)
            _connectionPhase.value = ConnectionPhase.ERROR
            return
        }
        cancelRegisterWatchdog()
        cancelUnregisterTimeout()
        registerAttempts = 0
        everRegistered = false
        pendingUnregisterThenRegister = false
        restarting = false
        registrationTrace.clear()
        _lastError.value = null
        this.onOutputReport = onOutputReport
        currentSettings = settings
        val reportSize = 11
        lastReport = ByteArray(reportSize)
        _connectionPhase.value = ConnectionPhase.REGISTERING_PROFILE
        requestProfileProxy()
    }

    override fun sendReport(report: ByteArray) {
        val device = connectedDevice ?: return
        val hid = hidDevice ?: return
        
        if (sendFailedCounter.get() > 50) {
            Log.w("ClassicHid", "sendReport dropped - too many consecutive failures")
            return
        }

        lastReport = report
        val reportId = gamepadReportId()
        try {
            val ok = hid.sendReport(device, reportId, report)
            if (!ok) {
                val count = sendFailedCounter.incrementAndGet()
                if (count % 10 == 0) {
                    Log.w("ClassicHid", "sendReport returned false, count=$count")
                }
            } else {
                sendFailedCounter.set(0)
            }
        } catch (e: Exception) {
            Log.e("ClassicHid", "sendReport exception", e)
            sendFailedCounter.incrementAndGet()
        }
    }

    /**
     * The gamepad Report ID depends on the registered descriptor. Combo descriptors embed the
     * gamepad as Report ID 19, while gamepad-only descriptors expose it as Report ID 1 (matching
     * the legacy 3.0.2 layout).
     */
    private fun gamepadReportId(): Int = when (currentSettings?.targetPlatform) {
        TargetPlatform.ANDROID_GAMEPAD_ONLY,
        TargetPlatform.WINDOWS_GAMEPAD_ONLY -> GAMEPAD_REPORT_ID_ONLY
        else -> GAMEPAD_REPORT_ID_COMBO
    }

    private val mouseSendFailedCounter = AtomicInteger(0)

    override fun sendMouseReport(button: Byte, dx: Short, dy: Short, wheel: Short, hWheel: Short) {
        val device = connectedDevice ?: return
        val hid = hidDevice ?: return

        if (mouseSendFailedCounter.get() > 50) {
            Log.w("ClassicHidMouse", "sendMouseReport dropped - too many consecutive failures")
            return
        }

        // Report ID 18 payload: [buttons][dx int16 LE][dy int16 LE][wheel int16 LE][pan int16 LE].
        // Must match GKMD's USB mouse descriptor (16-bit fields, 120-count high-res wheel).
        val report = ByteArray(9)
        report[0] = button
        report[1] = (dx.toInt() and 0xFF).toByte()
        report[2] = ((dx.toInt() shr 8) and 0xFF).toByte()
        report[3] = (dy.toInt() and 0xFF).toByte()
        report[4] = ((dy.toInt() shr 8) and 0xFF).toByte()
        report[5] = (wheel.toInt() and 0xFF).toByte()
        report[6] = ((wheel.toInt() shr 8) and 0xFF).toByte()
        report[7] = (hWheel.toInt() and 0xFF).toByte()
        report[8] = ((hWheel.toInt() shr 8) and 0xFF).toByte()

        try {
            val ok = hid.sendReport(device, 18, report)
            if (!ok) {
                val count = mouseSendFailedCounter.incrementAndGet()
                if (count % 10 == 0) {
                    Log.w("ClassicHidMouse", "sendMouseReport returned false, count=$count")
                }
            } else {
                mouseSendFailedCounter.set(0)
            }
        } catch (e: Exception) {
            Log.e("ClassicHidMouse", "sendMouseReport exception", e)
            mouseSendFailedCounter.incrementAndGet()
        }
    }

    private val keyboardSendFailedCounter = AtomicInteger(0)

    override fun sendKeyboardReport(modifier: Byte, keys: ByteArray) {
        val device = connectedDevice ?: return
        val hid = hidDevice ?: return

        if (keyboardSendFailedCounter.get() > 50) {
            Log.w("ClassicHidKeyboard", "sendKeyboardReport dropped - too many consecutive failures")
            return
        }

        try {
            val report = ByteArray(7)
            report[0] = modifier
            keys.copyInto(report, 1, 0, minOf(keys.size, 6))
            val ok = hid.sendReport(device, 17, report)
            if (!ok) {
                val count = keyboardSendFailedCounter.incrementAndGet()
                if (count % 10 == 0) {
                    Log.w("ClassicHidKeyboard", "sendKeyboardReport returned false, count=$count")
                }
            } else {
                keyboardSendFailedCounter.set(0)
            }
        } catch (e: Exception) {
            Log.e("ClassicHidKeyboard", "sendKeyboardReport exception", e)
            keyboardSendFailedCounter.incrementAndGet()
        }
    }

    override fun stop() {
        stopping.set(true)
        started.set(false)
        cleanup()
        onOutputReport = null
        _connectionPhase.value = ConnectionPhase.IDLE
    }

    /**
     * Re-registers the HID profile with a new descriptor (e.g. after switching the target
     * platform) without stopping the service. The currently connected host is disconnected and
     * the saved pairing is expected to have been cleared by the caller.
     */
    override fun restart(settings: AppSettings, onOutputReport: (ByteArray) -> Unit) {
        if (stopping.get()) return
        if (!started.get()) {
            start(settings, onOutputReport)
            return
        }
        cancelRegisterWatchdog()
        cancelUnregisterTimeout()
        pendingUnregisterThenRegister = false
        registerAttempts = 0
        everRegistered = false
        restarting = true
        registrationTrace.clear()
        _lastError.value = null
        currentSettings = settings
        this.onOutputReport = onOutputReport
        val reportSize = 11
        lastReport = ByteArray(reportSize)
        connectedDevice?.let { device ->
            try {
                hidDevice?.disconnect(device)
            } catch (_: Exception) {}
        }
        connectedDevice = null
        _connectionPhase.value = ConnectionPhase.REGISTERING_PROFILE
        if (hidDevice == null) {
            requestProfileProxy()
        } else {
            unregisterThenRegister()
        }
    }

    private fun cleanup() {
        cancelRegisterWatchdog()
        cancelUnregisterTimeout()
        pendingUnregisterThenRegister = false
        restarting = false
        try {
            hidDevice?.unregisterApp()
        } catch (_: Exception) {}
        hidDevice?.let {
            bluetoothAdapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, it)
        }
        hidDevice = null
        connectedDevice = null
    }

    private fun requestProfileProxy() {
        if (stopping.get() || !started.get()) return
        addTrace("proxy=requested")
        val requested = try {
            bluetoothAdapter.getProfileProxy(context, profileListener, BluetoothProfile.HID_DEVICE)
        } catch (e: Exception) {
            addTrace("proxy=threw(${e.javaClass.simpleName})")
            _lastError.value = "getProfileProxy(HID_DEVICE) failed: ${e.javaClass.simpleName}: ${e.message}"
            Log.e("ClassicHid", "getProfileProxy(HID_DEVICE) threw", e)
            handleRegisterFailure()
            return
        }
        if (!requested) {
            addTrace("proxy=false")
            _lastError.value = "HID_DEVICE profile proxy unavailable (getProfileProxy returned false)"
            Log.e("ClassicHid", "getProfileProxy(HID_DEVICE) returned false")
            handleRegisterFailure()
            return
        }
        addTrace("proxy=true")
        startWatchdog(
            PROXY_TIMEOUT_MS,
            "HID_DEVICE profile proxy did not connect within ${PROXY_TIMEOUT_MS}ms (onServiceConnected not called)",
        )
    }

    private fun addTrace(step: String) {
        registrationTrace.add(step)
        while (registrationTrace.size > MAX_TRACE_STEPS) {
            registrationTrace.removeAt(0)
        }
        Log.i("ClassicHid", "registration: $step")
    }

    private fun traceSummary(): String = registrationTrace.joinToString(" -> ")

    private fun startUnregisterTimeout() {
        cancelUnregisterTimeout()
        unregisterJob = scope.launch {
            delay(UNREGISTER_TIMEOUT_MS.milliseconds)
            if (started.get() && !stopping.get() && pendingUnregisterThenRegister &&
                _connectionPhase.value == ConnectionPhase.REGISTERING_PROFILE
            ) {
                addTrace("unregister=timeout(${UNREGISTER_TIMEOUT_MS}ms)")
                pendingUnregisterThenRegister = false
                // A missing unregister callback must not burn a registration attempt: try to
                // register anyway. If the app is still registered, registerApp() reports false
                // and only that genuine failure is counted.
                registerApp()
            }
        }
    }

    private fun cancelUnregisterTimeout() {
        unregisterJob?.cancel()
        unregisterJob = null
    }

    /**
     * Unregisters before registering so a stale system-level registration (e.g. left over from a
     * previous process or from the old target-platform descriptor) can never make registerApp()
     * fail silently. Used only for retries and platform switches; the first attempt registers
     * directly. If the unregister callback never arrives, [startUnregisterTimeout] forces the
     * registration instead of stalling the whole retry cycle.
     */
    private fun unregisterThenRegister() {
        if (stopping.get() || !started.get()) return
        if (_connectionPhase.value != ConnectionPhase.REGISTERING_PROFILE) return
        val hid = hidDevice
        if (hid == null) {
            addTrace("unregister=skipped(no proxy)")
            requestProfileProxy()
            return
        }
        cancelRegisterWatchdog()
        pendingUnregisterThenRegister = true
        addTrace("unregister=called")
        val ok = try {
            hid.unregisterApp()
        } catch (e: Exception) {
            addTrace("unregister=threw(${e.javaClass.simpleName})")
            false
        }
        if (ok) {
            addTrace("unregister=true")
            startUnregisterTimeout()
        } else {
            // Nothing stale registered — no callback will arrive, register directly.
            addTrace("unregister=false")
            pendingUnregisterThenRegister = false
            scope.launch {
                delay(300.milliseconds)
                if (started.get() && !stopping.get() &&
                    _connectionPhase.value == ConnectionPhase.REGISTERING_PROFILE
                ) {
                    registerApp()
                }
            }
        }
    }

    private fun registerApp() {
        if (stopping.get() || !started.get()) return
        if (_connectionPhase.value != ConnectionPhase.REGISTERING_PROFILE) return
        val hid = hidDevice
        if (hid == null) {
            addTrace("register=skipped(no proxy)")
            requestProfileProxy()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            _lastError.value = "BLUETOOTH_CONNECT permission is not granted"
            Log.e("ClassicHid", "BLUETOOTH_CONNECT is not granted; HID registration will fail")
        }
        val settings = currentSettings
        val desc = when (settings?.targetPlatform) {
            TargetPlatform.WINDOWS -> COMBO_WIN_HID_DESCRIPTOR
            TargetPlatform.ANDROID -> COMBO_ANDROID_HID_DESCRIPTOR
            TargetPlatform.LINUX -> COMBO_LINUX_HID_DESCRIPTOR
            TargetPlatform.ANDROID_GAMEPAD_ONLY -> ANDROID_GAMEPAD_ONLY_HID_DESCRIPTOR
            TargetPlatform.UNIVERSAL_KM -> KEYBOARD_MOUSE_HID_DESCRIPTOR
            TargetPlatform.WINDOWS_GAMEPAD_ONLY -> WINDOWS_GAMEPAD_ONLY_HID_DESCRIPTOR
            null -> COMBO_ANDROID_HID_DESCRIPTOR
        }
        val deviceName = getRealDeviceName()
        val label = "Virtual HID Controller"
        val subclass = when (settings?.targetPlatform) {
            TargetPlatform.ANDROID_GAMEPAD_ONLY,
            TargetPlatform.WINDOWS_GAMEPAD_ONLY -> BluetoothHidDevice.SUBCLASS2_GAMEPAD
            else -> BluetoothHidDevice.SUBCLASS1_COMBO
        }
        val sdp = BluetoothHidDeviceAppSdpSettings(
            deviceName,
            label,
            deviceName,
            subclass,
            desc,
        )
        val qos = BluetoothHidDeviceAppQosSettings(
            BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
            0, 0, 0, 0, 0,
        )
        val diagnostic = "target=${settings?.targetPlatform}, subclass=$subclass, " +
            "descriptor=${desc.size}B, sdk=${Build.VERSION.SDK_INT}"
        addTrace("register=called($diagnostic)")
        try {
            val ok = hid.registerApp(sdp, qos, qos, registerExecutor, deviceCallback)
            if (ok) {
                addTrace("register=true")
                startWatchdog(
                    REGISTER_TIMEOUT_MS,
                    "no registration callback within ${REGISTER_TIMEOUT_MS}ms",
                    probeSystem = true,
                )
            } else {
                addTrace("register=false")
                _lastError.value = "registerApp() returned false ($diagnostic)"
                Log.w("ClassicHid", "registerApp returned false ($diagnostic)")
                handleRegisterFailure()
            }
        } catch (e: Exception) {
            addTrace("register=threw(${e.javaClass.simpleName})")
            _lastError.value = "registerApp() threw ${e.javaClass.simpleName}: ${e.message} ($diagnostic)"
            Log.e("ClassicHid", "registerApp threw ($diagnostic)", e)
            handleRegisterFailure()
        }
    }

    private fun handleRegisterFailure(probeSystem: Boolean = false) {
        if (stopping.get() || !started.get()) return
        if (_connectionPhase.value == ConnectionPhase.IDLE) return
        cancelRegisterWatchdog()
        cancelUnregisterTimeout()
        pendingUnregisterThenRegister = false
        val reason = _lastError.value
        if (reason != null) addTrace("fail=$reason")
        // A registration timeout on a stack that has never confirmed a registration means the
        // HID Device service itself failed to start. Probe the system to tell that apart from a
        // merely slow callback: unregisterApp() can only succeed if something really registered.
        if (probeSystem && !everRegistered && !probeSystemHidService()) return
        registerAttempts++
        if (registerAttempts >= MAX_REGISTER_ATTEMPTS) {
            val trace = traceSummary()
            _lastError.value = buildString {
                append(reason ?: "HID profile registration failed")
                append("; gave up after $registerAttempts attempts")
                if (trace.isNotBlank()) append("; trace: $trace")
            }
            Log.e("ClassicHid", "HID profile registration failed after $registerAttempts attempts: $trace")
            _connectionPhase.value = ConnectionPhase.ERROR
            return
        }
        Log.w("ClassicHid", "HID profile registration attempt $registerAttempts failed, retrying")
        // Clear the per-attempt reason; registrationTrace keeps the full failure history.
        _lastError.value = null
        _connectionPhase.value = ConnectionPhase.REGISTERING_PROFILE
        scope.launch {
            delay(REGISTER_RETRY_DELAY_MS.milliseconds)
            if (started.get() && !stopping.get() &&
                _connectionPhase.value == ConnectionPhase.REGISTERING_PROFILE
            ) {
                unregisterThenRegister()
            }
        }
    }

    /**
     * Probes whether the Bluetooth stack really has a HID Device app registered.
     *
     * `registerApp()` returning true only means the request was accepted; the actual registration
     * happens in the Bluetooth process and is reported back through `onAppStatusChanged()`. When
     * that never arrives, `unregisterApp()` is the only way to ask the stack directly:
     * the native `unregister_app()` returns false when its `app_registered` flag is still unset,
     * i.e. the BTA HID Device enable step (`BTA_HD_ENABLE_EVT` / `HID_DevRegister()` L2CAP PSM
     * registration) failed. AOSP only logs that failure, which is why the app otherwise sees
     * nothing but "no callback". Retrying can never fix it, so it is reported as final.
     *
     * @return true when the normal retry path should continue, false when a final error was set.
     */
    private fun probeSystemHidService(): Boolean {
        val hid = hidDevice
        if (hid == null) {
            addTrace("probe=skipped(no proxy)")
            return true
        }
        val registeredInStack = try {
            hid.unregisterApp()
        } catch (e: Exception) {
            addTrace("probe=threw(${e.javaClass.simpleName})")
            return true
        }
        addTrace("probe-unregister=$registeredInStack")
        if (registeredInStack) {
            // Something really is registered (the callback was just lost); let the normal retry
            // path cycle it, bounded by MAX_REGISTER_ATTEMPTS, instead of declaring the service
            // unavailable.
            addTrace("probe=registered-in-stack")
            return true
        }
        val reason = _lastError.value ?: "HID profile registration did not complete"
        val trace = traceSummary()
        _lastError.value = buildString {
            append(reason)
            append("; unregisterApp()=false, so the Bluetooth stack has no HID Device app registered")
            append(" and its HID Device service never started (BTA_HD_ENABLE_EVT/HID_DevRegister failed)")
            append(" - retrying in this session cannot help; restart Bluetooth (or the phone) once and try again")
            if (trace.isNotBlank()) append("; trace: $trace")
        }
        Log.e("ClassicHid", "HID Device service unavailable in this ROM: $trace")
        _connectionPhase.value = ConnectionPhase.ERROR
        return false
    }

    private fun startWatchdog(timeoutMs: Long, message: String, probeSystem: Boolean = false) {
        cancelRegisterWatchdog()
        registerJob = scope.launch {
            delay(timeoutMs.milliseconds)
            if (started.get() && !stopping.get() &&
                _connectionPhase.value == ConnectionPhase.REGISTERING_PROFILE
            ) {
                addTrace("timeout=${timeoutMs}ms")
                if (_lastError.value == null) {
                    _lastError.value = message
                }
                handleRegisterFailure(probeSystem = probeSystem)
            }
        }
    }

    private fun cancelRegisterWatchdog() {
        registerJob?.cancel()
        registerJob = null
    }

    private fun isBluetoothEnabled(): Boolean = bluetoothAdapter.isEnabled

    private suspend fun tryAutoReconnect() {
        if (!started.get() || stopping.get()) return
        val address = pairingStateRepository.getPairedDeviceAddress()
        if (address != null) {
            try {
                val device = bluetoothAdapter.getRemoteDevice(address)
                _connectionPhase.value = ConnectionPhase.RECONNECTING
                val ok = hidDevice?.connect(device) ?: false
                if (!ok) {
                    enterDiscoverable()
                }
            } catch (_: IllegalArgumentException) {
                enterDiscoverable()
            }
        } else {
            enterDiscoverable()
        }
    }

    private fun getRealDeviceName(): String {
        return android.provider.Settings.Global.getString(
            context.contentResolver,
            android.provider.Settings.Global.DEVICE_NAME
        ) ?: bluetoothAdapter.name ?: Build.MODEL
    }

    private fun enterDiscoverable() {
        _connectionPhase.value = ConnectionPhase.DISCOVERABLE
    }

    private companion object {
        /** How long to wait for the HID_DEVICE profile proxy (onServiceConnected). */
        private const val PROXY_TIMEOUT_MS = 8000L

        /** How long to wait for the register callback before forcing a recovery cycle. */
        private const val REGISTER_TIMEOUT_MS = 8000L

        /** How long to wait for the unregister callback before trying registerApp() anyway. */
        private const val UNREGISTER_TIMEOUT_MS = 1000L

        /** Delay between registration retry cycles. */
        private const val REGISTER_RETRY_DELAY_MS = 1500L

        /** Maximum registration attempts before giving up and showing an error. */
        private const val MAX_REGISTER_ATTEMPTS = 5

        /** Keep the diagnostic trace bounded; users copy the final status line by hand. */
        private const val MAX_TRACE_STEPS = 40

        private fun b(v: Int) = v.toByte()

        /** Gamepad Report ID inside a combo descriptor (keyboard/mouse present). */
        private const val GAMEPAD_REPORT_ID_COMBO = 19

        /** Report ID of the mouse's Resolution Multiplier Feature report. Must be its own
         *  report ID, separate from the mouse input (Report ID 18), per Microsoft's
         *  "Enhanced Wheel Support in Windows" sample descriptor. */
        private const val MULTIPLIER_REPORT_ID = 20

        /** Gamepad Report ID of a gamepad-only descriptor, matching the legacy 3.0.2 layout. */
        private const val GAMEPAD_REPORT_ID_ONLY = 1

        /** Combo device (Keyboard + Mouse + Windows Gamepad 11-byte) HID descriptor. */
        private val COMBO_WIN_HID_DESCRIPTOR = byteArrayOf(
            // KEYBOARD — Report ID 17
            b(0x05), b(0x01),          // Usage Page (Generic Desktop)
            b(0x09), b(0x06),          // Usage (Keyboard)
            b(0xA1), b(0x01),          // Collection (Application)
            b(0x85), b(0x11),          //   Report ID (17)
            // Modifier bytes
            b(0x05), b(0x07),          //   Usage Page (Kbrd/Keypad)
            b(0x19), b(0xE0),          //   Usage Minimum (0xE0)
            b(0x29), b(0xE7),          //   Usage Maximum (0xE7)
            b(0x15), b(0x00),          //   Logical Minimum (0)
            b(0x25), b(0x01),          //   Logical Maximum (1)
            b(0x75), b(0x01),          //   Report Size (1)
            b(0x95), b(0x08),          //   Report Count (8)
            b(0x81), b(0x02),          //   Input (Data,Var,Abs)
            // LEDs
            b(0x95), b(0x05),          //   Report Count (5)
            b(0x05), b(0x08),          //   Usage Page (LEDs)
            b(0x19), b(0x01),          //   Usage Minimum (Num Lock)
            b(0x29), b(0x05),          //   Usage Maximum (Kana)
            b(0x91), b(0x02),          //   Output (Data,Var,Abs)
            b(0x95), b(0x01),          //   Report Count (1)
            b(0x75), b(0x03),          //   Report Size (3)
            b(0x91), b(0x03),          //   Output (Const)
            // Keys (6 bytes)
            b(0x95), b(0x06),          //   Report Count (6)
            b(0x75), b(0x08),          //   Report Size (8)
            b(0x15), b(0x00),          //   Logical Minimum (0)
            b(0x25), b(0x65),          //   Logical Maximum (101)
            b(0x05), b(0x07),          //   Usage Page (Kbrd/Keypad)
            b(0x19), b(0x00),          //   Usage Minimum (0x00)
            b(0x29), b(0x65),          //   Usage Maximum (0x65)
            b(0x81), b(0x00),          //   Input (Data,Array)
            b(0xC0),                     // End Collection

            // MOUSE — Report ID 18 (input) / Report ID 20 (Resolution Multiplier feature).
            // Layout ported from GKMD's USB HID mouse descriptor
            // (StaticProfileRegistry.MouseUsbReportDescriptor): 8 buttons, 16-bit X/Y,
            // 16-bit wheel / AC Pan, 120-count multiplier. Per Microsoft's "Enhanced
            // Wheel Support" spec the Resolution Multiplier Feature MUST live in its own
            // report ID (their sample uses input 0x01 / feature 0x02), otherwise Windows
            // never enables high-resolution scrolling — which is why the previous
            // same-ID 8-count/8-bit shape moved in coarse detents.
            b(0x05), b(0x01),          // Usage Page (Generic Desktop)
            b(0x09), b(0x02),          // Usage (Mouse)
            b(0xA1), b(0x01),          // Collection (Application)
            b(0x05), b(0x01),          //   Usage Page (Generic Desktop)
            b(0x09), b(0x02),          //   Usage (Mouse)
            b(0xA1), b(0x02),          //   Collection (Logical)
            b(0x85), b(0x12),          //     Report ID (18)
            b(0x09), b(0x01),          //     Usage (Pointer)
            b(0xA1), b(0x00),          //     Collection (Physical)
            // Buttons (8) = 1 byte
            b(0x05), b(0x09),          //     Usage Page (Button)
            b(0x19), b(0x01),          //     Usage Minimum (Button 1)
            b(0x29), b(0x08),          //     Usage Maximum (Button 8)
            b(0x95), b(0x08),          //     Report Count (8)
            b(0x75), b(0x01),          //     Report Size (1)
            b(0x25), b(0x01),          //     Logical Maximum (1)
            b(0x81), b(0x02),          //     Input (Data,Var,Abs)
            // X, Y (16-bit)
            b(0x05), b(0x01),          //     Usage Page (Generic Desktop)
            b(0x09), b(0x30),          //     Usage (X)
            b(0x09), b(0x31),          //     Usage (Y)
            b(0x95), b(0x02),          //     Report Count (2)
            b(0x75), b(0x10),          //     Report Size (16)
            b(0x16), b(0x00), b(0x80), //     Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F), //     Logical Maximum (32767)
            b(0x81), b(0x06),          //     Input (Data,Var,Rel)
            b(0xA1), b(0x02),          //     Collection (Logical) — Vertical wheel
            b(0x85), b(0x14),          //       Report ID (20) — Resolution Multiplier feature
            b(0x09), b(0x48),          //       Usage (Resolution Multiplier)
            b(0x95), b(0x01),          //       Report Count (1)
            b(0x75), b(0x02),          //       Report Size (2)
            b(0x15), b(0x00),          //       Logical Minimum (0)
            b(0x25), b(0x01),          //       Logical Maximum (1)
            b(0x35), b(0x01),          //       Physical Minimum (1)
            b(0x45), b(0x78),          //       Physical Maximum (120)
            b(0xB1), b(0x02),          //       Feature (Data,Var,Abs)
            b(0x85), b(0x12),          //       Report ID (18) — back to the mouse input
            b(0x09), b(0x38),          //       Usage (Wheel)
            b(0x35), b(0x00),          //       Physical Minimum (0)
            b(0x45), b(0x00),          //       Physical Maximum (0)
            b(0x16), b(0x00), b(0x80), //       Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F), //       Logical Maximum (32767)
            b(0x75), b(0x10),          //       Report Size (16)
            b(0x81), b(0x06),          //       Input (Data,Var,Rel)
            b(0xC0),                     //     End Collection
            b(0xA1), b(0x02),          //     Collection (Logical) — Horizontal wheel
            b(0x85), b(0x14),          //       Report ID (20) — Resolution Multiplier feature
            b(0x09), b(0x48),          //       Usage (Resolution Multiplier)
            b(0x75), b(0x02),          //       Report Size (2)
            b(0x15), b(0x00),          //       Logical Minimum (0)
            b(0x25), b(0x01),          //       Logical Maximum (1)
            b(0x35), b(0x01),          //       Physical Minimum (1)
            b(0x45), b(0x78),          //       Physical Maximum (120)
            b(0xB1), b(0x02),          //       Feature (Data,Var,Abs)
            b(0x35), b(0x00),          //       Physical Minimum (0)
            b(0x45), b(0x00),          //       Physical Maximum (0)
            b(0x75), b(0x04),          //       Report Size (4)
            b(0xB1), b(0x03),          //       Feature (Const,Var,Abs)
            b(0x85), b(0x12),          //       Report ID (18) — back to the mouse input
            b(0x05), b(0x0C),          //       Usage Page (Consumer Devices)
            b(0x16), b(0x00), b(0x80), //       Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F), //       Logical Maximum (32767)
            b(0x75), b(0x10),          //       Report Size (16)
            b(0x0A), b(0x38), b(0x02), //       Usage (AC Pan)
            b(0x81), b(0x06),          //       Input (Data,Var,Rel)
            b(0xC0),                     //     End Collection
            b(0xC0),                     //   End Collection (Physical)
            b(0xC0),                     //   End Collection (Logical)
            b(0xC0),                     // End Collection

            // GAMEPAD — Report ID 19 — using Windows 11-byte layout
            // (18 buttons + 6 padding + 4 x 16-bit axes)
            b(0x05), b(0x01),       // Usage Page (Generic Desktop)
            b(0x09), b(0x05),       // Usage (Game Pad)
            b(0xA1), b(0x01),       // Collection (Application)
            b(0x85), b(0x13),       //   Report ID (19)

            // Buttons (18 buttons + 6 padding = 24 bits / 3 bytes)
            b(0x05), b(0x09),       //   Usage Page (Button)
            b(0x19), b(0x01),       //   Usage Minimum (1)
            b(0x29), b(0x12),       //   Usage Maximum (18)
            b(0x15), b(0x00),       //   Logical Minimum (0)
            b(0x25), b(0x01),       //   Logical Maximum (1)
            b(0x75), b(0x01),       //   Report Size (1)
            b(0x95), b(0x12),       //   Report Count (18)
            b(0x81), b(0x02),       //   Input (Data,Var,Abs)

            b(0x75), b(0x01),       //   Report Size (1)
            b(0x95), b(0x06),       //   Report Count (6)
            b(0x81), b(0x01),       //   Input (Const)

            // Axes (LX, LY, RX, RY - 4 x 16-bit = 8 bytes)
            b(0x05), b(0x01),       //   Usage Page (Generic Desktop)
            b(0x09), b(0x30),       //   Usage (X)  → LX
            b(0x09), b(0x31),       //   Usage (Y)  → LY
            b(0x09), b(0x32),       //   Usage (Z)  → RX
            b(0x09), b(0x33),       //   Usage (Ry) → RY
            b(0x16), b(0x00), b(0x80),  // Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F),  // Logical Maximum (32767)
            b(0x75), b(0x10),       //   Report Size (16)
            b(0x95), b(0x04),       //   Report Count (4)
            b(0x81), b(0x02),       //   Input (Data,Var,Abs)

            b(0xC0),                // End Collection
        )

        /** Combo device (Keyboard + Mouse + Android Gamepad 9-byte) descriptor. */
        private val COMBO_ANDROID_HID_DESCRIPTOR = byteArrayOf(
            // KEYBOARD — Report ID 17
            b(0x05), b(0x01),          // Usage Page (Generic Desktop)
            b(0x09), b(0x06),          // Usage (Keyboard)
            b(0xA1), b(0x01),          // Collection (Application)
            b(0x85), b(0x11),          //   Report ID (17)
            // Modifier bytes
            b(0x05), b(0x07),          //   Usage Page (Kbrd/Keypad)
            b(0x19), b(0xE0),          //   Usage Minimum (0xE0)
            b(0x29), b(0xE7),          //   Usage Maximum (0xE7)
            b(0x15), b(0x00),          //   Logical Minimum (0)
            b(0x25), b(0x01),          //   Logical Maximum (1)
            b(0x75), b(0x01),          //   Report Size (1)
            b(0x95), b(0x08),          //   Report Count (8)
            b(0x81), b(0x02),          //   Input (Data,Var,Abs)
            // LEDs
            b(0x95), b(0x05),          //   Report Count (5)
            b(0x05), b(0x08),          //   Usage Page (LEDs)
            b(0x19), b(0x01),          //   Usage Minimum (Num Lock)
            b(0x29), b(0x05),          //   Usage Maximum (Kana)
            b(0x91), b(0x02),          //   Output (Data,Var,Abs)
            b(0x95), b(0x01),          //   Report Count (1)
            b(0x75), b(0x03),          //   Report Size (3)
            b(0x91), b(0x03),          //   Output (Const)
            // Keys (6 bytes)
            b(0x95), b(0x06),          //   Report Count (6)
            b(0x75), b(0x08),          //   Report Size (8)
            b(0x15), b(0x00),          //   Logical Minimum (0)
            b(0x25), b(0x65),          //   Logical Maximum (101)
            b(0x05), b(0x07),          //   Usage Page (Kbrd/Keypad)
            b(0x19), b(0x00),          //   Usage Minimum (0x00)
            b(0x29), b(0x65),          //   Usage Maximum (0x65)
            b(0x81), b(0x00),          //   Input (Data,Array)
            b(0xC0),                     // End Collection

            // MOUSE — Report ID 18 (input) / Report ID 20 (Resolution Multiplier feature).
            // Layout ported from GKMD's USB HID mouse descriptor
            // (StaticProfileRegistry.MouseUsbReportDescriptor): 8 buttons, 16-bit X/Y,
            // 16-bit wheel / AC Pan, 120-count multiplier. Per Microsoft's "Enhanced
            // Wheel Support" spec the Resolution Multiplier Feature MUST live in its own
            // report ID (their sample uses input 0x01 / feature 0x02), otherwise Windows
            // never enables high-resolution scrolling — which is why the previous
            // same-ID 8-count/8-bit shape moved in coarse detents.
            b(0x05), b(0x01),          // Usage Page (Generic Desktop)
            b(0x09), b(0x02),          // Usage (Mouse)
            b(0xA1), b(0x01),          // Collection (Application)
            b(0x05), b(0x01),          //   Usage Page (Generic Desktop)
            b(0x09), b(0x02),          //   Usage (Mouse)
            b(0xA1), b(0x02),          //   Collection (Logical)
            b(0x85), b(0x12),          //     Report ID (18)
            b(0x09), b(0x01),          //     Usage (Pointer)
            b(0xA1), b(0x00),          //     Collection (Physical)
            // Buttons (8) = 1 byte
            b(0x05), b(0x09),          //     Usage Page (Button)
            b(0x19), b(0x01),          //     Usage Minimum (Button 1)
            b(0x29), b(0x08),          //     Usage Maximum (Button 8)
            b(0x95), b(0x08),          //     Report Count (8)
            b(0x75), b(0x01),          //     Report Size (1)
            b(0x25), b(0x01),          //     Logical Maximum (1)
            b(0x81), b(0x02),          //     Input (Data,Var,Abs)
            // X, Y (16-bit)
            b(0x05), b(0x01),          //     Usage Page (Generic Desktop)
            b(0x09), b(0x30),          //     Usage (X)
            b(0x09), b(0x31),          //     Usage (Y)
            b(0x95), b(0x02),          //     Report Count (2)
            b(0x75), b(0x10),          //     Report Size (16)
            b(0x16), b(0x00), b(0x80), //     Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F), //     Logical Maximum (32767)
            b(0x81), b(0x06),          //     Input (Data,Var,Rel)
            b(0xA1), b(0x02),          //     Collection (Logical) — Vertical wheel
            b(0x85), b(0x14),          //       Report ID (20) — Resolution Multiplier feature
            b(0x09), b(0x48),          //       Usage (Resolution Multiplier)
            b(0x95), b(0x01),          //       Report Count (1)
            b(0x75), b(0x02),          //       Report Size (2)
            b(0x15), b(0x00),          //       Logical Minimum (0)
            b(0x25), b(0x01),          //       Logical Maximum (1)
            b(0x35), b(0x01),          //       Physical Minimum (1)
            b(0x45), b(0x78),          //       Physical Maximum (120)
            b(0xB1), b(0x02),          //       Feature (Data,Var,Abs)
            b(0x85), b(0x12),          //       Report ID (18) — back to the mouse input
            b(0x09), b(0x38),          //       Usage (Wheel)
            b(0x35), b(0x00),          //       Physical Minimum (0)
            b(0x45), b(0x00),          //       Physical Maximum (0)
            b(0x16), b(0x00), b(0x80), //       Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F), //       Logical Maximum (32767)
            b(0x75), b(0x10),          //       Report Size (16)
            b(0x81), b(0x06),          //       Input (Data,Var,Rel)
            b(0xC0),                     //     End Collection
            b(0xA1), b(0x02),          //     Collection (Logical) — Horizontal wheel
            b(0x85), b(0x14),          //       Report ID (20) — Resolution Multiplier feature
            b(0x09), b(0x48),          //       Usage (Resolution Multiplier)
            b(0x75), b(0x02),          //       Report Size (2)
            b(0x15), b(0x00),          //       Logical Minimum (0)
            b(0x25), b(0x01),          //       Logical Maximum (1)
            b(0x35), b(0x01),          //       Physical Minimum (1)
            b(0x45), b(0x78),          //       Physical Maximum (120)
            b(0xB1), b(0x02),          //       Feature (Data,Var,Abs)
            b(0x35), b(0x00),          //       Physical Minimum (0)
            b(0x45), b(0x00),          //       Physical Maximum (0)
            b(0x75), b(0x04),          //       Report Size (4)
            b(0xB1), b(0x03),          //       Feature (Const,Var,Abs)
            b(0x85), b(0x12),          //       Report ID (18) — back to the mouse input
            b(0x05), b(0x0C),          //       Usage Page (Consumer Devices)
            b(0x16), b(0x00), b(0x80), //       Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F), //       Logical Maximum (32767)
            b(0x75), b(0x10),          //       Report Size (16)
            b(0x0A), b(0x38), b(0x02), //       Usage (AC Pan)
            b(0x81), b(0x06),          //       Input (Data,Var,Rel)
            b(0xC0),                     //     End Collection
            b(0xC0),                     //   End Collection (Physical)
            b(0xC0),                     //   End Collection (Logical)
            b(0xC0),                     // End Collection

            // GAMEPAD — Report ID 19 — 9-byte Android layout
            b(0x05), b(0x01),             // Usage Page (Generic Desktop)
            b(0x09), b(0x05),             // Usage (Game Pad)
            b(0xA1), b(0x01),             // Collection (Application)
            b(0x85), b(0x13),             //   Report ID (19)

            // Buttons (2 bytes — 16 buttons)
            b(0x05), b(0x09),             //   Usage Page (Button)
            b(0x19), b(0x01),             //   Usage Minimum (1)
            b(0x29), b(0x10),             //   Usage Maximum (16)
            b(0x15), b(0x00),             //   Logical Minimum (0)
            b(0x25), b(0x01),             //   Logical Maximum (1)
            b(0x95), b(0x10),             //   Report Count (16)
            b(0x75), b(0x01),             //   Report Size (1)
            b(0x81), b(0x02),             //   Input (Data,Var,Abs)

            // LX, LY (bytes 2-3)
            b(0x05), b(0x01),             //   Usage Page (Generic Desktop)
            b(0x09), b(0x30),             //   Usage (X)
            b(0x09), b(0x31),             //   Usage (Y)
            b(0x15), b(0x81),             //   Logical Minimum (-127)
            b(0x25), b(0x7F),             //   Logical Maximum (127)
            b(0x75), b(0x08),             //   Report Size (8)
            b(0x95), b(0x02),             //   Report Count (2)
            b(0x81), b(0x02),             //   Input (Data,Var,Abs)

            // Hat switch (byte 4)
            b(0x05), b(0x01),             //   Usage Page (Generic Desktop)
            b(0x09), b(0x39),             //   Usage (Hat switch)
            b(0x15), b(0x01),             //   Logical Minimum (1)
            b(0x25), b(0x08),             //   Logical Maximum (8)
            b(0x55), b(0x00),             //   Unit Exponent (0)
            b(0x46), b(0x3B), b(0x01),    //   Physical Maximum (315)
            b(0x65), b(0x14),             //   Unit (System: English Rotation, Length: Centimeter)
            b(0x75), b(0x04),             //   Report Size (4)
            b(0x95), b(0x01),             //   Report Count (1)
            b(0x81), b(0x42),             //   Input (Data,Var,Abs,Null State)
            b(0x75), b(0x04),             //   Report Size (4)
            b(0x95), b(0x01),             //   Report Count (1)
            b(0x81), b(0x03),             //   Input (Const,Var,Abs)

            // Right stick Z, Rz — bytes 5-6 (Android)
            b(0x05), b(0x01),             //   Usage Page (Generic Desktop)
            b(0x09), b(0x32),             //   Usage (Z)
            b(0x09), b(0x35),             //   Usage (Rz)
            b(0x15), b(0x81),             //   Logical Minimum (-127)
            b(0x25), b(0x7F),             //   Logical Maximum (127)
            b(0x75), b(0x08),             //   Report Size (8)
            b(0x95), b(0x02),             //   Report Count (2)
            b(0x81), b(0x02),             //   Input (Data,Var,Abs)

            // Brake, Accelerator — bytes 7-8
            b(0x05), b(0x02),             //   Usage Page (Sim Ctrls)
            b(0x09), b(0xC4),             //   Usage (Brake)
            b(0x09), b(0xC5),             //   Usage (Accelerator)
            b(0x15), b(0x00),             //   Logical Minimum (0)
            b(0x25), b(0xFF),             //   Logical Maximum (255)
            b(0x75), b(0x08),             //   Report Size (8)
            b(0x95), b(0x02),             //   Report Count (2)
            b(0x81), b(0x02),             //   Input (Data,Var,Abs)

            b(0xC0),                      // End Collection
        )

        /** Combo device (Keyboard + Mouse + Linux Gamepad 9-byte) descriptor. */
        private val COMBO_LINUX_HID_DESCRIPTOR = byteArrayOf(
            // KEYBOARD — Report ID 17
            b(0x05), b(0x01),          // Usage Page (Generic Desktop)
            b(0x09), b(0x06),          // Usage (Keyboard)
            b(0xA1), b(0x01),          // Collection (Application)
            b(0x85), b(0x11),          //   Report ID (17)
            // Modifier bytes
            b(0x05), b(0x07),          //   Usage Page (Kbrd/Keypad)
            b(0x19), b(0xE0),          //   Usage Minimum (0xE0)
            b(0x29), b(0xE7),          //   Usage Maximum (0xE7)
            b(0x15), b(0x00),          //   Logical Minimum (0)
            b(0x25), b(0x01),          //   Logical Maximum (1)
            b(0x75), b(0x01),          //   Report Size (1)
            b(0x95), b(0x08),          //   Report Count (8)
            b(0x81), b(0x02),          //   Input (Data,Var,Abs)
            // LEDs
            b(0x95), b(0x05),          //   Report Count (5)
            b(0x05), b(0x08),          //   Usage Page (LEDs)
            b(0x19), b(0x01),          //   Usage Minimum (Num Lock)
            b(0x29), b(0x05),          //   Usage Maximum (Kana)
            b(0x91), b(0x02),          //   Output (Data,Var,Abs)
            b(0x95), b(0x01),          //   Report Count (1)
            b(0x75), b(0x03),          //   Report Size (3)
            b(0x91), b(0x03),          //   Output (Const)
            // Keys (6 bytes)
            b(0x95), b(0x06),          //   Report Count (6)
            b(0x75), b(0x08),          //   Report Size (8)
            b(0x15), b(0x00),          //   Logical Minimum (0)
            b(0x25), b(0x65),          //   Logical Maximum (101)
            b(0x05), b(0x07),          //   Usage Page (Kbrd/Keypad)
            b(0x19), b(0x00),          //   Usage Minimum (0x00)
            b(0x29), b(0x65),          //   Usage Maximum (0x65)
            b(0x81), b(0x00),          //   Input (Data,Array)
            b(0xC0),                     // End Collection

            // MOUSE — Report ID 18 (input) / Report ID 20 (Resolution Multiplier feature).
            // Layout ported from GKMD's USB HID mouse descriptor
            // (StaticProfileRegistry.MouseUsbReportDescriptor): 8 buttons, 16-bit X/Y,
            // 16-bit wheel / AC Pan, 120-count multiplier. Per Microsoft's "Enhanced
            // Wheel Support" spec the Resolution Multiplier Feature MUST live in its own
            // report ID (their sample uses input 0x01 / feature 0x02), otherwise Windows
            // never enables high-resolution scrolling — which is why the previous
            // same-ID 8-count/8-bit shape moved in coarse detents.
            b(0x05), b(0x01),          // Usage Page (Generic Desktop)
            b(0x09), b(0x02),          // Usage (Mouse)
            b(0xA1), b(0x01),          // Collection (Application)
            b(0x05), b(0x01),          //   Usage Page (Generic Desktop)
            b(0x09), b(0x02),          //   Usage (Mouse)
            b(0xA1), b(0x02),          //   Collection (Logical)
            b(0x85), b(0x12),          //     Report ID (18)
            b(0x09), b(0x01),          //     Usage (Pointer)
            b(0xA1), b(0x00),          //     Collection (Physical)
            // Buttons (8) = 1 byte
            b(0x05), b(0x09),          //     Usage Page (Button)
            b(0x19), b(0x01),          //     Usage Minimum (Button 1)
            b(0x29), b(0x08),          //     Usage Maximum (Button 8)
            b(0x95), b(0x08),          //     Report Count (8)
            b(0x75), b(0x01),          //     Report Size (1)
            b(0x25), b(0x01),          //     Logical Maximum (1)
            b(0x81), b(0x02),          //     Input (Data,Var,Abs)
            // X, Y (16-bit)
            b(0x05), b(0x01),          //     Usage Page (Generic Desktop)
            b(0x09), b(0x30),          //     Usage (X)
            b(0x09), b(0x31),          //     Usage (Y)
            b(0x95), b(0x02),          //     Report Count (2)
            b(0x75), b(0x10),          //     Report Size (16)
            b(0x16), b(0x00), b(0x80), //     Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F), //     Logical Maximum (32767)
            b(0x81), b(0x06),          //     Input (Data,Var,Rel)
            b(0xA1), b(0x02),          //     Collection (Logical) — Vertical wheel
            b(0x85), b(0x14),          //       Report ID (20) — Resolution Multiplier feature
            b(0x09), b(0x48),          //       Usage (Resolution Multiplier)
            b(0x95), b(0x01),          //       Report Count (1)
            b(0x75), b(0x02),          //       Report Size (2)
            b(0x15), b(0x00),          //       Logical Minimum (0)
            b(0x25), b(0x01),          //       Logical Maximum (1)
            b(0x35), b(0x01),          //       Physical Minimum (1)
            b(0x45), b(0x78),          //       Physical Maximum (120)
            b(0xB1), b(0x02),          //       Feature (Data,Var,Abs)
            b(0x85), b(0x12),          //       Report ID (18) — back to the mouse input
            b(0x09), b(0x38),          //       Usage (Wheel)
            b(0x35), b(0x00),          //       Physical Minimum (0)
            b(0x45), b(0x00),          //       Physical Maximum (0)
            b(0x16), b(0x00), b(0x80), //       Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F), //       Logical Maximum (32767)
            b(0x75), b(0x10),          //       Report Size (16)
            b(0x81), b(0x06),          //       Input (Data,Var,Rel)
            b(0xC0),                     //     End Collection
            b(0xA1), b(0x02),          //     Collection (Logical) — Horizontal wheel
            b(0x85), b(0x14),          //       Report ID (20) — Resolution Multiplier feature
            b(0x09), b(0x48),          //       Usage (Resolution Multiplier)
            b(0x75), b(0x02),          //       Report Size (2)
            b(0x15), b(0x00),          //       Logical Minimum (0)
            b(0x25), b(0x01),          //       Logical Maximum (1)
            b(0x35), b(0x01),          //       Physical Minimum (1)
            b(0x45), b(0x78),          //       Physical Maximum (120)
            b(0xB1), b(0x02),          //       Feature (Data,Var,Abs)
            b(0x35), b(0x00),          //       Physical Minimum (0)
            b(0x45), b(0x00),          //       Physical Maximum (0)
            b(0x75), b(0x04),          //       Report Size (4)
            b(0xB1), b(0x03),          //       Feature (Const,Var,Abs)
            b(0x85), b(0x12),          //       Report ID (18) — back to the mouse input
            b(0x05), b(0x0C),          //       Usage Page (Consumer Devices)
            b(0x16), b(0x00), b(0x80), //       Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F), //       Logical Maximum (32767)
            b(0x75), b(0x10),          //       Report Size (16)
            b(0x0A), b(0x38), b(0x02), //       Usage (AC Pan)
            b(0x81), b(0x06),          //       Input (Data,Var,Rel)
            b(0xC0),                     //     End Collection
            b(0xC0),                     //   End Collection (Physical)
            b(0xC0),                     //   End Collection (Logical)
            b(0xC0),                     // End Collection

            // GAMEPAD — Report ID 19 — 9-byte Linux layout
            b(0x05), b(0x01),             // Usage Page (Generic Desktop)
            b(0x09), b(0x05),             // Usage (Game Pad)
            b(0xA1), b(0x01),             // Collection (Application)
            b(0x85), b(0x13),             //   Report ID (19)

            // Buttons (2 bytes — 16 buttons)
            b(0x05), b(0x09),             //   Usage Page (Button)
            b(0x19), b(0x01),             //   Usage Minimum (1)
            b(0x29), b(0x10),             //   Usage Maximum (16)
            b(0x15), b(0x00),             //   Logical Minimum (0)
            b(0x25), b(0x01),             //   Logical Maximum (1)
            b(0x95), b(0x10),             //   Report Count (16)
            b(0x75), b(0x01),             //   Report Size (1)
            b(0x81), b(0x02),             //   Input (Data,Var,Abs)

            // LX, LY (bytes 2-3)
            b(0x05), b(0x01),             //   Usage Page (Generic Desktop)
            b(0x09), b(0x30),             //   Usage (X)
            b(0x09), b(0x31),             //   Usage (Y)
            b(0x15), b(0x81),             //   Logical Minimum (-127)
            b(0x25), b(0x7F),             //   Logical Maximum (127)
            b(0x75), b(0x08),             //   Report Size (8)
            b(0x95), b(0x02),             //   Report Count (2)
            b(0x81), b(0x02),             //   Input (Data,Var,Abs)

            // Hat switch (byte 4)
            b(0x05), b(0x01),             //   Usage Page (Generic Desktop)
            b(0x09), b(0x39),             //   Usage (Hat switch)
            b(0x15), b(0x01),             //   Logical Minimum (1)
            b(0x25), b(0x08),             //   Logical Maximum (8)
            b(0x55), b(0x00),             //   Unit Exponent (0)
            b(0x46), b(0x3B), b(0x01),    //   Physical Maximum (315)
            b(0x65), b(0x14),             //   Unit (System: English Rotation, Length: Centimeter)
            b(0x75), b(0x04),             //   Report Size (4)
            b(0x95), b(0x01),             //   Report Count (1)
            b(0x81), b(0x42),             //   Input (Data,Var,Abs,Null State)
            b(0x75), b(0x04),             //   Report Size (4)
            b(0x95), b(0x01),             //   Report Count (1)
            b(0x81), b(0x03),             //   Input (Const,Var,Abs)

            // Right stick Rx, Ry — bytes 5-6 (Linux)
            b(0x05), b(0x01),             //   Usage Page (Generic Desktop)
            b(0x09), b(0x33),             //   Usage (Rx)
            b(0x09), b(0x34),             //   Usage (Ry)
            b(0x15), b(0x81),             //   Logical Minimum (-127)
            b(0x25), b(0x7F),             //   Logical Maximum (127)
            b(0x75), b(0x08),             //   Report Size (8)
            b(0x95), b(0x02),             //   Report Count (2)
            b(0x81), b(0x02),             //   Input (Data,Var,Abs)

            // Brake, Accelerator — bytes 7-8
            b(0x05), b(0x02),             //   Usage Page (Sim Ctrls)
            b(0x09), b(0xC4),             //   Usage (Brake)
            b(0x09), b(0xC5),             //   Usage (Accelerator)
            b(0x15), b(0x00),             //   Logical Minimum (0)
            b(0x25), b(0xFF),             //   Logical Maximum (255)
            b(0x75), b(0x08),             //   Report Size (8)
            b(0x95), b(0x02),             //   Report Count (2)
            b(0x81), b(0x02),             //   Input (Data,Var,Abs)

            b(0xC0),                      // End Collection
        )

        /** Keyboard + Mouse only descriptor (no gamepad). Report IDs 17 / 18. */
        private val KEYBOARD_MOUSE_HID_DESCRIPTOR = byteArrayOf(
            // KEYBOARD — Report ID 17
            b(0x05), b(0x01),          // Usage Page (Generic Desktop)
            b(0x09), b(0x06),          // Usage (Keyboard)
            b(0xA1), b(0x01),          // Collection (Application)
            b(0x85), b(0x11),          //   Report ID (17)
            // Modifier bytes
            b(0x05), b(0x07),          //   Usage Page (Kbrd/Keypad)
            b(0x19), b(0xE0),          //   Usage Minimum (0xE0)
            b(0x29), b(0xE7),          //   Usage Maximum (0xE7)
            b(0x15), b(0x00),          //   Logical Minimum (0)
            b(0x25), b(0x01),          //   Logical Maximum (1)
            b(0x75), b(0x01),          //   Report Size (1)
            b(0x95), b(0x08),          //   Report Count (8)
            b(0x81), b(0x02),          //   Input (Data,Var,Abs)
            // LEDs
            b(0x95), b(0x05),          //   Report Count (5)
            b(0x05), b(0x08),          //   Usage Page (LEDs)
            b(0x19), b(0x01),          //   Usage Minimum (Num Lock)
            b(0x29), b(0x05),          //   Usage Maximum (Kana)
            b(0x91), b(0x02),          //   Output (Data,Var,Abs)
            b(0x95), b(0x01),          //   Report Count (1)
            b(0x75), b(0x03),          //   Report Size (3)
            b(0x91), b(0x03),          //   Output (Const)
            // Keys (6 bytes)
            b(0x95), b(0x06),          //   Report Count (6)
            b(0x75), b(0x08),          //   Report Size (8)
            b(0x15), b(0x00),          //   Logical Minimum (0)
            b(0x25), b(0x65),          //   Logical Maximum (101)
            b(0x05), b(0x07),          //   Usage Page (Kbrd/Keypad)
            b(0x19), b(0x00),          //   Usage Minimum (0x00)
            b(0x29), b(0x65),          //   Usage Maximum (0x65)
            b(0x81), b(0x00),          //   Input (Data,Array)
            b(0xC0),                     // End Collection

            // MOUSE — Report ID 18 (input) / Report ID 20 (Resolution Multiplier feature).
            // Layout ported from GKMD's USB HID mouse descriptor
            // (StaticProfileRegistry.MouseUsbReportDescriptor): 8 buttons, 16-bit X/Y,
            // 16-bit wheel / AC Pan, 120-count multiplier. Per Microsoft's "Enhanced
            // Wheel Support" spec the Resolution Multiplier Feature MUST live in its own
            // report ID (their sample uses input 0x01 / feature 0x02), otherwise Windows
            // never enables high-resolution scrolling — which is why the previous
            // same-ID 8-count/8-bit shape moved in coarse detents.
            b(0x05), b(0x01),          // Usage Page (Generic Desktop)
            b(0x09), b(0x02),          // Usage (Mouse)
            b(0xA1), b(0x01),          // Collection (Application)
            b(0x05), b(0x01),          //   Usage Page (Generic Desktop)
            b(0x09), b(0x02),          //   Usage (Mouse)
            b(0xA1), b(0x02),          //   Collection (Logical)
            b(0x85), b(0x12),          //     Report ID (18)
            b(0x09), b(0x01),          //     Usage (Pointer)
            b(0xA1), b(0x00),          //     Collection (Physical)
            // Buttons (8) = 1 byte
            b(0x05), b(0x09),          //     Usage Page (Button)
            b(0x19), b(0x01),          //     Usage Minimum (Button 1)
            b(0x29), b(0x08),          //     Usage Maximum (Button 8)
            b(0x95), b(0x08),          //     Report Count (8)
            b(0x75), b(0x01),          //     Report Size (1)
            b(0x25), b(0x01),          //     Logical Maximum (1)
            b(0x81), b(0x02),          //     Input (Data,Var,Abs)
            // X, Y (16-bit)
            b(0x05), b(0x01),          //     Usage Page (Generic Desktop)
            b(0x09), b(0x30),          //     Usage (X)
            b(0x09), b(0x31),          //     Usage (Y)
            b(0x95), b(0x02),          //     Report Count (2)
            b(0x75), b(0x10),          //     Report Size (16)
            b(0x16), b(0x00), b(0x80), //     Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F), //     Logical Maximum (32767)
            b(0x81), b(0x06),          //     Input (Data,Var,Rel)
            b(0xA1), b(0x02),          //     Collection (Logical) — Vertical wheel
            b(0x85), b(0x14),          //       Report ID (20) — Resolution Multiplier feature
            b(0x09), b(0x48),          //       Usage (Resolution Multiplier)
            b(0x95), b(0x01),          //       Report Count (1)
            b(0x75), b(0x02),          //       Report Size (2)
            b(0x15), b(0x00),          //       Logical Minimum (0)
            b(0x25), b(0x01),          //       Logical Maximum (1)
            b(0x35), b(0x01),          //       Physical Minimum (1)
            b(0x45), b(0x78),          //       Physical Maximum (120)
            b(0xB1), b(0x02),          //       Feature (Data,Var,Abs)
            b(0x85), b(0x12),          //       Report ID (18) — back to the mouse input
            b(0x09), b(0x38),          //       Usage (Wheel)
            b(0x35), b(0x00),          //       Physical Minimum (0)
            b(0x45), b(0x00),          //       Physical Maximum (0)
            b(0x16), b(0x00), b(0x80), //       Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F), //       Logical Maximum (32767)
            b(0x75), b(0x10),          //       Report Size (16)
            b(0x81), b(0x06),          //       Input (Data,Var,Rel)
            b(0xC0),                     //     End Collection
            b(0xA1), b(0x02),          //     Collection (Logical) — Horizontal wheel
            b(0x85), b(0x14),          //       Report ID (20) — Resolution Multiplier feature
            b(0x09), b(0x48),          //       Usage (Resolution Multiplier)
            b(0x75), b(0x02),          //       Report Size (2)
            b(0x15), b(0x00),          //       Logical Minimum (0)
            b(0x25), b(0x01),          //       Logical Maximum (1)
            b(0x35), b(0x01),          //       Physical Minimum (1)
            b(0x45), b(0x78),          //       Physical Maximum (120)
            b(0xB1), b(0x02),          //       Feature (Data,Var,Abs)
            b(0x35), b(0x00),          //       Physical Minimum (0)
            b(0x45), b(0x00),          //       Physical Maximum (0)
            b(0x75), b(0x04),          //       Report Size (4)
            b(0xB1), b(0x03),          //       Feature (Const,Var,Abs)
            b(0x85), b(0x12),          //       Report ID (18) — back to the mouse input
            b(0x05), b(0x0C),          //       Usage Page (Consumer Devices)
            b(0x16), b(0x00), b(0x80), //       Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F), //       Logical Maximum (32767)
            b(0x75), b(0x10),          //       Report Size (16)
            b(0x0A), b(0x38), b(0x02), //       Usage (AC Pan)
            b(0x81), b(0x06),          //       Input (Data,Var,Rel)
            b(0xC0),                     //     End Collection
            b(0xC0),                     //   End Collection (Physical)
            b(0xC0),                     //   End Collection (Logical)
            b(0xC0),                     // End Collection
        )

        /** Android Gamepad only descriptor (no keyboard/mouse). Report ID 1, 9-byte layout. */
        private val ANDROID_GAMEPAD_ONLY_HID_DESCRIPTOR = byteArrayOf(
            // GAMEPAD — Report ID 1 — 9-byte Android layout
            b(0x05), b(0x01),             // Usage Page (Generic Desktop)
            b(0x09), b(0x05),             // Usage (Game Pad)
            b(0xA1), b(0x01),             // Collection (Application)
            b(0x85), b(0x01),             //   Report ID (1)

            // Buttons (2 bytes — 16 buttons)
            b(0x05), b(0x09),             //   Usage Page (Button)
            b(0x19), b(0x01),             //   Usage Minimum (1)
            b(0x29), b(0x10),             //   Usage Maximum (16)
            b(0x15), b(0x00),             //   Logical Minimum (0)
            b(0x25), b(0x01),             //   Logical Maximum (1)
            b(0x95), b(0x10),             //   Report Count (16)
            b(0x75), b(0x01),             //   Report Size (1)
            b(0x81), b(0x02),             //   Input (Data,Var,Abs)

            // LX, LY (bytes 2-3)
            b(0x05), b(0x01),             //   Usage Page (Generic Desktop)
            b(0x09), b(0x30),             //   Usage (X)
            b(0x09), b(0x31),             //   Usage (Y)
            b(0x15), b(0x81),             //   Logical Minimum (-127)
            b(0x25), b(0x7F),             //   Logical Maximum (127)
            b(0x75), b(0x08),             //   Report Size (8)
            b(0x95), b(0x02),             //   Report Count (2)
            b(0x81), b(0x02),             //   Input (Data,Var,Abs)

            // Hat switch (byte 4)
            b(0x05), b(0x01),             //   Usage Page (Generic Desktop)
            b(0x09), b(0x39),             //   Usage (Hat switch)
            b(0x15), b(0x01),             //   Logical Minimum (1)
            b(0x25), b(0x08),             //   Logical Maximum (8)
            b(0x55), b(0x00),             //   Unit Exponent (0)
            b(0x46), b(0x3B), b(0x01),    //   Physical Maximum (315)
            b(0x65), b(0x14),             //   Unit (System: English Rotation, Length: Centimeter)
            b(0x75), b(0x04),             //   Report Size (4)
            b(0x95), b(0x01),             //   Report Count (1)
            b(0x81), b(0x42),             //   Input (Data,Var,Abs,Null State)
            b(0x75), b(0x04),             //   Report Size (4)
            b(0x95), b(0x01),             //   Report Count (1)
            b(0x81), b(0x03),             //   Input (Const,Var,Abs)

            // Right stick Z, Rz — bytes 5-6 (Android)
            b(0x05), b(0x01),             //   Usage Page (Generic Desktop)
            b(0x09), b(0x32),             //   Usage (Z)
            b(0x09), b(0x35),             //   Usage (Rz)
            b(0x15), b(0x81),             //   Logical Minimum (-127)
            b(0x25), b(0x7F),             //   Logical Maximum (127)
            b(0x75), b(0x08),             //   Report Size (8)
            b(0x95), b(0x02),             //   Report Count (2)
            b(0x81), b(0x02),             //   Input (Data,Var,Abs)

            // Brake, Accelerator — bytes 7-8
            b(0x05), b(0x02),             //   Usage Page (Sim Ctrls)
            b(0x09), b(0xC4),             //   Usage (Brake)
            b(0x09), b(0xC5),             //   Usage (Accelerator)
            b(0x15), b(0x00),             //   Logical Minimum (0)
            b(0x25), b(0xFF),             //   Logical Maximum (255)
            b(0x75), b(0x08),             //   Report Size (8)
            b(0x95), b(0x02),             //   Report Count (2)
            b(0x81), b(0x02),             //   Input (Data,Var,Abs)

            b(0xC0),                      // End Collection
        )

        /** Windows Gamepad only descriptor (no keyboard/mouse). Report ID 1, 11-byte layout. */
        private val WINDOWS_GAMEPAD_ONLY_HID_DESCRIPTOR = byteArrayOf(
            // GAMEPAD — Report ID 1 — using Windows 11-byte layout
            // (18 buttons + 6 padding + 4 x 16-bit axes)
            b(0x05), b(0x01),       // Usage Page (Generic Desktop)
            b(0x09), b(0x05),       // Usage (Game Pad)
            b(0xA1), b(0x01),       // Collection (Application)
            b(0x85), b(0x01),       //   Report ID (1)

            // Buttons (18 buttons + 6 padding = 24 bits / 3 bytes)
            b(0x05), b(0x09),       //   Usage Page (Button)
            b(0x19), b(0x01),       //   Usage Minimum (1)
            b(0x29), b(0x12),       //   Usage Maximum (18)
            b(0x15), b(0x00),       //   Logical Minimum (0)
            b(0x25), b(0x01),       //   Logical Maximum (1)
            b(0x75), b(0x01),       //   Report Size (1)
            b(0x95), b(0x12),       //   Report Count (18)
            b(0x81), b(0x02),       //   Input (Data,Var,Abs)

            b(0x75), b(0x01),       //   Report Size (1)
            b(0x95), b(0x06),       //   Report Count (6)
            b(0x81), b(0x01),       //   Input (Const)

            // Axes (LX, LY, RX, RY - 4 x 16-bit = 8 bytes)
            b(0x05), b(0x01),       //   Usage Page (Generic Desktop)
            b(0x09), b(0x30),       //   Usage (X)  → LX
            b(0x09), b(0x31),       //   Usage (Y)  → LY
            b(0x09), b(0x32),       //   Usage (Z)  → RX
            b(0x09), b(0x33),       //   Usage (Ry) → RY
            b(0x16), b(0x00), b(0x80),  // Logical Minimum (-32768)
            b(0x26), b(0xFF), b(0x7F),  // Logical Maximum (32767)
            b(0x75), b(0x10),       //   Report Size (16)
            b(0x95), b(0x04),       //   Report Count (4)
            b(0x81), b(0x02),       //   Input (Data,Var,Abs)

            b(0xC0),                // End Collection
        )

    }
}
