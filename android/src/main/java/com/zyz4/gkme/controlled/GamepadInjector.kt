package com.zyz4.gkme.controlled

import com.zyz4.gkme.R
import com.zyz4.gkme.i18n.AppStrings
import android.content.Context
import com.zyz4.gkme.log.GkLog as Log
import com.zyz4.gkme.input.SdlNative
import com.zyz4.gkme.input.VirtualGamepad
import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.proto.GamepadInput
import java.util.concurrent.atomic.AtomicInteger

/**
 * App 侧对 Shizuku UserService 的封装：负责把虚拟设备状态转发到用户服务进程。
 *
 * 授权/绑定的通用逻辑在 [ShizukuServiceBinding] 中（单独文件）；本文件只保留手柄相关状态。
 * 只有在 Shizuku 运行且已授权、并且用户服务成功打开 /dev/uinput 后，[ensureReady] 才返回 true。
 *
 * 设备分两类：
 *  - **虚拟手柄**按句柄创建：本机模式持有 [localHandle]，被控端每一路控制端各自持有一个
 *    句柄（见 [createRemoteGamepad]），互不影响；
 *  - **虚拟键盘/鼠标与精确触摸板**全进程共享一套：本机模式与 [RemoteHidHub] 都写同一对设备，
 *    被控端多台手机时由 hub 合并输入后提交。
 */
object GamepadInjector {

    private const val TAG = "GKME_GamepadInjector"

    /** 精确触摸板描述符最多 5 个触点。 */
    private const val MAX_PRECISION_CONTACTS = 5

    /** AIDL `createGamepad` 的 uhid 后端 id（与 VirtualGamepadType.nativeBackend 对应）。 */
    private const val BACKEND_UHID = 1

    /** 共享设备创建失败后的重试间隔（对齐 GKME-Windows 的 10s 退避）。 */
    private const val HID_RETRY_DELAY_MS = 10_000L

    /**
     * 系统设置：为 1 时系统振动器的输出会被重定向到支持震动的输入设备；
     * 若本机再用系统振动器转发虚拟手柄震动，会形成回环。
     */
    private const val SYSTEM_VIBRATE_INPUT_DEVICES = "vibrate_input_devices"

    const val SHIZUKU_PACKAGE = ShizukuServiceBinding.SHIZUKU_PACKAGE
    const val SHIZUKU_DOWNLOAD_URL = ShizukuServiceBinding.SHIZUKU_DOWNLOAD_URL

    @Volatile
    var service: IGamepadService? = null
        private set

    /** 本机模式虚拟手柄句柄；< 0 表示未创建。 */
    @Volatile
    private var localHandle = -1

    /** 当前进程内已创建的全部虚拟手柄数量（本机 + 被控端各路），用于 SDL 排除开关。 */
    private val activeGamepads = AtomicInteger(0)

    @Volatile
    private var lastError: String? = null

    /** 本机模式虚拟手柄的配置，用于判断是否需要重建。 */
    @Volatile
    private var rumbleEnabled = true

    @Volatile
    private var mouseEnabled = true

    /**
     * 系统设置 `vibrate_input_devices` 的状态：true 表示系统会把手机振动器的输出
     * 重定向到支持震动的输入设备（虚拟手柄），此时本机模式不能用系统振动器转发
     * 虚拟手柄的震动，否则会形成回环。null 表示尚未读取；读取失败/无此设置时为 false。
     */
    @Volatile
    private var vibrateInputDevices: Boolean? = null

    /** 系统是否会把手机振动重定向到输入设备；null 表示尚未读取。 */
    val systemVibratesInputDevices: Boolean? get() = vibrateInputDevices

    /** 本机模式当前虚拟手柄后端（0 = uinput，1 = uhid）与 uhid 身份（1 = DS4，2 = DualSense，3 = Switch Pro）。 */
    @Volatile
    private var backend = 0

    @Volatile
    private var profile = 1

    // ── 共享虚拟键盘/鼠标/精确触摸板 ─────────────────────────────

    @Volatile
    private var keyboardCreated = false

    @Volatile
    private var keyboardFailed = false

    @Volatile
    private var keyboardRetryAt = 0L

