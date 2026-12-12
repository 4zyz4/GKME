package com.zyz4.gkme.controlled

import com.zyz4.gkme.R
import com.zyz4.gkme.i18n.AppText
import com.zyz4.gkme.model.VirtualGamepadType
import com.zyz4.gkme.proto.ClientToServer
import com.zyz4.gkme.proto.GamepadInput
import com.zyz4.gkme.service.ConnectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

/**
 * 被控端主机：监听 GKME 协议，发现控制端设备，接收 [GamepadInput] 并通过 Shizuku
 * 注入到本地虚拟手柄。行为对齐 GKME-Windows 的主机端。
 *
 * 支持**多路控制端同时在线**：每一路会话（[ControlledSession]）各自创建一个虚拟手柄，
 * 虚拟键盘/鼠标与精确触摸板则由 [RemoteHidHub] 共享一套并合并输入 —— 对齐电脑端
 * `Core/NetworkService.cs` + `Core/VirtualHidHub.cs` 的行为。
 */
object ControlledHostManager {

    const val PORT = 37284
    private const val BROADCAST_PREFIX = "GKME|"

    internal const val TYPE_CLIENT_TO_SERVER: Byte = 0x00
    internal const val TYPE_SERVER_TO_CLIENT: Byte = 0x01
    internal const val TYPE_GAMEPAD_INPUT: Byte = 0x02

    private val BROADCAST_PREFIX_BYTES = BROADCAST_PREFIX.toByteArray(Charsets.UTF_8)

    private const val DEVICE_TIMEOUT_MS = 15_000L
    private const val INPUT_TIMEOUT_MS = 3_000L
    private const val UDP_SOCKET_BUFFER_SIZE = 4 * 1024 * 1024

    enum class Phase { IDLE, STARTING, LISTENING, CONNECTING, CONNECTED, RECONNECTING, ERROR }

    data class HostState(val phase: Phase = Phase.IDLE, val status: AppText = AppText.Res(R.string.i18n_not_started)) {
        /** Resolved on every read so it always reflects the currently selected language. */
        val statusText: String get() = status.resolve()
    }

    /** 界面展示的一路已连接会话。 */
    data class SessionStatus(
        val key: String,
        val ip: String,
        val displayName: String,
        val reconnecting: Boolean,
        val gamepadType: VirtualGamepadType,
        val isWeb: Boolean,
    )

    private val _devices = MutableStateFlow<List<ControlledDeviceCard>>(emptyList())
    val devices: StateFlow<List<ControlledDeviceCard>> = _devices.asStateFlow()

    private val _state = MutableStateFlow(HostState())
    val state: StateFlow<HostState> = _state.asStateFlow()

    private val _sessions = MutableStateFlow<Map<String, SessionStatus>>(emptyMap())

    /** 按物理设备（MAC，网页控制端为浏览器 UUID）索引的在线会话。 */
    val sessions: StateFlow<Map<String, SessionStatus>> = _sessions.asStateFlow()

    /** 正在尝试连接的端点 IP（尚未建立会话），供合并卡片显示“连接中…”。 */
    private val _connectingIps = MutableStateFlow<Set<String>>(emptySet())
    val connectingIps: StateFlow<Set<String>> = _connectingIps.asStateFlow()

    private val _shizukuStatus = MutableStateFlow("")
    val shizukuStatus: StateFlow<String> = _shizukuStatus.asStateFlow()

    private val deviceMap = ConcurrentHashMap<String, ControlledDevice>()

    // sessionMap / ipToKey / connecting / aborted 共用 sessionLock。
    private val sessionLock = Any()
    private val sessionMap = LinkedHashMap<String, ControlledSession>()
    private val ipToKey = HashMap<String, String>()
    private val connecting = LinkedHashMap<String, ControlledDevice>()
    /** 连接过程中被取消的设备键：握手完成后立即丢弃该会话。 */
    private val aborted = HashSet<String>()

    private val sockets = mutableListOf<DatagramSocket>()
    private val jobs = mutableListOf<Job>()
    @Volatile
    private var scope: CoroutineScope? = null

    @Volatile
    private var running = false

    @Volatile
    private var portInUse = false

    /** 最近一次连接失败的状态文案；在下一次连接/刷新/停止前保持展示。 */
    @Volatile
    private var lastConnectError: AppText? = null

