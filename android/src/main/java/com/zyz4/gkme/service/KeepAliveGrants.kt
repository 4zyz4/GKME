package com.zyz4.gkme.service

import android.content.Context
import android.os.SystemClock
import com.zyz4.gkme.log.GkLog as Log
import com.zyz4.gkme.controlled.GamepadInjector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 通过 Shizuku（shell 身份的用户服务）直接补齐保活所需的系统授权：
 *
 * - `cmd appops set <pkg> SYSTEM_ALERT_WINDOW allow` → 「显示在其他应用上层」；
 * - `cmd deviceidle whitelist +<pkg>` → 电池优化白名单。
 *
 * 两项都属于「特殊权限 / 系统设置」，普通应用无法自行申请，但 shell 可以直接改。
 * 既然 GKME 已经依赖 Shizuku 跑虚拟手柄，就不再让用户手动进设置页逐项开启：
 * 会话开始时静默尝试，设置页的「后台保活」按钮也会先走这条路径，失败才回退到
 * 系统设置界面。
 */
internal object KeepAliveGrants {

    private const val TAG = "GKME_KeepAliveGrants"

    /** 等待 Shizuku 用户服务连接的最长时间（首次绑定/进程冷启动较慢）。 */
    private const val SERVICE_WAIT_MS = 8_000L

    /** 等待 `GamepadInjector.init` 的最长时间（主界面在首帧后 500ms 才初始化监听）。 */
    private const val INIT_WAIT_MS = 3_000L

    private const val SERVICE_POLL_MS = 250L

    private val lock = Any()

    /**
     * 阻塞调用（务必放在 IO 线程）：用 Shizuku 授予仍然缺失的保活权限。
     *
     * @return 两项权限是否都已就位。Shizuku 未运行/未授权/用户服务起不来时返回 false，
     *         调用方回退到手动流程。
     */
    fun grantMissing(context: Context): Boolean {
        val app = context.applicationContext
        if (KeepAliveSettings.isOptimized(app)) return true
        synchronized(lock) {
            if (!waitForInitialized()) {
                Log.i(TAG, "Shizuku listener not initialized; skipping automatic grant")
                return false
            }
            // 没有 Shizuku 权限时不主动弹窗（后台弹窗体验差），交给界面上的手动入口。
            if (!GamepadInjector.binderAlive || !GamepadInjector.permissionGranted) {
                Log.i(TAG, "Shizuku unavailable; skipping automatic grant")
                return false
            }
            if (!waitForService()) {
                Log.i(TAG, "User service not ready; skipping automatic grant")
                return false
            }
            if (!KeepAliveSettings.isOverlayGranted(app)) {
                GamepadInjector.grantOverlayPermission(app.packageName)
            }
            if (!KeepAliveSettings.isBatteryOptimizationIgnored(app)) {
                GamepadInjector.whitelistBatteryOptimization(app.packageName)
            }
            // 以系统真实状态为准：appops / deviceidle 修改立即生效。
            return KeepAliveSettings.isOptimized(app)
        }
    }

    /** 在 [scope] 的后台线程执行 [grantMissing]，`onFinished` 回到原调度器（通常是主线程）。 */
    fun grantMissingAsync(
        scope: CoroutineScope,
        context: Context,
        onFinished: (granted: Boolean) -> Unit = {},
    ): Job {
        val app = context.applicationContext
        return scope.launch {
            val granted = withContext(Dispatchers.IO) { grantMissing(app) }
            onFinished(granted)
        }
    }

    private fun waitForInitialized(): Boolean {
        if (GamepadInjector.isInitialized) return true
        val deadline = SystemClock.elapsedRealtime() + INIT_WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (GamepadInjector.isInitialized) return true
            try {
                Thread.sleep(100L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return GamepadInjector.isInitialized
    }

    private fun waitForService(): Boolean {
        if (GamepadInjector.isServiceConnected()) return true
        val deadline = SystemClock.elapsedRealtime() + SERVICE_WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            GamepadInjector.ensureBound()
            if (GamepadInjector.isServiceConnected()) return true
            try {
                Thread.sleep(SERVICE_POLL_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return GamepadInjector.isServiceConnected()
    }
}