    /** 共享键盘当前使用的后端；创建后固定，与任一路手柄的后端无关。 */
    @Volatile
    private var keyboardUhid = false

    @Volatile
    private var mouseCreated = false

    @Volatile
    private var mouseFailed = false

    @Volatile
    private var mouseRetryAt = 0L

    @Volatile
    private var mouseUhid = false

    /** 精确触摸板（uhid）的懒创建状态；仅在收到触摸板帧后创建。 */
    @Volatile
    private var touchpadCreated = false

    @Volatile
    private var touchpadFailed = false

    @Volatile
    private var touchpadRetryAt = 0L

    private var binding: ShizukuServiceBinding? = null

    /** 根据当前环境推断用户下一步需要执行的操作。 */
    enum class Action { DOWNLOAD, OPEN, REQUEST_PERMISSION, NONE }

    val binderAlive: Boolean get() = binding?.binderAlive == true
    val permissionGranted: Boolean get() = binding?.permissionGranted == true
    val permissionDenied: Boolean get() = binding?.permissionDenied == true

    /** 用户服务长时间无法连接（疑似 Shizuku 服务状态异常，需重启手机）。 */
    val bindFailed: Boolean get() = binding?.bindFailed == true

    /** 本机模式虚拟手柄是否已创建。 */
    val hasLocalGamepad: Boolean get() = localHandle >= 0

    @Synchronized
    fun init(context: Context) {
        if (binding != null) return
        val b = ShizukuServiceBinding(
            tag = TAG,
            processNameSuffix = "gkme_remote_input",
            serviceClass = RemoteGamepadService::class.java,
            onConnected = { binder ->
                service = IGamepadService.Stub.asInterface(binder)
                // 新进程里没有任何设备：旧句柄全部失效。
                localHandle = -1
                activeGamepads.set(0)
                updateExclusion()
                resetSharedHidState()
                lastError = null
            },
            onDisconnected = {
                service = null
                localHandle = -1
                activeGamepads.set(0)
                updateExclusion()
                resetSharedHidState()
                // 被控端会话持有的句柄随之失效，交由主机端在下次 Hello 时重建。
                ControlledHostManager.onInjectorLost()
            },
        )
        binding = b
        b.init(context)
    }

    fun requestPermission(force: Boolean = false) {
        binding?.requestPermission(force)
    }

    /**
     * 同步当前设置中的虚拟手柄类型（由 ConnectionManager 在设置变化时调用）。
     *
     * 只重建**本机模式**的虚拟手柄（被控端每一路会话在创建时自带类型）。
     * 若虚拟手柄当前已创建，会立即销毁并按新配置重建，保证切换设备类型后及时生效，
     * 无需等到下次 [ensureReady]。
     */
    @Synchronized
    fun configure(backendId: Int, profileId: Int) {
        if (backend == backendId && profile == profileId) return
        backend = backendId
        profile = profileId
        val svc = service
        val handle = localHandle
        if (handle < 0 || svc == null) return
        destroyHandleLocked(svc, handle)
        localHandle = -1
        val h = createHandleLocked(backendId, profileId, rumbleEnabled)
        if (h < 0) {
            lastError = AppStrings.get(R.string.i18n_failed_to_create_virtual_gamepad_code_0, h)
            return
        }
        localHandle = h
        ensureSharedKeyboardMouse(backendId == BACKEND_UHID, mouseEnabled)
        lastError = null
    }

    fun ensureBound() {
        binding?.ensureBound()
    }

    /** Shizuku 监听是否已初始化（[init] 被调用过）。 */
    val isInitialized: Boolean get() = binding != null

    /** 用户服务是否已连接，可用于需要 shell 身份的操作。 */
    fun isServiceConnected(): Boolean = service != null

    // ── 保活授权（由用户服务以 shell 身份执行） ──────────────

    /**
     * 用 Shizuku 直接把本应用加入「显示在其他应用上层」白名单。
     *
     * @return 命令是否执行成功；用户服务未就绪时返回 false，调用方回退到手动授权。
     */
    fun grantOverlayPermission(packageName: String): Boolean {
        val svc = service ?: return false
        return try {
            svc.grantOverlayPermission(packageName) == 0
        } catch (t: Throwable) {
            Log.w(TAG, "grantOverlayPermission failed", t)
            false
        }
    }