    /**
     * 每台控制端记忆的模拟手柄类型（由界面在加载/切换时同步），以及全局默认类型。
     * 建立会话时按 `groupKey` 解析，多路会话可以各用各的手柄类型，不触碰全局设置。
     */
    @Volatile
    private var deviceModes: Map<String, VirtualGamepadType> = emptyMap()

    @Volatile
    private var defaultGamepadType: VirtualGamepadType = VirtualGamepadType.XBOX_ONE_S

    fun updateDeviceModes(modes: Map<String, VirtualGamepadType>) {
        deviceModes = modes
    }

    fun updateDefaultGamepadType(type: VirtualGamepadType) {
        defaultGamepadType = type
    }

    fun start() {
        if (running) return
        running = true
        lastConnectError = null
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        _state.value = HostState(Phase.STARTING, AppText.Res(R.string.i18n_starting_service_7b3971))
        bindSockets()
        if (sockets.isEmpty()) {
            _state.value = HostState(
                Phase.ERROR,
                if (portInUse) AppText.Res(R.string.i18n_port_0_is_in_use_a_service_may_already_b, listOf(PORT)) else AppText.Res(R.string.i18n_failed_to_get_local_ip_address),
            )
            running = false
            scope = null
            return
        }
        _state.value = HostState(Phase.LISTENING, AppText.Res(R.string.i18n_scanning))
        jobs += s.launch { pruneLoop() }
        jobs += s.launch { watchdogLoop() }
        updateShizukuStatus()
    }

