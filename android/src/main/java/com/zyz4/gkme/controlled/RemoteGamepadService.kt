package com.zyz4.gkme.controlled

import android.content.Context
import android.os.Process
import com.zyz4.gkme.log.GkLog as Log
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 运行在 Shizuku UserService 进程中的虚拟手柄服务。
 *
 * 该进程以 shell(uid 2000) 或 root 身份运行，因此可以打开 /dev/uinput 与 /dev/uhid。
 * Shizuku v13 会优先使用带 [Context] 参数的构造器。
 *
 * 支持两种后端：
 *  - [BACKEND_UINPUT]：伪装成 Xbox One S 的 Linux input 设备（带内核 FF 震动）。
 *  - [BACKEND_UHID]：用真实 HID 报告描述符创建 DS4 / DualSense / Switch Pro。
 */
class RemoteGamepadService @JvmOverloads constructor(
    @Suppress("unused") private val context: Context? = null,
) : IGamepadService.Stub() {

    companion object {
        private const val TAG = "GKME_RemoteGamepad"

        const val BACKEND_UINPUT = 0
        const val BACKEND_UHID = 1

        /** 每次 native 读取最多编码的事件数（与 native 的 EVDEV_MAX_EVENTS 一致）。 */
        private const val EVDEV_BATCH_EVENTS = 64

        /** poll 超时：有事件时立即返回，空闲时每 100ms 唤醒一次以便停止线程。 */
        private const val EVDEV_POLL_TIMEOUT_MS = 100
    }

    /** 一路虚拟手柄：原生层的设备 fd、后端与震动开关。 */
    private data class GamepadHandle(val fd: Int, val backend: Int, val rumbleEnabled: Boolean)

    /**
     * 当前进程内的全部虚拟手柄，句柄由 [nextHandle] 递增分配。
     * 原生层按 fd 维护设备表，因此多路手柄可以共存于同一个用户服务进程。
     */
    private val gamepads = HashMap<Int, GamepadHandle>()
    private val nextHandle = AtomicInteger(1)

    private val kbdFd = AtomicInteger(-1)
    private val mouseFd = AtomicInteger(-1)
    private val touchpadFd = AtomicInteger(-1)
    private val lock = Any()

    /** 共享键盘/鼠标各自选定的后端（创建后固定，与手柄后端无关）。 */
    @Volatile
    private var kbdUhid = false

    @Volatile
    private var mouseUhid = false

    /** 后台 evdev 读取线程；每个节点一个线程。 */
    private val evdevLock = Any()
    private val evdevReaders = ArrayList<EvdevReader>()

    @Volatile
    private var lastError: String? = null

    override fun createGamepad(backend: Int, profile: Int, rumbleEnabled: Boolean): Int {
        if (!RemoteGamepadDevice.isLoaded()) {
            lastError = "Failed to load native library: ${RemoteGamepadDevice.loadError()}"
            Log.e(TAG, lastError!!)
            return -19 // -ENODEV
        }
        synchronized(lock) {
            val f = if (backend == BACKEND_UHID) {
                RemoteGamepadDevice.nativeCreateUhid(profile, if (rumbleEnabled) 1 else 0)
            } else {
                RemoteGamepadDevice.nativeCreate(if (rumbleEnabled) 1 else 0)
            }
            if (f < 0) {
                lastError = if (backend == BACKEND_UHID) {
                    "Failed to create virtual gamepad via /dev/uhid (errno=${-f})"
                } else {
                    "Failed to open /dev/uinput (errno=${-f})"
                }
                Log.e(TAG, lastError!!)
                return f
            }
            val handle = nextHandle.getAndIncrement()
            gamepads[handle] = GamepadHandle(f, backend, rumbleEnabled)
            Log.i(TAG, "Virtual gamepad created, handle=$handle backend=$backend profile=$profile fd=$f")
            return handle
        }
    }

    override fun updateGamepad(
        handle: Int,
        buttons: Int,
        leftTrigger: Int,
        rightTrigger: Int,
        leftX: Int,
        leftY: Int,
        rightX: Int,
        rightY: Int,
        gyroX: Float,
        gyroY: Float,
        gyroZ: Float,
        accelX: Float,
        accelY: Float,
        accelZ: Float,
        touches: IntArray?,
    ) {
        if (!RemoteGamepadDevice.isLoaded()) return
        val dev = synchronized(lock) { gamepads[handle] } ?: return
        try {
            if (dev.backend == BACKEND_UHID) {
                RemoteGamepadDevice.nativeWriteUhid(
                    dev.fd, buttons, leftTrigger, rightTrigger, leftX, leftY, rightX, rightY,
                    gyroX, gyroY, gyroZ, accelX, accelY, accelZ, touches,
                )
            } else {
                RemoteGamepadDevice.nativeWrite(
                    dev.fd, buttons, leftTrigger, rightTrigger, leftX, leftY, rightX, rightY,
                )
            }
        } catch (t: Throwable) {
            Log.e(TAG, "nativeWrite failed, handle=$handle", t)
            lastError = t.message
        }
    }

    override fun pumpRumbleGamepad(handle: Int): Long {
        if (!RemoteGamepadDevice.isLoaded()) return 0L
        val dev = synchronized(lock) { gamepads[handle] } ?: return 0L
        if (!dev.rumbleEnabled) return 0L
        return try {
            if (dev.backend == BACKEND_UHID) {
                RemoteGamepadDevice.nativeRumbleUhid(dev.fd)
            } else {
                RemoteGamepadDevice.nativeRumble(dev.fd)
            }
        } catch (_: Throwable) {
            0L
        }
    }

    override fun releaseGamepad(handle: Int) {
        val dev = synchronized(lock) { gamepads.remove(handle) } ?: return
        if (!RemoteGamepadDevice.isLoaded()) return
        try {
            if (dev.backend == BACKEND_UHID) {
                RemoteGamepadDevice.nativeDestroyUhid(dev.fd)
            } else {
                RemoteGamepadDevice.nativeDestroy(dev.fd)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "nativeDestroy failed, handle=$handle", t)
        }
        Log.i(TAG, "Virtual gamepad destroyed, handle=$handle fd=${dev.fd}")
    }

    override fun releaseAllGamepads() {
        val handles = synchronized(lock) { gamepads.keys.toList() }
        for (handle in handles) releaseGamepad(handle)
    }

    override fun createKeyboard(uhid: Boolean): Int {
        if (!RemoteGamepadDevice.isLoaded()) {
            lastError = "Failed to load native library: ${RemoteGamepadDevice.loadError()}"
            Log.e(TAG, lastError!!)
            return -19 // -ENODEV
        }
        synchronized(lock) {
            if (kbdFd.get() >= 0) return 0
            val f = if (uhid) {
                RemoteGamepadDevice.nativeCreateKeyboardUhid()
            } else {
                RemoteGamepadDevice.nativeCreateKeyboard()
            }
            if (f < 0) {
                lastError = "Failed to create virtual keyboard (errno=${-f})"
                Log.e(TAG, lastError!!)
                return f
            }
            kbdUhid = uhid
            kbdFd.set(f)
            Log.i(TAG, "Virtual keyboard created, uhid=$uhid fd=$f")
            return 0
        }
    }

    override fun updateKeyboard(modifiers: Int, usages: IntArray?) {
        val f = kbdFd.get()
        if (f < 0 || !RemoteGamepadDevice.isLoaded()) return
        try {
            if (kbdUhid) {
                RemoteGamepadDevice.nativeWriteKeyboardUhid(f, modifiers, usages ?: IntArray(0))
            } else {
                RemoteGamepadDevice.nativeWriteKeyboard(f, modifiers, usages ?: IntArray(0))
            }
        } catch (t: Throwable) {
            Log.e(TAG, "nativeWriteKeyboard failed", t)
            lastError = t.message
        }
    }

    override fun createMouse(uhid: Boolean): Int {
        if (!RemoteGamepadDevice.isLoaded()) {
            lastError = "Failed to load native library: ${RemoteGamepadDevice.loadError()}"
            Log.e(TAG, lastError!!)
            return -19 // -ENODEV
        }
        synchronized(lock) {
            if (mouseFd.get() >= 0) return 0
            val f = if (uhid) {
                RemoteGamepadDevice.nativeCreateMouseUhid()
            } else {
                RemoteGamepadDevice.nativeCreateMouse()
            }
            if (f < 0) {
                lastError = "Failed to create virtual mouse (errno=${-f})"
                Log.e(TAG, lastError!!)
                return f
            }
            mouseUhid = uhid
            mouseFd.set(f)
            Log.i(TAG, "Virtual mouse created, uhid=$uhid fd=$f")
            return 0
        }
    }

    override fun updateMouse(dx: Int, dy: Int, wheel: Int, pan: Int, buttons: Int) {
        val f = mouseFd.get()
        if (f < 0 || !RemoteGamepadDevice.isLoaded()) return
        try {
            if (mouseUhid) {
                RemoteGamepadDevice.nativeWriteMouseUhid(f, dx, dy, wheel, pan, buttons)
            } else {
                RemoteGamepadDevice.nativeWriteMouse(f, dx, dy, wheel, pan, buttons)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "nativeWriteMouse failed", t)
            lastError = t.message
        }
    }

    override fun createPrecisionTouchpad(): Int {
        if (!RemoteGamepadDevice.isLoaded()) {
            lastError = "Failed to load native library: ${RemoteGamepadDevice.loadError()}"
            Log.e(TAG, lastError!!)
            return -19 // -ENODEV
        }
        synchronized(lock) {
            if (touchpadFd.get() >= 0) return 0
            val f = RemoteGamepadDevice.nativeCreateTouchpadUhid()
            if (f < 0) {
                lastError = "Failed to create precision touchpad via /dev/uhid (errno=${-f})"
                Log.e(TAG, lastError!!)
                return f
            }
            touchpadFd.set(f)
            Log.i(TAG, "Precision touchpad created, fd=$f")
            return 0
        }
    }

    override fun updatePrecisionTouchpad(buttons: Int, contacts: IntArray?) {
        val f = touchpadFd.get()
        if (f < 0 || !RemoteGamepadDevice.isLoaded()) return
        try {
            RemoteGamepadDevice.nativeWriteTouchpadUhid(f, buttons, contacts ?: IntArray(0))
        } catch (t: Throwable) {
            Log.e(TAG, "nativeWriteTouchpad failed", t)
            lastError = t.message
        }
    }

    override fun releasePrecisionTouchpad() {
        synchronized(lock) {
            val f = touchpadFd.getAndSet(-1)
            if (f >= 0 && RemoteGamepadDevice.isLoaded()) {
                try {
                    RemoteGamepadDevice.nativeDestroyUhid(f)
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed to destroy precision touchpad", t)
                }
                Log.i(TAG, "Precision touchpad destroyed, fd=$f")
            }
        }
    }

    override fun releaseKeyboardMouse() {
        synchronized(lock) {
            val kbdWasUhid = kbdUhid
            val k = kbdFd.getAndSet(-1)
            if (k >= 0 && RemoteGamepadDevice.isLoaded()) {
                try {
                    if (kbdWasUhid) {
                        RemoteGamepadDevice.nativeDestroyUhidInput(k)
                    } else {
                        RemoteGamepadDevice.nativeDestroyInput(k)
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed to destroy keyboard", t)
                }
                Log.i(TAG, "Virtual keyboard destroyed, fd=$k")
            }
            val mouseWasUhid = mouseUhid
            val m = mouseFd.getAndSet(-1)
            if (m >= 0 && RemoteGamepadDevice.isLoaded()) {
                try {
                    if (mouseWasUhid) {
                        RemoteGamepadDevice.nativeDestroyUhidInput(m)
                    } else {
                        RemoteGamepadDevice.nativeDestroyInput(m)
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed to destroy mouse", t)
                }
                Log.i(TAG, "Virtual mouse destroyed, fd=$m")
            }
        }
    }

    override fun releaseAll() {
        releaseAllGamepads()
        releaseKeyboardMouse()
        releasePrecisionTouchpad()
    }

    /**
     * 以 shell 身份执行 `cmd settings get system <key>`。
     *
     * 用户服务以 shell/root 运行，可以读取 App 进程无权访问的私有设置；
     * 这里只用于本机模式判断系统是否会把手机振动重定向到输入设备（形成回环）。
     */
    override fun readSystemSetting(key: String): String? {
        // 只接受普通设置键名，避免把调用方传入的任意内容拼进命令行。
        if (!key.matches(Regex("[A-Za-z0-9_.]+"))) return null
        return try {
            val process = Runtime.getRuntime()
                .exec(arrayOf("/system/bin/cmd", "settings", "get", "system", key))
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroy()
                return null
            }
            val value = process.inputStream.bufferedReader().use { it.readText() }.trim()
            value.takeIf { it.isNotEmpty() && it != "null" }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to read system setting: $key", t)
            null
        }
    }

    // ── 保活授权（shell 直接写 appops / deviceidle） ──────────

    /**
     * 把本应用加入「显示在其他应用上层」白名单。
     *
     * 用户服务以 shell/root 身份运行，可直接执行 `appops`，因此不需要用户再去系统设置
     * 手动打开悬浮窗权限。
     */
    override fun grantOverlayPermission(packageName: String?): Int {
        if (!isValidPackageName(packageName)) return -22 // -EINVAL
        // 统一走 `cmd appops`：Android 8+ 各 ROM 均提供该入口；个别设备上 cmd 不可用时
        // 再退回 appops 二进制。
        val direct = runCommand(
            "/system/bin/cmd", "appops", "set", packageName!!, "SYSTEM_ALERT_WINDOW", "allow",
        )
        if (direct == 0) return 0
        val legacy = runCommand(
            "/system/bin/appops", "set", packageName, "SYSTEM_ALERT_WINDOW", "allow",
        )
        return if (legacy == 0) 0 else direct
    }

    /**
     * 把本应用加入电池优化白名单（DeviceIdle）。
     *
     * 先试 `cmd deviceidle whitelist +pkg`，失败再退回 `dumpsys deviceidle whitelist +pkg`。
     */
    override fun whitelistBatteryOptimization(packageName: String?): Int {
        if (!isValidPackageName(packageName)) return -22 // -EINVAL
        val plus = "+$packageName"
        val direct = runCommand("/system/bin/cmd", "deviceidle", "whitelist", plus)
        if (direct == 0) return 0
        val legacy = runCommand("/system/bin/dumpsys", "deviceidle", "whitelist", plus)
        return if (legacy == 0) 0 else direct
    }

    /** 只接受标准包名，避免把调用方传入的任意内容拼进命令行。 */
    private fun isValidPackageName(packageName: String?): Boolean =
        packageName != null && packageName.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))

    /** 直接 exec 一个系统命令（不经过 shell），返回退出码；超时/异常返回负数。 */
    private fun runCommand(vararg args: String): Int = try {
        val process = Runtime.getRuntime().exec(args)
        if (!process.waitFor(3, TimeUnit.SECONDS)) {
            process.destroy()
            -110 // -ETIMEDOUT
        } else {
            // 读空 stdout/stderr，避免缓冲区写满导致子进程阻塞。
            process.inputStream.bufferedReader().use { it.readText() }
            process.errorStream.bufferedReader().use { it.readText() }
            val code = process.exitValue()
            if (code != 0) Log.w(TAG, "Command failed ($code): ${args.joinToString(" ")}")
            code
        }
    } catch (t: Throwable) {
        Log.w(TAG, "Command error: ${args.joinToString(" ")}", t)
        -1
    }

    // ── evdev 后台实体手柄采集 ─────────────────────────────
    override fun listEvdevDevices(): Array<String>? {
        if (!RemoteGamepadDevice.isLoaded()) {
            lastError = "Failed to load native library: ${RemoteGamepadDevice.loadError()}"
            return null
        }
        return try {
            RemoteGamepadDevice.nativeEvdevList()
        } catch (t: Throwable) {
            Log.e(TAG, "nativeEvdevList failed", t)
            lastError = t.message
            null
        }
    }

    override fun startEvdevCapture(listener: IEvdevListener?, paths: Array<String>?): Int {
        if (!RemoteGamepadDevice.isLoaded()) return -19 // -ENODEV
        if (listener == null || paths == null || paths.isEmpty()) return -22 // -EINVAL
        synchronized(evdevLock) {
            stopEvdevCaptureLocked()
            var started = 0
            var lastError = 0
            for (path in paths) {
                // 只接受 /dev/input/eventN，避免调用方传入任意路径。
                if (!path.matches(Regex("/dev/input/event\\d+"))) {
                    lastError = -22
                    continue
                }
                val deviceFd = try {
                    RemoteGamepadDevice.nativeEvdevOpen(path)
                } catch (t: Throwable) {
                    Log.e(TAG, "nativeEvdevOpen failed: $path", t)
                    -1
                }
                if (deviceFd < 0) {
                    lastError = deviceFd
                    Log.w(TAG, "Unable to open evdev node $path (errno=${-deviceFd})")
                    continue
                }
                val reader = EvdevReader(path, deviceFd, listener)
                evdevReaders.add(reader)
                reader.start()
                started++
            }
            if (started > 0) {
                Log.i(TAG, "evdev capture started: ${paths.joinToString()}")
                return 0
            }
            return if (lastError != 0) lastError else -19
        }
    }

    override fun stopEvdevCapture() {
        synchronized(evdevLock) {
            if (evdevReaders.isEmpty()) return
            stopEvdevCaptureLocked()
            Log.i(TAG, "evdev capture stopped")
        }
    }

    private fun stopEvdevCaptureLocked() {
        if (evdevReaders.isEmpty()) return
        for (reader in evdevReaders) reader.stopReading()
        for (reader in evdevReaders) {
            try {
                reader.join(300)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        evdevReaders.clear()
    }

    /** 单个节点的读取线程：poll 等待事件，批量回传给 App。 */
    private class EvdevReader(
        private val path: String,
        private val deviceFd: Int,
        private val listener: IEvdevListener,
    ) : Thread("GKME-Evdev") {

        @Volatile
        private var running = true

        private val buffer = ByteArray(8 * EVDEV_BATCH_EVENTS)

        override fun run() {
            while (running) {
                val read = try {
                    RemoteGamepadDevice.nativeEvdevRead(deviceFd, buffer, EVDEV_POLL_TIMEOUT_MS)
                } catch (t: Throwable) {
                    Log.e(TAG, "nativeEvdevRead failed: $path", t)
                    -1
                }
                when {
                    read > 0 -> {
                        val data = buffer.copyOf(read)
                        try {
                            listener.onEvents(path, data)
                        } catch (_: Throwable) {
                            // App 进程已退出或 Binder 断开：结束本线程。
                            running = false
                        }
                    }
                    read < 0 -> {
                        try {
                            listener.onCaptureError(path, read)
                        } catch (_: Throwable) {
                        }
                        break
                    }
                }
            }
            RemoteGamepadDevice.nativeEvdevClose(deviceFd)
        }

        fun stopReading() {
            running = false
        }
    }

    override fun exitService() {
        stopEvdevCapture()
        releaseAll()
        // Shizuku 约定：用户服务进程不会被自动杀死，需要自行退出。
        Process.killProcess(Process.myPid())
    }
}
