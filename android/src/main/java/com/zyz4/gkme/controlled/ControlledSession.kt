package com.zyz4.gkme.controlled

import com.zyz4.gkme.model.VirtualGamepadType
import com.zyz4.gkme.proto.CompactFrame
import com.zyz4.gkme.proto.Disconnect
import com.zyz4.gkme.proto.GamepadInput
import com.zyz4.gkme.proto.ServerHello
import com.zyz4.gkme.proto.ServerToClient
import com.zyz4.gkme.proto.Vibration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 被控端的一路控制端会话（对齐电脑端 `Core/GamepadSession.cs`）。
 *
 * 每一路会话独占一个虚拟手柄句柄与一份 [RemoteHidHub.Source]；断开或超时只会
 * 释放自己持有的按键、鼠标键与触点，其它控制端不受影响。
 */
class ControlledSession(
    key: String,
    device: ControlledDevice,
    gamepadType: VirtualGamepadType,
    private val scope: CoroutineScope,
    private val sendUdp: (String, Byte, ByteArray) -> Unit,
    /** 浏览器控制端的下行发送器；UDP 会话为 null。 */
    private val webSender: ((Byte, ByteArray) -> Unit)? = null,
    private val onChanged: () -> Unit,
) {

    companion object {
        private const val READY_TIMEOUT_MS = 8_000L
        private const val RUMBLE_KEEPALIVE_MS = 500L
    }

    /** 物理设备标识（MAC，网页控制端为浏览器 UUID）；未握手前可能临时使用 IP。 */
    @Volatile
    var key: String = key
        private set

    @Volatile
    var device: ControlledDevice = device
        private set

    @Volatile
    var gamepadType: VirtualGamepadType = gamepadType
        private set

    /** 当前虚拟手柄句柄；< 0 表示尚未创建或已因超时释放。 */
    @Volatile
    var handle: Int = -1
        private set

    @Volatile
    var reconnecting: Boolean = false
        private set

    @Volatile
    var lastReceiveAt: Long = System.currentTimeMillis()
        private set

    @Volatile
    var closed: Boolean = false
        private set

    /** 最近一次失败原因（连接/重建失败时由主机端展示）。 */
    @Volatile
    var lastError: String? = null
        private set

    val isWeb: Boolean get() = device.isWeb

    private val source: RemoteHidHub.Source =
        RemoteHidHub.registerSource(gamepadType.nativeBackend != 0)

    private val recreateLock = Mutex()

    @Volatile
    private var rumbleJob: Job? = null

    /** 此会话当前使用的地址（UDP 广播可能让同一物理设备换到另一个 IP）。 */
    val ip: String get() = device.ip

    fun updateDevice(updated: ControlledDevice) {
        device = updated
        onChanged()
    }

    /** 由主机端在收到 Hello（拿到 MAC）后把临时以 IP 为键的会话改绑到物理设备键。 */
    internal fun rekey(newKey: String) {
        key = newKey
    }

    /** 握手完成：确保用户服务可用、创建手柄、预热共享键鼠并回 ServerHello。 */
    suspend fun start(): Boolean {
        if (closed) return false
        if (!awaitServiceReady()) {
            lastError = GamepadInjector.statusText()
            return false
        }
        if (closed) return false
        // 与 recreate()/changeGamepadType() 共用同一把锁：连接期间若控制端已经
        // 开始重连，这里不会再创建一个重复的手柄。
        val ok = recreateLock.withLock {
            if (closed) false else if (handle >= 0) true else createHandle()
        }
        if (!ok || closed) {
            if (!ok) lastError = GamepadInjector.statusText()
            return false
        }
        RemoteHidHub.prewarm()
        sendHello()
        startRumblePump()
        onChanged()
        return true
    }

    /**
     * 收到控制端的 Hello / 重连广播：刷新保活时间并回 ServerHello；
     * 手柄因超时被释放时在此重建（对齐电脑端 GamepadSession.HandleHello）。
     */
    fun onHello() {
        lastReceiveAt = System.currentTimeMillis()
        sendHello()
        if (handle < 0) recreate()
        else onChanged()
    }

    /** 处理一帧输入：手柄写自己的句柄，键鼠/触摸板经 hub 合并后提交。 */
    fun onInput(input: GamepadInput) {
        lastReceiveAt = System.currentTimeMillis()
        // 手柄尚未就绪（重连中/超时释放后）：只刷新保活时间，等待控制端的 Hello 重新握手。
        if (reconnecting) return
        val h = handle
        if (h < 0) return
        GamepadInjector.updateGamepad(h, input)
        RemoteHidHub.submitKeyboard(
            source,
            input.keyboardModifiers,
            input.pressedScanCodesList.toIntArray(),
        )
        RemoteHidHub.submitMouse(
            source,
            input.mouseDx,
            input.mouseDy,
            input.mouseWheel,
            input.mousePan,
            input.mouseButtons,
        )
        if (input.hasPrecisionTouchpad()) {
            RemoteHidHub.submitTouchpad(source, input.precisionTouchpad)
        }
    }

    /**
     * 输入超时：释放手柄与自己在合并中的状态，但保留会话等待控制端重新握手。
     * 对齐电脑端 GamepadSession.WatchdogLoop：超时只重置控制器，不销毁会话。
     */
    fun onTimeout() {
        if (closed || reconnecting) return
        reconnecting = true
        val h = handle
        handle = -1
        GamepadInjector.releaseRemoteGamepad(h)
        RemoteHidHub.releaseSource(source)
        onChanged()
    }

    /** 用户服务断开：本会话持有的句柄随进程失效，等待重新握手后重建。 */
    fun onInjectorLost() {
        if (closed) return
        handle = -1
        reconnecting = true
        RemoteHidHub.releaseSource(source)
        onChanged()
    }

    /** 切换本路控制端的模拟手柄类型：只重建这一路的手柄。 */
    fun changeGamepadType(type: VirtualGamepadType) {
        if (type == gamepadType || closed) return
        gamepadType = type
        scope.launch {
            recreateLock.withLock {
                if (closed) return@withLock
                val h = handle
                handle = -1
                GamepadInjector.releaseRemoteGamepad(h)
                if (createHandle()) {
                    RemoteHidHub.prewarm()
                    sendHello()
                }
            }
            onChanged()
        }
    }

    /** 结束会话：释放手柄与合并状态；键鼠/触摸板在最后一个来源注销时销毁。 */
    fun close() {
        if (closed) return
        closed = true
        rumbleJob?.cancel()
        rumbleJob = null
        val h = handle
        handle = -1
        GamepadInjector.releaseRemoteGamepad(h)
        RemoteHidHub.unregisterSource(source)
        onChanged()
    }

    fun sendDisconnect(reason: String) {
        val msg = ServerToClient.newBuilder()
            .setDisconnect(Disconnect.newBuilder().setReason(reason))
            .build()
        send(ControlledHostManager.TYPE_SERVER_TO_CLIENT, msg.toByteArray())
    }

    // ── 内部实现 ──────────────────────────────────────────────

    private suspend fun awaitServiceReady(): Boolean {
        val deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline && scope.isActive && !closed) {
            if (GamepadInjector.ensureServiceReady()) return true
            delay(250)
        }
        return GamepadInjector.ensureServiceReady()
    }

    private fun createHandle(): Boolean {
        val h = GamepadInjector.createRemoteGamepad(
            gamepadType.nativeBackend,
            gamepadType.uhidProfileId,
            rumble = true,
        )
        if (h < 0) return false
        handle = h
        reconnecting = false
        lastError = null
        return true
    }

    /** 超时/服务重建后的重新握手；同一时刻只允许一次。 */
    private fun recreate() {
        scope.launch {
            recreateLock.withLock {
                if (closed || handle >= 0) return@withLock
                if (!awaitServiceReady()) {
                    lastError = GamepadInjector.statusText()
                    return@withLock
                }
                if (createHandle()) {
                    RemoteHidHub.prewarm()
                    sendHello()
                    startRumblePump()
                }
            }
            onChanged()
        }
    }

    private fun sendHello() {
        val msg = ServerToClient.newBuilder()
            .setServerHello(
                ServerHello.newBuilder()
                    .setProtocolVersion(1)
                    .setHostName(android.os.Build.MODEL ?: "Android")
                    .setMaxDownlinkRateHz(1000)
                    .setRecommendedUplinkIntervalUs(0),
            )
            .build()
        send(ControlledHostManager.TYPE_SERVER_TO_CLIENT, msg.toByteArray())
    }

    private fun send(type: Byte, payload: ByteArray) {
        if (closed) return
        if (webSender != null) {
            try {
                webSender.invoke(type, payload)
            } catch (_: Throwable) {
            }
        } else {
            sendUdp(device.ip, type, payload)
        }
    }

    private fun startRumblePump() {
        if (rumbleJob != null || closed) return
        rumbleJob = scope.launch {
            var last = 0L
            var lastSendAt = 0L
            while (isActive && !closed) {
                val now = System.currentTimeMillis()
                // 重连中/手柄未就绪时不下发保活包，让控制端的 3s 看门狗触发自动重连并重新握手。
                val h = handle
                if (!reconnecting && h >= 0) {
                    val packed = GamepadInjector.pumpRumble(h)
                    // 震动变化时立即下发；否则每 500ms 发一次作为保活。
                    if (packed != last || now - lastSendAt >= RUMBLE_KEEPALIVE_MS) {
                        last = packed
                        lastSendAt = now
                        val leftRaw = ((packed ushr 16) and 0xFFFF).toInt()
                        val rightRaw = (packed and 0xFFFF).toInt()
                        val left = (leftRaw * 255 + 32767) / 65535
                        val right = (rightRaw * 255 + 32767) / 65535
                        val frame = ServerToClient.newBuilder()
                            .setCompactFrame(
                                CompactFrame.newBuilder().setVibration(
                                    Vibration.newBuilder()
                                        .setLargeMotor(left)
                                        .setSmallMotor(right),
                                ),
                            )
                            .build()
                        send(ControlledHostManager.TYPE_SERVER_TO_CLIENT, frame.toByteArray())
                    }
                }
                delay(8)
            }
        }
    }
}