    fun stop() {
        running = false
        lastConnectError = null
        val snapshot: List<ControlledSession>
        synchronized(sessionLock) {
            snapshot = sessionMap.values.toList()
            sessionMap.clear()
            ipToKey.clear()
            connecting.clear()
            aborted.clear()
        }
        for (session in snapshot) {
            try {
                session.close()
            } catch (_: Throwable) {
            }
        }
        RemoteHidHub.reset()
        jobs.forEach { it.cancel() }
        jobs.clear()
        for (socket in sockets) {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
        sockets.clear()
        scope?.cancel()
        scope = null
        deviceMap.clear()
        _devices.value = emptyList()
        _sessions.value = emptyMap()
        _connectingIps.value = emptySet()
        _state.value = HostState(Phase.IDLE, AppText.Res(R.string.i18n_not_started))
    }

    fun isRunning(): Boolean = running

    fun refresh() {
        if (!running) return
        lastConnectError = null
        val activeIps = HashSet<String>()
        synchronized(sessionLock) {
            for (session in sessionMap.values) activeIps.add(session.ip)
            for (device in connecting.values) activeIps.add(device.ip)
        }
        deviceMap.keys.retainAll { it in activeIps }
        publish()
        publishSessions()
    }

    /** 连接一台控制端；已有的同设备会话直接复用，不会重复创建手柄。 */
    fun connect(device: ControlledDevice) {
        val s = scope ?: return
        lastConnectError = null
        val key = device.groupKey
        synchronized(sessionLock) {
            if (sessionMap.containsKey(key)) return
            if (connecting.containsKey(key)) return
            connecting[key] = device
        }
        updateConnectingIps()
        s.launch { openSession(device, webSender = null) }
    }

    /** 手动输入 IP 连接；沿用该设备记忆的手柄类型。 */
    fun connectManual(rawIp: String) {
        if (!running) return
        val ip = rawIp.trim()
        if (ip.isEmpty() || !isValidIp(ip)) {
            _state.value = HostState(_state.value.phase, AppText.Res(R.string.i18n_invalid_ip_address_format))
            return
        }
        val device = deviceMap[ip] ?: ControlledDevice(ip = ip)
        connect(device)
    }

    /** 接纳一个浏览器控制端：登记为可发现设备，供界面展示卡片。 */
    fun onWebClientConnected(device: ControlledDevice) {
        deviceMap[device.ip] = device
        publish()
    }

    /**
     * 浏览器控制端接入后自动建立会话（对齐电脑端 `NetworkService.ConnectWebAsync`）：
     * 与 UDP 连接流程一致，但下行发送器为对应的 WebSocket 连接。
     */
    fun connectWeb(device: ControlledDevice, sender: (Byte, ByteArray) -> Unit) {
        val s = scope ?: return
        lastConnectError = null
        val key = device.groupKey
        synchronized(sessionLock) {
            if (sessionMap.containsKey(key)) return
            if (connecting.containsKey(key)) return
            connecting[key] = device
        }
        updateConnectingIps()
        s.launch { openSession(device, webSender = sender) }
    }

    /** 处理浏览器上行帧（[TYPE_CLIENT_TO_SERVER] / [TYPE_GAMEPAD_INPUT]）。 */
    fun onWebFrame(device: ControlledDevice, type: Byte, payload: ByteArray) {
        val key = device.groupKey
        val session = getSession(key) ?: return
        when (type) {
            TYPE_CLIENT_TO_SERVER -> handleClientToServer(session, device.ip, payload)
            TYPE_GAMEPAD_INPUT -> session.onInput(parseInput(payload) ?: return)
        }
    }

    /** 浏览器断开：结束对应会话并移除卡片。 */
    fun onWebClientClosed(device: ControlledDevice) {
        val key = device.groupKey
        synchronized(sessionLock) {
            if (connecting.containsKey(key)) aborted.add(key)
        }
        val session = getSession(key)
        if (session != null) closeSession(session, notifyPeer = false)
        deviceMap.remove(device.ip)
        publish()
        publishSessions()
    }

    /** 断开某一路控制端；其它会话不受影响。 */
    fun disconnect(key: String) {
        synchronized(sessionLock) {
            if (connecting.containsKey(key)) aborted.add(key)
        }
        val session = getSession(key)
        if (session != null) {
            closeSession(session, notifyPeer = true)
        }
        publish()
        publishSessions()
    }

    /** 断开全部控制端（退出被控端时使用）。 */
    fun disconnectAll() {
        val snapshot: List<ControlledSession>
        synchronized(sessionLock) {
            snapshot = sessionMap.values.toList()
            for (key in connecting.keys) aborted.add(key)
        }
        for (session in snapshot) closeSession(session, notifyPeer = true)
        publish()
        publishSessions()
    }

    /** 切换某一路控制端的模拟手柄类型：只重建该会话的虚拟手柄。 */
    fun setGamepadType(key: String, type: VirtualGamepadType) {
        getSession(key)?.changeGamepadType(type)
    }

    /** 用户服务断开：所有会话的手柄句柄失效，等待控制端重新握手后重建。 */
    fun onInjectorLost() {
        val snapshot: List<ControlledSession>
        synchronized(sessionLock) { snapshot = sessionMap.values.toList() }
        for (session in snapshot) session.onInjectorLost()
        publishSessions()
    }

    fun updateShizukuStatus() {
        _shizukuStatus.value = GamepadInjector.statusText()
    }

    // ── 内部实现 ──────────────────────────────────────────────

    private fun isValidIp(ip: String): Boolean = try {
        val addr = InetAddress.getByName(ip)
        addr is java.net.Inet4Address
    } catch (_: Exception) {
        false
    }

    private fun startsWith(buf: ByteArray, len: Int, prefix: ByteArray): Boolean {
        if (len < prefix.size) return false
        for (i in prefix.indices) {
            if (buf[i] != prefix[i]) return false
        }
        return true
    }

    private fun bindSockets() {
        portInUse = false
        val s = scope ?: return
        val allIps = ConnectionManager.getAllLocalIpAddressesInternal()
        for (localIp in allIps) {
            try {
                val socket = DatagramSocket(PORT, InetAddress.getByName(localIp))
                configureSocket(socket)
                sockets.add(socket)
                s.launch { receiveLoop(socket) }
            } catch (_: BindException) {
                portInUse = true
            } catch (_: Exception) {
            }
        }
        if (sockets.isEmpty()) {
            try {
                val socket = DatagramSocket(PORT)
                configureSocket(socket)
                sockets.add(socket)
                s.launch { receiveLoop(socket) }
            } catch (_: BindException) {
                portInUse = true
            } catch (_: Exception) {
            }
        }
    }

    private fun configureSocket(socket: DatagramSocket) {
        try {
            socket.broadcast = true
        } catch (_: Exception) {
        }
        try {
            socket.receiveBufferSize = UDP_SOCKET_BUFFER_SIZE
        } catch (_: Exception) {
        }
        try {
            socket.sendBufferSize = UDP_SOCKET_BUFFER_SIZE
        } catch (_: Exception) {
        }
    }

    private suspend fun receiveLoop(socket: DatagramSocket) {
        val buf = ByteArray(65535)
        while (running && scope?.isActive == true) {
            try {
                val dp = DatagramPacket(buf, buf.size)
                socket.receive(dp)
                val len = dp.length
                if (len < 1) continue
                val srcIp = dp.address?.hostAddress ?: continue

                if (startsWith(buf, len, BROADCAST_PREFIX_BYTES)) {
                    handleBroadcast(srcIp, String(buf, 0, len))
                    continue
                }

                val type = buf[0]
                val payload = buf.copyOfRange(1, len)
                when (type) {
                    TYPE_CLIENT_TO_SERVER -> handleUdpClientToServer(srcIp, payload)
                    TYPE_GAMEPAD_INPUT -> handleUdpGamepadInput(srcIp, payload)
                }
            } catch (_: Exception) {
                if (!running) break
            }
        }
    }

    private fun handleBroadcast(srcIp: String, text: String) {
        val parts = text.split('|')
        val name = parts.getOrNull(1)?.trim().orEmpty()
        val mac = parts.getOrNull(2)?.trim().orEmpty()
        val existing = deviceMap[srcIp]
        val device = ControlledDevice(
            ip = srcIp,
            name = name.ifBlank { existing?.name.orEmpty() },
            mac = mac.ifBlank { existing?.mac.orEmpty() },
            lastSeen = System.currentTimeMillis(),
        )
        deviceMap[srcIp] = device

        // 控制端在重连时会恢复广播（ConnectionManager.startAutoReconnect），此时
        // 重新下发 ServerHello 让它完成握手。对齐电脑端 HandleDiscovery 的行为。
        // 同一物理设备有多个 IP 时，只在当前 IP 已超时/对不上时才改绑，避免广播
        // 在多个网卡间来回切换导致下行地址抖动。
        val session = findSessionForKey(device.groupKey)
        if (session != null) {
            val now = System.currentTimeMillis()
            if (session.ip == srcIp || now - session.lastReceiveAt > INPUT_TIMEOUT_MS) {
                bindSessionIp(session, srcIp)
                session.updateDevice(mergeDevice(device, session.device))
                session.onHello()
            }
        }
        publish()
        publishSessions()
    }

    private fun handleUdpClientToServer(srcIp: String, payload: ByteArray) {
        val session = sessionByIp(srcIp)
        handleClientToServer(session, srcIp, payload)
    }

    private fun handleClientToServer(session: ControlledSession?, srcIp: String, payload: ByteArray) {
        try {
            val cts = ClientToServer.parseFrom(payload)
            if (!cts.hasHello()) return
            val hello = cts.hello
            val existing = deviceMap[srcIp]
            val web = session?.isWeb == true || existing?.isWeb == true
            // 网页控制端的身份是浏览器 UUID（WebServer 用它当 mac），不能被 Hello
            // 里的设备 MAC 覆盖，否则同一台电脑上的手机与网页会串成一路。
            val mac = if (web) {
                session?.device?.mac?.ifBlank { null } ?: existing?.mac.orEmpty()
            } else {
                hello.macAddress.ifBlank { existing?.mac.orEmpty() }
            }
            val name = hello.deviceName.ifBlank { existing?.name.orEmpty() }
            val device = ControlledDevice(
                ip = srcIp,
                name = name,
                mac = mac,
                lastSeen = System.currentTimeMillis(),
                isWeb = web,
            )
            deviceMap[srcIp] = device

            val target = session ?: findSessionForKey(device.groupKey)
            if (target != null) {
                val newKey = device.groupKey
                if (!web && target.key != newKey && newKey.isNotBlank()) {
                    rekeySession(target, newKey)
                }
                bindSessionIp(target, srcIp)
                target.updateDevice(mergeDevice(device, target.device))
                // 收到 Hello 说明控制端已在（重新）握手：重建虚拟手柄并回 ServerHello。
                target.onHello()
            }
            publish()
            publishSessions()
        } catch (_: Exception) {
        }
    }

    private fun handleUdpGamepadInput(srcIp: String, payload: ByteArray) {
        val session = sessionByIp(srcIp) ?: return
        val input = parseInput(payload) ?: return
        session.onInput(input)
    }

    private fun parseInput(payload: ByteArray): GamepadInput? = try {
        GamepadInput.parseFrom(payload)
    } catch (_: Exception) {
        null
    }

    /**
     * 建立一路会话。会话在 `start()` 期间即可接收上行帧，因此先登记再握手；
     * 握手失败或期间被取消则立即回收（只影响这一路）。
     */
    private suspend fun openSession(
        device: ControlledDevice,
        webSender: ((Byte, ByteArray) -> Unit)?,
    ) {
        val key = device.groupKey
        val s = scope ?: return
        val type = resolveGamepadType(device)
        try {
            val session = ControlledSession(
                key = key,
                device = device,
                gamepadType = type,
                scope = s,
                sendUdp = { ip, t, p -> sendUdp(ip, t, p) },
                webSender = webSender,
                onChanged = { publishSessions() },
            )
            deviceMap[device.ip] = device
            // 握手期间用户可能已经点了断开/关掉了网页：此时直接丢弃，不建会话。
            val cancelled = synchronized(sessionLock) {
                val wasAborted = aborted.remove(key)
                if (!wasAborted) {
                    sessionMap[key] = session
                    ipToKey[device.ip] = key
                }
                wasAborted
            }
            if (cancelled) {
                session.close()
            } else {
                val ok = session.start()
                if (!ok) {
                    val error = session.lastError
                    val abortedByUser = session.closed
                    session.close()
                    synchronized(sessionLock) { sessionMap.remove(key, session) }
                    // 用户主动断开/停止服务导致的中止不算连接失败。
                    if (!abortedByUser && running) failConnect(error)
                }
            }
        } catch (t: Throwable) {
            val session = synchronized(sessionLock) { sessionMap.remove(key) }
            session?.close()
            if (running) failConnect(t.message)
        } finally {
            synchronized(sessionLock) { connecting.remove(key) }
            updateConnectingIps()
            publish()
            publishSessions()
        }
    }

    private fun failConnect(message: String?) {
        val text = AppText.Provider { message ?: GamepadInjector.statusText() }
        lastConnectError = text
        _state.value = HostState(Phase.ERROR, text)
    }

    private fun resolveGamepadType(device: ControlledDevice): VirtualGamepadType =
        deviceModes[device.groupKey] ?: defaultGamepadType

    private fun mergeDevice(updated: ControlledDevice, current: ControlledDevice): ControlledDevice =
        updated.copy(
            name = updated.name.ifBlank { current.name },
            mac = updated.mac.ifBlank { current.mac },
            isWeb = updated.isWeb || current.isWeb,
        )

    private fun closeSession(session: ControlledSession, notifyPeer: Boolean) {
        if (notifyPeer) {
            try {
                session.sendDisconnect("User disconnected")
            } catch (_: Throwable) {
            }
        }
        val key = session.key
        session.close()
        synchronized(sessionLock) {
            if (sessionMap[key] === session) sessionMap.remove(key)
            if (ipToKey[session.ip] == key) ipToKey.remove(session.ip)
        }
    }

    private fun getSession(key: String): ControlledSession? = synchronized(sessionLock) { sessionMap[key] }

    private fun findSessionForKey(key: String): ControlledSession? =
        synchronized(sessionLock) { sessionMap[key] }

    private fun sessionByIp(ip: String): ControlledSession? = synchronized(sessionLock) {
        val key = ipToKey[ip] ?: return@synchronized null
        sessionMap[key]
    }

    private fun bindSessionIp(session: ControlledSession, ip: String) {
        synchronized(sessionLock) {
            if (session.device.ip != ip) ipToKey.remove(session.device.ip)
            ipToKey[ip] = session.key
        }
    }

    /**
     * 手动输入 IP 建立的会话在收到 Hello 后才知道 MAC：把临时以 IP 为键的会话
     * 改绑到物理设备键上，后续广播/重连按 MAC 命中同一会话。
     */
    private fun rekeySession(session: ControlledSession, newKey: String) {
        synchronized(sessionLock) {
            if (sessionMap[newKey] != null) return
            if (sessionMap.remove(session.key) !== session) return
            session.rekey(newKey)
            sessionMap[newKey] = session
            ipToKey[session.ip] = newKey
        }
        publishSessions()
    }

    private fun updateConnectingIps() {
        val ips = synchronized(sessionLock) { connecting.values.map { it.ip }.toSet() }
        _connectingIps.value = ips
    }

    private suspend fun pruneLoop() {
        while (scope?.isActive == true) {
            val now = System.currentTimeMillis()
            val activeIps = HashSet<String>()
            val sessions: List<ControlledSession>
            synchronized(sessionLock) {
                sessions = sessionMap.values.toList()
                for (session in sessions) activeIps.add(session.ip)
                for (device in connecting.values) activeIps.add(device.ip)
            }

            var changed = false
            for ((ip, device) in deviceMap) {
                if (ip in activeIps) continue
                if (now - device.lastSeen > DEVICE_TIMEOUT_MS) {
                    deviceMap.remove(ip)
                    changed = true
                }
            }
            if (changed) {
                publish()
                if (sessions.isEmpty() && connecting.isEmpty() && _state.value.phase == Phase.LISTENING) {
                    _state.value = HostState(Phase.LISTENING, AppText.Res(R.string.i18n_scanning))
                }
            }
            // 手柄用户服务未连上时兜底重试，保证长时间连接失败也能触发状态提示。
            GamepadInjector.ensureBound()
            _shizukuStatus.value = GamepadInjector.statusText()
            delay(1000.milliseconds)
        }
    }

    private suspend fun watchdogLoop() {
        while (scope?.isActive == true) {
            val now = System.currentTimeMillis()
            val snapshot: List<ControlledSession>
            synchronized(sessionLock) { snapshot = sessionMap.values.toList() }
            var changed = false
            for (session in snapshot) {
                if (session.closed || session.reconnecting) continue
                if (now - session.lastReceiveAt > INPUT_TIMEOUT_MS) {
                    session.onTimeout()
                    changed = true
                }
            }
            if (changed) publishSessions()
            delay(500.milliseconds)
        }
    }

    /** 按物理设备（MAC，未知时退回 IP）把多个 IP 端点合并成一张卡片。 */
    private fun publish() {
        val grouped = LinkedHashMap<String, MutableList<ControlledDevice>>()
        for (device in deviceMap.values.sortedBy { it.ip }) {
            grouped.getOrPut(device.groupKey) { mutableListOf() }.add(device)
        }
        _devices.value = grouped.map { (key, eps) ->
            ControlledDeviceCard(
                groupKey = key,
                name = eps.firstOrNull { it.name.isNotBlank() }?.name.orEmpty(),
                mac = eps.firstOrNull { it.mac.isNotBlank() }?.mac.orEmpty(),
                endpoints = eps,
            )
        }.sortedBy { it.title }
    }

    /** 把会话快照发布给界面，并刷新整体状态/通知文案。 */
    private fun publishSessions() {
        val snapshot: List<ControlledSession>
        synchronized(sessionLock) { snapshot = sessionMap.values.toList() }
        _sessions.value = snapshot.associate { session ->
            val device = session.device
            session.key to SessionStatus(
                key = session.key,
                ip = device.ip,
                displayName = device.displayName,
                reconnecting = session.reconnecting,
                gamepadType = session.gamepadType,
                isWeb = device.isWeb,
            )
        }
        updateOverallState()
    }

    private fun updateOverallState() {
        if (!running) return
        val sessions = _sessions.value.values
        val connected = sessions.filter { !it.reconnecting }
        val connectingNow = synchronized(sessionLock) { connecting.values.toList() }
        val error = lastConnectError
        _state.value = when {
            connected.isNotEmpty() -> {
                lastConnectError = null
                HostState(
                    Phase.CONNECTED,
                    AppText.Res(R.string.i18n_connected_controllers_0, listOf(connected.size)),
                )
            }
            sessions.isNotEmpty() -> {
                val first = sessions.first()
                HostState(
                    Phase.RECONNECTING,
                    AppText.Res(R.string.i18n_connection_lost_0, listOf(first.ip.ifBlank { first.displayName })),
                )
            }
            connectingNow.isNotEmpty() -> {
                lastConnectError = null
                HostState(
                    Phase.CONNECTING,
                    AppText.Res(R.string.i18n_connecting_to_0, listOf(connectingNow.first().ip)),
                )
            }
            error != null -> HostState(Phase.ERROR, error)
            else -> HostState(Phase.LISTENING, AppText.Res(R.string.i18n_scanning))
        }
    }

    private fun sendUdp(ip: String, type: Byte, payload: ByteArray) {
        if (sockets.isEmpty()) return
        val data = ByteArray(1 + payload.size)
        data[0] = type
        System.arraycopy(payload, 0, data, 1, payload.size)
        val addr = try {
            InetAddress.getByName(ip)
        } catch (_: Exception) {
            return
        }
        for (socket in sockets) {
            try {
                socket.send(DatagramPacket(data, data.size, addr, PORT))
            } catch (_: Exception) {
            }
        }
    }
}