    /** 用 Shizuku 直接把本应用加入电池优化白名单。 */
    fun whitelistBatteryOptimization(packageName: String): Boolean {
        val svc = service ?: return false
        return try {
            svc.whitelistBatteryOptimization(packageName) == 0
        } catch (t: Throwable) {
            Log.w(TAG, "whitelistBatteryOptimization failed", t)
            false
        }
    }

    // ── evdev 后台实体手柄采集 ─────────────────────────────

    /** 用户服务是否已连接，可用于 evdev 采集。 */
    fun isEvdevAvailable(): Boolean = service != null

    /** 枚举 /dev/input/event*，返回原生描述串（见 IGamepadService.listEvdevDevices）。 */
    fun listEvdevDevices(): Array<String>? {
        val svc = service ?: return null
        return try {
            svc.listEvdevDevices()
        } catch (t: Throwable) {
            Log.w(TAG, "listEvdevDevices failed", t)
            null
        }
    }

    /** 在用户服务进程中启动指定节点的读取线程。 */
    fun startEvdevCapture(listener: IEvdevListener, paths: Array<String>): Int {
        val svc = service ?: return -19 // -ENODEV
        return try {
            svc.startEvdevCapture(listener, paths)
        } catch (t: Throwable) {
            Log.w(TAG, "startEvdevCapture failed", t)
            -1
        }
    }

    /** 停止全部 evdev 读取线程。 */
    fun stopEvdevCapture() {
        try {
            service?.stopEvdevCapture()
        } catch (_: Throwable) {
        }
    }

    /**
     * 确保 Shizuku 用户服务已连接（不创建任何虚拟设备）。
     *
     * 被控端多路会话共用同一个用户服务：会话各自创建手柄句柄，键鼠/触摸板由
     * [RemoteHidHub] 统一创建。返回 false 表示尚未就绪，调用方应稍后重试。
     */
    fun ensureServiceReady(): Boolean {
        val b = binding
        if (b == null || !b.binderAlive) {
            lastError = AppStrings.get(R.string.i18n_shizuku_not_running)
            return false
        }
        if (!b.permissionGranted) {
            if (b.permissionDenied) {
                lastError = b.lastError ?: AppStrings.get(R.string.i18n_shizuku_permission_denied)
            }
            b.requestPermission()
            return false
        }
        if (service == null) {
            lastError = AppStrings.get(R.string.i18n_starting_shizuku_user_service)
            b.ensureBound()
            return false
        }
        return true
    }

    /**
     * 确保**本机模式**虚拟手柄已就绪。若 Shizuku 未运行/未授权/未绑定，则返回 false
     * 并触发相应流程，调用方可稍后重试。
     *
     * @param rumble 是否允许 [pumpRumble] 读回虚拟手柄的震动数据。
     * @param mouse 是否创建虚拟鼠标（本机/被控模式均为 true）。
     */
    @Synchronized
    fun ensureReady(
        rumble: Boolean = true,
        mouse: Boolean = true,
        backendId: Int = backend,
        profileId: Int = profile,
    ): Boolean {
        if (!ensureServiceReady()) return false
        val svc = service ?: return false
        if (localHandle >= 0) {
            if (rumbleEnabled == rumble && mouseEnabled == mouse &&
                backend == backendId && profile == profileId
            ) {
                return true
            }
            // 配置发生变化（例如切换后端/身份）：只重建本机手柄，共享键鼠保持不变。
            destroyHandleLocked(svc, localHandle)
            localHandle = -1
        }
        rumbleEnabled = rumble
        mouseEnabled = mouse
        backend = backendId
        profile = profileId
        val h = createHandleLocked(backendId, profileId, rumble)
        if (h < 0) {
            lastError = AppStrings.get(R.string.i18n_failed_to_create_virtual_gamepad_code_0, h)
            return false
        }
        localHandle = h
        ensureSharedKeyboardMouse(backendId == BACKEND_UHID, mouse)
        lastError = null
        return true
    }

    /**
     * 为本机模式确保虚拟手柄已存在（供 [com.zyz4.gkme.service.ConnectionManager] 使用），
     * 状态判断与 [ensureReady] 一致。
     */
    fun isReady(): Boolean = binderAlive && permissionGranted && service != null && localHandle >= 0

