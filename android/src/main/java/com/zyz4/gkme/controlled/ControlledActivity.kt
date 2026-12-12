package com.zyz4.gkme.controlled

import com.zyz4.gkme.i18n.AppLocale
import android.annotation.SuppressLint
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.zyz4.gkme.CustomDialog
import com.zyz4.gkme.R
import com.zyz4.gkme.data.ControlledDeviceModeRepository
import com.zyz4.gkme.data.WebHttpsStore
import com.zyz4.gkme.model.VirtualGamepadType
import com.zyz4.gkme.service.ConnectionManager
import com.zyz4.gkme.service.KeepAliveGrants
import com.zyz4.gkme.service.KeepAliveOverlay
import com.zyz4.gkme.service.KeepAliveSettings
import com.zyz4.gkme.web.QrCodeImage
import com.zyz4.gkme.web.WebServer
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * “作为被控端”的连接页面：布局与操作逻辑参考 GKME-Windows 主机端
 * （手动输入 IP、刷新、关于、设备列表、连接/断开），并在本地通过 Shizuku
 * 创建 uinput 虚拟手柄。
 */
@AndroidEntryPoint
class ControlledActivity : ComponentActivity() {

    @Inject
    lateinit var connectionManager: ConnectionManager

    @Inject
    lateinit var deviceModeRepository: ControlledDeviceModeRepository

    private lateinit var deviceList: LinearLayout
    private lateinit var deviceListScroll: View
    private lateinit var emptyHint: View
    private lateinit var tvStatus: TextView
    private lateinit var btnShizukuAction: Button
    private lateinit var etManualIp: EditText
    private lateinit var spinnerWebInterface: Spinner
    private lateinit var tvWebHost: TextView
    private lateinit var tvWebHint: TextView
    private lateinit var swWebHttps: Switch
    private lateinit var ivWebQr: ImageView
    private lateinit var tvKeepAliveStatus: TextView
    private lateinit var btnKeepAliveAction: Button
    private var keepAliveGrantJob: Job? = null
    private var exitDialogShowing = false

    /** 当前选中的网页手柄地址；HTTPS 状态变化时据此重绘 URL 与二维码。 */
    private var webAddress: String? = null