    // ── 被控端多会话手柄 ──────────────────────────────────────

    /**
     * 为一路被控端会话创建虚拟手柄，返回句柄（>= 0）；失败返回负数。
     * 手柄后端/身份按该会话自己的设置，不影响其它会话。
     */
    @Synchronized
    fun createRemoteGamepad(backendId: Int, profileId: Int, rumble: Boolean = true): Int {
        if (!ensureServiceReady()) return -1
        val h = createHandleLocked(backendId, profileId, rumble)
        if (h < 0) {
            if (lastError == null) {
                lastError = AppStrings.get(R.string.i18n_failed_to_create_virtual_gamepad_code_0, h)
            }
        } else {
            lastError = null
        }
        return h
    }

    /** 写入一路被控端手柄。句柄无效（会话已释放/超时）时静默丢弃。 */
    fun updateGamepad(handle: Int, input: GamepadInput) {
        if (handle < 0) return
        val svc = service ?: return
        // 数字扳机只在 buttons 里置位（bit6/7）而不发扳机数值，这里按电脑端
        // GamepadSession 的逻辑回退：数值为 0 但对应位按下时按 255 处理。
        val buttons = input.buttons.toInt()
        val leftTrigger = if (input.leftTrigger > 0) {
            input.leftTrigger
        } else if (buttons and GamepadState.LT != 0) {
            255
        } else {
            0
        }
        val rightTrigger = if (input.rightTrigger > 0) {
            input.rightTrigger
        } else if (buttons and GamepadState.RT != 0) {
            255
        } else {
            0
        }
        try {
            svc.updateGamepad(
                handle,
                toXInputButtons(input),
                leftTrigger,
                rightTrigger,
                input.leftStickX,
                input.leftStickY,
                input.rightStickX,
                input.rightStickY,
                input.gyroX,
                input.gyroY,
                input.gyroZ,
                input.accelX,
                input.accelY,
                input.accelZ,
                buildTouches(input),
            )
        } catch (_: Throwable) {
        }
    }

    /** 销毁一路被控端手柄（只影响该会话）。 */
    fun releaseRemoteGamepad(handle: Int) {
        if (handle < 0) return
        val svc = service ?: return
        destroyHandle(svc, handle)
    }

    /** 释放本机模式虚拟手柄；共享键鼠在没有其它使用者时一并销毁。 */
    fun releaseLocal() {
        val svc = service
        synchronized(this) {
            if (localHandle >= 0) {
                if (svc != null) destroyHandleLocked(svc, localHandle)
                else activeGamepads.updateAndGet { c -> (c - 1).coerceAtLeast(0) }
                localHandle = -1
                updateExclusion()
            }
        }
        if (!RemoteHidHub.hasSources) releaseSharedHid()
    }

    /** 读取系统设置 `vibrate_input_devices`，用于本机模式决定是否把虚拟手柄的震动
     *  转发到手机/实体手柄。 */
    fun refreshSystemVibrateInputDevices() {
        val raw = try {
            service?.readSystemSetting(SYSTEM_VIBRATE_INPUT_DEVICES)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to read vibrate_input_devices", t)
            null
        }
        vibrateInputDevices = raw == "1"
    }

    // ── 设备状态 ──────────────────────────────────────────────

    private fun createHandleLocked(backendId: Int, profileId: Int, rumble: Boolean): Int {
        val svc = service ?: return -19 // -ENODEV
        val handle = try {
            svc.createGamepad(backendId, profileId, rumble)
        } catch (t: Throwable) {
            lastError = AppStrings.get(R.string.i18n_virtual_gamepad_creation_error_0, t.message)
            return -1
        }
        if (handle < 0) return handle
        activeGamepads.incrementAndGet()
        updateExclusion()
        return handle
    }

    private fun destroyHandleLocked(svc: IGamepadService, handle: Int) {
        try {
            svc.releaseGamepad(handle)
        } catch (_: Throwable) {
        }
        activeGamepads.updateAndGet { c -> (c - 1).coerceAtLeast(0) }
        updateExclusion()
    }

    private fun destroyHandle(svc: IGamepadService, handle: Int) {
        synchronized(this) { destroyHandleLocked(svc, handle) }
    }

    /**
     * 更新“隐藏 GKME 自身虚拟手柄”的开关。
     *
     * SDL 会改写设备名，且 uhid 手柄复用真实手柄的 vendor/product，所以排除只能按
     * vendor/product，且仅在虚拟手柄确实运行时启用，避免隐藏同型号的真实手柄。
     * 多路手柄同时存在时保持启用，直到最后一路销毁。
     */
    private fun updateExclusion() {
        val active = activeGamepads.get() > 0
        try {
            VirtualGamepad.virtualGamepadActive = active
            SdlNative.nativeSetVirtualGamepadExclusion(active)
        } catch (_: Throwable) {
        }
    }

    // ── 共享虚拟键盘/鼠标/触摸板 ──────────────────────────────

    /** 共享设备是否可供被控端使用（键盘已创建）。 */
    val sharedKeyboardReady: Boolean get() = keyboardCreated

    /**
     * 确保共享虚拟键盘与鼠标已创建。
     *
     * 后端在第一次创建时确定并固定：本机模式切到被控端时两边的后端可能不同，
     * 但没有远端会话占用且后端变化时会重建，避免句柄与设备后端错配。
     *
     * @return 键盘是否可用（鼠标失败不影响返回值，与电脑端一致）。
     */
    @Synchronized
    fun ensureSharedKeyboardMouse(uhid: Boolean, mouse: Boolean = true): Boolean {
        val svc = service ?: return false
        if ((keyboardCreated || mouseCreated) && keyboardUhid != uhid && !RemoteHidHub.hasSources) {
            releaseSharedHidLocked(svc)
        }
        val now = System.currentTimeMillis()
        if (!keyboardCreated && (!keyboardFailed || now >= keyboardRetryAt)) {
            keyboardFailed = false
            val r = try {
                svc.createKeyboard(uhid)
            } catch (_: Throwable) {
                -1
            }
            if (r == 0) {
                keyboardUhid = uhid
                keyboardCreated = true
            } else {
                keyboardFailed = true
                keyboardRetryAt = now + HID_RETRY_DELAY_MS
                Log.w(TAG, "Failed to create shared virtual keyboard: $r")
            }
        }
        if (mouse && !mouseCreated && (!mouseFailed || now >= mouseRetryAt)) {
            mouseFailed = false
            val r = try {
                svc.createMouse(uhid)
            } catch (_: Throwable) {
                -1
            }
            if (r == 0) {
                mouseUhid = uhid
                mouseCreated = true
            } else {
                mouseFailed = true
                mouseRetryAt = now + HID_RETRY_DELAY_MS
                Log.w(TAG, "Failed to create shared virtual mouse: $r")
            }
        }
        return keyboardCreated
    }

    /** 确保共享精确触摸板存在；失败后按 10s 退避重试。 */
    @Synchronized
    fun ensureSharedTouchpad(): Boolean {
        val svc = service ?: return false
        if (touchpadCreated) return true
        val now = System.currentTimeMillis()
        if (touchpadFailed && now < touchpadRetryAt) return false
        touchpadFailed = false
        val r = try {
            svc.createPrecisionTouchpad()
        } catch (_: Throwable) {
            -1
        }
        if (r == 0) {
            touchpadCreated = true
            return true
        }
        touchpadFailed = true
        touchpadRetryAt = now + HID_RETRY_DELAY_MS
        Log.w(TAG, "Failed to create shared precision touchpad: $r")
        return false
    }

    /** 提交一帧合并后的键盘全量状态。 */
    fun submitKeyboard(modifiers: Int, usages: IntArray) {
        if (!keyboardCreated) return
        val svc = service ?: return
        try {
            svc.updateKeyboard(modifiers, usages)
        } catch (_: Throwable) {
        }
    }

    /** 提交一帧合并后的鼠标状态（相对位移 + 滚轮 + 按键）。 */
    fun submitMouse(dx: Int, dy: Int, wheel: Int, pan: Int, buttons: Int) {
        if (!mouseCreated) return
        val svc = service ?: return
        try {
            svc.updateMouse(dx, dy, wheel, pan, buttons)
        } catch (_: Throwable) {
        }
    }