    /** 每台已发现控制端（按 MAC/IP）各自记忆的模拟手柄类型。 */
    @Volatile
    private var deviceModes: Map<String, VirtualGamepadType> = emptyMap()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_controlled)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        deviceList = findViewById(R.id.deviceListContainer)
        deviceListScroll = findViewById(R.id.deviceListScroll)
        emptyHint = findViewById(R.id.emptyControlledHint)
        tvStatus = findViewById(R.id.tvControlledStatus)
        btnShizukuAction = findViewById(R.id.btnShizukuAction)
        etManualIp = findViewById(R.id.etManualIp)
        spinnerWebInterface = findViewById(R.id.spinnerWebInterface)
        tvWebHost = findViewById(R.id.tvWebHost)
        tvWebHint = findViewById(R.id.tvWebHint)
        swWebHttps = findViewById(R.id.swWebHttps)
        ivWebQr = findViewById(R.id.ivWebQr)
        tvKeepAliveStatus = findViewById(R.id.tvKeepAliveStatus)
        btnKeepAliveAction = findViewById(R.id.btnKeepAliveAction)
        btnKeepAliveAction.setOnClickListener { onKeepAliveAction() }

        GamepadInjector.init(this)
        GamepadInjector.ensureBound()
        // 每一路控制端（含手动输入与网页手柄）按该物理设备记忆的类型创建手柄。
        ControlledHostManager.updateDefaultGamepadType(connectionManager.settings.value.virtualGamepadType)

        findViewById<Button>(R.id.btnControlledBack).setOnClickListener { exitControlled() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = exitControlled()
        })
        findViewById<Button>(R.id.btnRefreshDevices).setOnClickListener {
            ControlledHostManager.refresh()
            showToast(getString(R.string.i18n_scanning))
        }
        findViewById<Button>(R.id.btnManualConnect).setOnClickListener {
            val ip = etManualIp.text.toString().trim()
            ControlledHostManager.connectManual(ip)
        }
        btnShizukuAction.setOnClickListener { onShizukuAction() }

        startHostWithNotificationPermission()
        renderKeepAliveCard()
        autoGrantKeepAlive()
        setupWebCard()
        updateShizukuAction()
        observe()
        loadDeviceModes()
    }

    /**
     * 初始化「网页手柄」卡片：列出可用网卡，默认选中主网卡，并展示地址与二维码。
     * 静态资源与 WebSocket 桥接由 [WebServer] 在前台服务中托管。
     */
    private fun setupWebCard() {
        swWebHttps.isChecked = WebHttpsStore.isEnabled(this)
        swWebHttps.setOnCheckedChangeListener { _, checked ->
            WebHttpsStore.setEnabled(this, checked)
            // 证书生成在 WebServer 的 IO 线程完成，界面先按用户选择重绘，
            // 真正的结果由 httpsState / httpsError 回调刷新。
            WebServer.start(this, checked)
            renderWebCard()
        }

        val interfaces = WebServer.enumerateLanInterfaces()
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            interfaces.map { it.display },
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerWebInterface.adapter = adapter

        if (interfaces.isEmpty()) {
            webAddress = null
            tvWebHost.text = getString(R.string.i18n_no_available_network_interface)
            ivWebQr.setImageDrawable(null)
            spinnerWebInterface.isEnabled = false
            renderWebHint()
            return
        }

        val primary = WebServer.primaryLanAddress()
        val primaryIndex = interfaces.indexOfFirst { it.address == primary }.coerceAtLeast(0)
        spinnerWebInterface.setSelection(primaryIndex, false)
        spinnerWebInterface.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                updateWebAddress(interfaces.getOrNull(position)?.address)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        updateWebAddress(interfaces[primaryIndex].address)
    }

    private fun updateWebAddress(address: String?) {
        webAddress = address
        renderWebCard()
    }

    // URL 是技术字符串，不做翻译。
    @SuppressLint("SetTextI18n")
    private fun renderWebCard() {
        val address = webAddress
        if (address.isNullOrBlank()) {
            tvWebHost.text = ""
            ivWebQr.setImageDrawable(null)
            renderWebHint()
            return
        }
        val url = WebServer.buildUrl(address)
        tvWebHost.text = url.trimEnd('/')
        ivWebQr.setImageBitmap(runCatching { QrCodeImage.render(url) }.getOrNull())
        renderWebHint()
    }

    /** HTTPS 失败原因 / 自签名提示 / HTTP 无体感提示，三选一。 */
    private fun renderWebHint() {
        val error = WebServer.httpsError.value
        tvWebHint.text = when {
            error != null -> getString(R.string.i18n_web_https_failed, error)
            WebServer.isHttpsActive() -> getString(R.string.i18n_web_https_self_signed)
            else -> getString(R.string.i18n_web_https_hint)
        }
    }

    /** 读取每台控制端各自记忆的手柄类型，读完刷新列表以恢复已连接卡片的下拉框。 */
    private fun loadDeviceModes() {
        lifecycleScope.launch {
            deviceModes = deviceModeRepository.getModes()
            ControlledHostManager.updateDeviceModes(deviceModes)
            renderDevices(ControlledHostManager.devices.value)
        }
    }

    /** 返回某个物理设备（MAC/IP）当前应使用的手柄类型，未记录时沿用全局设置作为默认。 */
    private fun modeFor(groupKey: String): VirtualGamepadType =
        deviceModes[groupKey] ?: connectionManager.settings.value.virtualGamepadType

    /** 连接前按该设备记忆的类型创建手柄；类型由 [ControlledHostManager] 在建立会话时
     *  按 `groupKey` 解析，不会改动全局设置，因此多路会话可以各用各的类型。 */
    private fun connectDevice(device: ControlledDevice) {
        ControlledHostManager.connect(device)
    }

    /** 绑定已连接设备卡片上的类型下拉框：切换后按设备持久化并立即重建该路虚拟手柄。 */
    private fun bindDeviceModeSpinner(
        spinner: Spinner,
        groupKey: String,
        current: VirtualGamepadType? = null,
    ) {
        val names = VirtualGamepadType.entries.map { it.displayName }.toTypedArray()
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        spinner.setSelection(
            VirtualGamepadType.entries.indexOf(current ?: modeFor(groupKey)).coerceAtLeast(0),
            false,
        )
        var userSelecting = false
        spinner.setOnTouchListener { _, _ ->
            userSelecting = true
            false
        }
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!userSelecting) return
                userSelecting = false
                val type = VirtualGamepadType.entries.getOrNull(pos) ?: return
                onDeviceModeSelected(groupKey, type)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {
                userSelecting = false
            }
        }
    }

    private fun onDeviceModeSelected(groupKey: String, type: VirtualGamepadType) {
        deviceModes = deviceModes + (groupKey to type)
        ControlledHostManager.updateDeviceModes(deviceModes)
        lifecycleScope.launch { deviceModeRepository.setMode(groupKey, type) }
        // 只重建这一路会话的虚拟手柄，其它控制端继续运行。
        ControlledHostManager.setGamepadType(groupKey, type)
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // 无论是否授权都启动服务：前台服务本身仍可运行，通知在授权后可见。
        ControlledHostService.start(this)
    }

    /** 被控端以前台服务 + 常驻通知的方式常驻，避免熄屏或切到后台后被系统杀进程。 */
    private fun startHostWithNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            ControlledHostService.start(this)
        }
    }

    // ── 后台保活 ──────────────────────────────────────────────

    /** 从系统设置返回后刷新保活状态；刚授权悬浮窗时让服务把保活窗口挂上。 */
    private val keepAliveSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        renderKeepAliveCard()
        if (KeepAliveOverlay.isPermissionGranted(this)) {
            ControlledHostService.start(this)
        }
    }

    override fun onResume() {
        super.onResume()
        renderKeepAliveCard()
    }

    /**
     * 被控端实际跑在 [ControlledHostService] 里，切到其它应用后能否继续收包取决于
     * 进程是否被系统暂停。这里把 gkd 的两项应用内保活措施暴露给用户：
     * 1. 1×1 透明悬浮窗（把进程从 cached 提升到 perceptible，最关键）；
     * 2. 电池优化白名单（挡深度省电）。
     */
    private fun renderKeepAliveCard() {
        tvKeepAliveStatus.text = KeepAliveSettings.statusText(this)
        btnKeepAliveAction.isEnabled = !KeepAliveSettings.isOptimized(this)
        btnKeepAliveAction.text = KeepAliveSettings.actionText(this)
    }

    /** 会话开始时静默尝试用 Shizuku 直接授权，成功则立即挂上保活悬浮窗。 */
    private fun autoGrantKeepAlive() {
        runKeepAliveGrant(fallbackToSettings = false)
    }

    private fun runKeepAliveGrant(fallbackToSettings: Boolean) {
        if (KeepAliveSettings.isOptimized(this)) {
            renderKeepAliveCard()
            return
        }
        if (keepAliveGrantJob?.isActive == true) return
        keepAliveGrantJob = KeepAliveGrants.grantMissingAsync(lifecycleScope, this) { granted ->
            if (isFinishing || isDestroyed) return@grantMissingAsync
            renderKeepAliveCard()
            if (granted) {
                // 授予后让服务重新确认悬浮窗，无需重进会话。
                ControlledHostService.start(this)
                showToast(getString(R.string.i18n_keepalive_granted_by_shizuku))
            } else if (fallbackToSettings) {
                openKeepAliveSystemSettings()
            }
        }
    }

    private fun onKeepAliveAction() {
        if (KeepAliveSettings.isOptimized(this)) return
        // 先走 Shizuku 直接授权；不可用时再打开系统设置。
        runKeepAliveGrant(fallbackToSettings = true)
    }

    private fun openKeepAliveSystemSettings() {
        val action = KeepAliveSettings.currentAction(this) ?: return
        val opened = launchKeepAliveSettings(KeepAliveSettings.intentFor(this, action))
        // 个别 ROM 没有直接申请白名单的界面时退回总开关页。
        if (!opened && action == KeepAliveSettings.Action.BATTERY) {
            launchKeepAliveSettings(KeepAliveSettings.batterySettingsIntent())
        }
    }

    /** @return 是否成功打开系统设置页。 */
    private fun launchKeepAliveSettings(intent: Intent): Boolean = try {
        keepAliveSettingsLauncher.launch(intent)
        true
    } catch (_: ActivityNotFoundException) {
        showToast(getString(R.string.i18n_keepalive_open_settings_failed))
        false
    } catch (_: Throwable) {
        showToast(getString(R.string.i18n_keepalive_open_settings_failed))
        false
    }

    /** 返回：先弹确认框（返回后将停止服务），确认后再结束被控端并关闭页面。 */
    private fun exitControlled() {
        if (exitDialogShowing) return
        exitDialogShowing = true
        CustomDialog.showConfirm(
            this,
            getString(R.string.i18n_exit_controlled_mode),
            getString(R.string.i18n_going_back_will_stop_the_service_go_back),
            positiveText = getString(R.string.i18n_confirm_and_go_back),
            negativeText = getString(R.string.i18n_cancel),
            onPositive = {
                ControlledHostService.stop(this)
                finish()
            },
        ).setOnDismissListener { exitDialogShowing = false }
    }

    private fun observe() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    ControlledHostManager.devices.collect { renderDevices(it) }
                }
                launch {
                    ControlledHostManager.state.collect { st ->
                        tvStatus.text = st.statusText
                        if (st.phase == ControlledHostManager.Phase.ERROR) {
                            showToast(st.statusText)
                        }
                        renderDevices(ControlledHostManager.devices.value)
                    }
                }
                launch {
                    ControlledHostManager.shizukuStatus.collect { updateShizukuAction() }
                }
                launch {
                    // 全局默认类型变化（其它页面修改设置）时，新会话按最新默认创建。
                    connectionManager.settings.collect { s ->
                        ControlledHostManager.updateDefaultGamepadType(s.virtualGamepadType)
                    }
                }
                launch {
                    ControlledHostManager.sessions.collect { renderDevices(ControlledHostManager.devices.value) }
                }
                launch {
                    ControlledHostManager.connectingIps.collect { renderDevices(ControlledHostManager.devices.value) }
                }
                // HTTPS 证书就绪或失败时刷新地址、二维码与提示。
                launch {
                    WebServer.httpsState.collect { renderWebCard() }
                }
                launch {
                    WebServer.httpsError.collect { renderWebHint() }
                }
            }
        }
    }

    private fun renderDevices(cards: List<ControlledDeviceCard>) {
        val sessions = ControlledHostManager.sessions.value
        val connectingIps = ControlledHostManager.connectingIps.value
        // 列表为空时展示连接引导（对齐电脑端主机端的空状态提示）。
        val empty = cards.isEmpty()
        emptyHint.visibility = if (empty) View.VISIBLE else View.GONE
        deviceListScroll.visibility = if (empty) View.GONE else View.VISIBLE
        deviceList.removeAllViews()
        if (empty) return
        val inflater = LayoutInflater.from(this)
        for (card in cards) {
            val session = sessions[card.groupKey]
            // 同一 MAC 有多个可用 IP 且均未连接时展开，逐条列出每个 IP。
            val expanded = card.hasMultipleEndpoints && session == null
            if (expanded) {
                renderExpandedCard(inflater, card, connectingIps)
            } else {
                renderCollapsedCard(inflater, card, session, connectingIps)
            }
        }
    }

    private fun renderExpandedCard(
        inflater: LayoutInflater,
        card: ControlledDeviceCard,
        connectingIps: Set<String>,
    ) {
        val item = inflater.inflate(R.layout.item_controlled_device_group, deviceList, false)
        item.findViewById<TextView>(R.id.tvDeviceName).text = card.title
        item.findViewById<TextView>(R.id.tvGroupSubtitle).text = getString(R.string.i18n_0_available_connections, card.endpoints.size)
        val endpointList = item.findViewById<LinearLayout>(R.id.endpointList)
        for (endpoint in card.endpoints) {
            val row = inflater.inflate(R.layout.item_controlled_endpoint, endpointList, false)
            row.findViewById<TextView>(R.id.tvEndpointIp).text = endpoint.ip
            val btnConnect = row.findViewById<Button>(R.id.btnEndpointConnect)
            if (endpoint.ip in connectingIps) {
                btnConnect.text = getString(R.string.i18n_connecting)
                btnConnect.isEnabled = false
            }
            btnConnect.setOnClickListener { connectDevice(endpoint) }
            endpointList.addView(row)
        }
        deviceList.addView(item)
    }

    private fun renderCollapsedCard(
        inflater: LayoutInflater,
        card: ControlledDeviceCard,
        session: ControlledHostManager.SessionStatus?,
        connectingIps: Set<String>,
    ) {
        val device = session?.let { active ->
            card.endpoints.firstOrNull { it.ip == active.ip }
        } ?: card.endpoints.first()
        val item = inflater.inflate(R.layout.item_controlled_device, deviceList, false)
        item.findViewById<TextView>(R.id.tvDeviceName).text = card.name.ifBlank { device.ip }
        item.findViewById<TextView>(R.id.tvDeviceIp).text = device.subtitle
        val isActive = session != null
        item.findViewById<TextView>(R.id.tvDeviceStatus).text = when {
            isActive && session?.reconnecting == true -> getString(R.string.i18n_try_to_connect)
            isActive -> getString(R.string.i18n_connected)
            device.ip in connectingIps -> getString(R.string.i18n_try_to_connect)
            else -> getString(R.string.i18n_available)
        }
        val btnConnect = item.findViewById<Button>(R.id.btnDeviceConnect)
        val btnDisconnect = item.findViewById<Button>(R.id.btnDeviceDisconnect)
        btnConnect.visibility = if (isActive) View.GONE else View.VISIBLE
        btnDisconnect.visibility = if (isActive) View.VISIBLE else View.GONE
        btnConnect.setOnClickListener { connectDevice(device) }
        btnDisconnect.setOnClickListener { ControlledHostManager.disconnect(card.groupKey) }
        val spinner = item.findViewById<Spinner>(R.id.spinnerDeviceMode)
        if (isActive) {
            spinner.visibility = View.VISIBLE
            bindDeviceModeSpinner(spinner, card.groupKey, session?.gamepadType)
        } else {
            spinner.visibility = View.GONE
        }
        deviceList.addView(item)
    }

    private fun onShizukuAction() {
        when (GamepadInjector.requiredAction(this)) {
            GamepadInjector.Action.DOWNLOAD -> GamepadInjector.openDownloadPage(this)
            GamepadInjector.Action.OPEN -> GamepadInjector.openShizuku(this)
            GamepadInjector.Action.REQUEST_PERMISSION -> {
                GamepadInjector.requestPermission(force = true)
            }
            GamepadInjector.Action.NONE -> Unit
        }
    }

    private fun updateShizukuAction() {
        btnShizukuAction.isEnabled = true
        when (GamepadInjector.requiredAction(this)) {
            GamepadInjector.Action.DOWNLOAD -> btnShizukuAction.text = getString(R.string.i18n_download_shizuku)
            GamepadInjector.Action.OPEN -> btnShizukuAction.text = getString(R.string.i18n_open_shizuku)
            GamepadInjector.Action.REQUEST_PERMISSION -> btnShizukuAction.text = getString(R.string.i18n_request_permission)
            GamepadInjector.Action.NONE -> {
                btnShizukuAction.text = getString(R.string.i18n_authorized)
                btnShizukuAction.isEnabled = false
            }
        }
    }

    private fun showToast(message: String) {
        CustomDialog.showToast(this, message)
    }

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
}