    /** 提交一帧合并后的精确触摸板状态。 */
    fun submitTouchpad(buttons: Int, contacts: IntArray) {
        if (!ensureSharedTouchpad()) return
        val svc = service ?: return
        try {
            svc.updatePrecisionTouchpad(buttons, contacts)
        } catch (_: Throwable) {
        }
    }

    /**
     * 销毁共享键盘/鼠标/精确触摸板。被控端最后一路会话结束、本机模式退出或切换后端时调用。
     */
    @Synchronized
    fun releaseSharedHid() {
        val svc = service
        if (svc != null) releaseSharedHidLocked(svc)
        else resetSharedHidState()
    }

    /** 仅在没有本机模式手柄时释放共享设备（供 [RemoteHidHub] 最后一路会话结束时调用）。 */
    fun releaseSharedHidIfNoLocal() {
        if (localHandle >= 0) return
        releaseSharedHid()
    }

    @Synchronized
    private fun releaseSharedHidLocked(svc: IGamepadService) {
        if (keyboardCreated || mouseCreated) {
            try {
                svc.releaseKeyboardMouse()
            } catch (_: Throwable) {
            }
        }
        if (touchpadCreated) {
            try {
                svc.releasePrecisionTouchpad()
            } catch (_: Throwable) {
            }
        }
        resetSharedHidState()
    }

    private fun resetSharedHidState() {
        keyboardCreated = false
        keyboardFailed = false
        keyboardRetryAt = 0L
        keyboardUhid = false
        mouseCreated = false
        mouseFailed = false
        mouseRetryAt = 0L
        mouseUhid = false
        touchpadCreated = false
        touchpadFailed = false
        touchpadRetryAt = 0L
    }

    // ── 本机模式输入 ─────────────────────────────────────────

    /** 本机模式：把一帧完整输入写入本机手柄与共享键鼠/触摸板。 */
    fun update(input: GamepadInput) {
        if (!isReady()) return
        updateGamepad(localHandle, input)
        submitKeyboard(input.keyboardModifiers, input.pressedScanCodesList.toIntArray())
        if (mouseEnabled) {
            submitMouse(
                input.mouseDx,
                input.mouseDy,
                input.mouseWheel,
                input.mousePan,
                input.mouseButtons,
            )
        }
        if (input.hasPrecisionTouchpad()) {
            val frame = input.precisionTouchpad
            val count = minOf(MAX_PRECISION_CONTACTS, frame.contactsCount)
            val contacts = IntArray(count * 3)
            for (i in 0 until count) {
                val c = frame.getContacts(i)
                contacts[i * 3] = c.id
                contacts[i * 3 + 1] = c.x
                contacts[i * 3 + 2] = c.y
            }
            submitTouchpad(frame.buttons, contacts)
        }
    }

    /** 返回高 16 位左马达、低 16 位右马达（0..65535），无震动为 0。 */
    fun pumpRumble(): Long = pumpRumble(localHandle)

    /** 读取指定手柄待回传的震动，高 16 位左、低 16 位右。 */
    fun pumpRumble(handle: Int): Long {
        if (handle < 0) return 0L
        val svc = service ?: return 0L
        return try {
            svc.pumpRumbleGamepad(handle)
        } catch (_: Throwable) {
            0L
        }
    }

    fun statusText(): String {
        val b = binding ?: return AppStrings.get(R.string.i18n_shizuku_not_running)
        return when {
            !b.binderAlive -> AppStrings.get(R.string.i18n_shizuku_not_running)
            !b.permissionGranted ->
                if (b.permissionDenied) (b.lastError ?: AppStrings.get(R.string.i18n_shizuku_permission_denied)) else AppStrings.get(R.string.i18n_shizuku_not_authorized)
            service == null -> if (b.bindFailed) {
                ShizukuServiceBinding.BIND_FAILED_MESSAGE
            } else {
                AppStrings.get(R.string.i18n_starting_shizuku_user_service)
            }
            lastError != null -> lastError!!
            localHandle >= 0 -> AppStrings.get(R.string.i18n_virtual_gamepad_is_ready)
            else -> AppStrings.get(R.string.i18n_creating_virtual_gamepad)
        }
    }

    fun lastErrorMessage(): String? = lastError

    /** 推断用户下一步操作：下载 / 打开 Shizuku / 申请授权 / 无需操作。 */
    fun requiredAction(context: Context): Action = when (binding?.requiredAction(context)) {
        ShizukuServiceBinding.Action.DOWNLOAD -> Action.DOWNLOAD
        ShizukuServiceBinding.Action.OPEN -> Action.OPEN
        ShizukuServiceBinding.Action.REQUEST_PERMISSION -> Action.REQUEST_PERMISSION
        else -> Action.NONE
    }

    fun isShizukuInstalled(context: Context): Boolean =
        ShizukuServiceBinding.isShizukuInstalled(context)

    /** 打开 Shizuku；未安装时回退到下载页。 */
    fun openShizuku(context: Context) = ShizukuServiceBinding.openShizuku(context)

    fun openDownloadPage(context: Context) = ShizukuServiceBinding.openDownloadPage(context)

    fun destroy() {
        binding?.detach()
        binding = null
        service = null
        localHandle = -1
        activeGamepads.set(0)
        updateExclusion()
        rumbleEnabled = true
        mouseEnabled = true
        resetSharedHidState()
    }

    /**
     * 把 [GamepadInput] 的触摸板数据编码为 native 需要的格式：最多 2 个触点，
     * 每点 4 个 int [id, x, y, active]（x/y 为 0..1919/0..942）。仅 DS4/DualSense
     * 使用该数据。
     */
    private fun buildTouches(input: GamepadInput): IntArray {
        val list = input.touchesList
        val arr = IntArray(8)
        for (i in 0 until minOf(2, list.size)) {
            val tp = list[i]
            arr[i * 4] = tp.id
            arr[i * 4 + 1] = tp.x
            arr[i * 4 + 2] = tp.y
            arr[i * 4 + 3] = if (tp.active) 1 else 0
        }
        return arr
    }

    /** 把 GKME 的按键位布局翻译成 XInput wButtons 掩码（含十字键低 4 位）。 */
    private fun toXInputButtons(input: GamepadInput): Int {
        val b = input.buttons.toInt()
        var x = 0
        if (b and GamepadState.A != 0) x = x or 0x1000
        if (b and GamepadState.B != 0) x = x or 0x2000
        if (b and GamepadState.X != 0) x = x or 0x4000
        if (b and GamepadState.Y != 0) x = x or 0x8000
        if (b and GamepadState.LB != 0) x = x or 0x0100
        if (b and GamepadState.RB != 0) x = x or 0x0200
        if (b and GamepadState.SELECT != 0) x = x or 0x0020
        if (b and GamepadState.START != 0) x = x or 0x0010
        if (b and GamepadState.L3 != 0) x = x or 0x0040
        if (b and GamepadState.R3 != 0) x = x or 0x0080
        if (b and GamepadState.HOME != 0) x = x or 0x0400
        // 触摸板点击不属于 XInput，用保留位 bit17（0x20000）透传给 native 打包。
        if (b and GamepadState.TOUCHPAD_CLICK != 0) x = x or 0x20000
        // 兼容把十字键编码进 buttons bit12..15 的输入源。
        if (b and GamepadState.DPAD_BIT_UP != 0) x = x or 0x1
        if (b and GamepadState.DPAD_BIT_DOWN != 0) x = x or 0x2
        if (b and GamepadState.DPAD_BIT_LEFT != 0) x = x or 0x4
        if (b and GamepadState.DPAD_BIT_RIGHT != 0) x = x or 0x8
        when (input.dpad) {
            GamepadState.DPAD_UP -> x = x or 0x1
            GamepadState.DPAD_DOWN -> x = x or 0x2
            GamepadState.DPAD_LEFT -> x = x or 0x4
            GamepadState.DPAD_RIGHT -> x = x or 0x8
            GamepadState.DPAD_UP_LEFT -> x = x or 0x5
            GamepadState.DPAD_UP_RIGHT -> x = x or 0x9
            GamepadState.DPAD_DOWN_LEFT -> x = x or 0x6
            GamepadState.DPAD_DOWN_RIGHT -> x = x or 0xA
        }
        return x
    }
}
