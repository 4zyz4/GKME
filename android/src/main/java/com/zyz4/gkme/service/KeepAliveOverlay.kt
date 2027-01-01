package com.zyz4.gkme.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import com.zyz4.gkme.log.GkLog as Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * 1×1 透明保活悬浮窗（对齐 gkd-kit/gkd 的 `KeepAliveOverlayCoordinator`）。
 *
 * 前台服务只能让进程停在 `FOREGROUND_SERVICE` 优先级，挡不住部分 ROM 的「后台暂停 /
 * 冻结」：一旦切到其它应用，被控端的 UDP 收包线程和 Shizuku 转发都会停摆。挂一个
 * `TYPE_APPLICATION_OVERLAY` 窗口后，系统会把该进程当作「有可见窗口」的进程
 * （`hasOverlayUi` → perceptible），既不会被 cached-app freezer 冻结，也更难被低内存
 * 回收，效果比单纯 FGS 更稳。
 *
 * 实现要点（都和 gkd 保持一致）：
 * - 窗口 1×1、窗口级 `alpha = 0`、`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`；
 *   Android 12+ 的「不可信触摸」拦截按窗口 alpha 累计遮挡度，alpha=0 才不会吞掉
 *   下层应用的触摸；
 * - 允许多个前台服务共用（引用计数），最后一路释放时才真正移除；
 * - 悬浮窗权限被撤销或窗口被系统回收后，下次 [acquire] 会自动重建。
 */
// 进程级单例，窗口与 WindowManager 均基于 application context，随进程存活直至移除。
@SuppressLint("StaticFieldLeak")
internal object KeepAliveOverlay {

    private const val TAG = "GKME_KeepAliveOverlay"

    /** 当前持有悬浮窗的调用方（前台服务名）。 */
    private val owners = LinkedHashSet<String>()

    private var view: View? = null
    private var windowManager: WindowManager? = null

    /** 是否已授予「显示在其他应用上层」权限。 */
    fun isPermissionGranted(context: Context): Boolean =
        Settings.canDrawOverlays(context)

    /**
     * 为 [owner] 确保保活悬浮窗已挂载。
     *
     * @return true 表示窗口可用；没有悬浮窗权限或 addView 失败时返回 false，
     *         调用方仍可继续运行（只是退回仅前台服务保活）。
     */
    @Synchronized
    fun acquire(context: Context, owner: String): Boolean {
        val existing = view
        if (existing != null && existing.isAttachedToWindow) {
            owners.add(owner)
            return true
        }
        // 窗口可能已被系统移除（权限被撤销、进程回收后残留状态）：先彻底清理再重挂。
        removeLocked()
        val app = context.applicationContext
        if (!isPermissionGranted(app)) {
            Log.i(TAG, "Overlay permission not granted; skipping keep-alive overlay ($owner)")
            return false
        }
        val wm = app.getSystemService(WindowManager::class.java)
        if (wm == null) {
            Log.w(TAG, "WindowManager unavailable; skipping keep-alive overlay ($owner)")
            return false
        }
        val overlay = View(app)
        val lp = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.START or Gravity.TOP
            x = 0
            y = 0
            // 窗口级 alpha 必须为 0：Android 12+ 按窗口 alpha 累计「不可信悬浮窗」遮挡，
            // 否则下层应用的触摸会被系统丢弃。
            alpha = 0f
            packageName = app.packageName
        }
        return try {
            wm.addView(overlay, lp)
            view = overlay
            windowManager = wm
            owners.add(owner)
            Log.i(TAG, "Keep-alive overlay mounted ($owner)")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to mount keep-alive overlay ($owner): ${t.message}")
            removeLocked()
            false
        }
    }

    /** 释放 [owner] 的引用；没有其它持有者时移除窗口。 */
    @Synchronized
    fun release(owner: String) {
        if (!owners.remove(owner)) return
        if (owners.isEmpty()) removeLocked()
    }

    /** 当前是否已挂载（供界面展示与诊断）。 */
    @Synchronized
    fun isAttached(): Boolean = view?.isAttachedToWindow == true

    @Synchronized
    fun isAttachedTo(owner: String): Boolean =
        owner in owners && view?.isAttachedToWindow == true

    @Synchronized
    private fun removeLocked() {
        val wm = windowManager
        val v = view
        if (wm != null && v != null) {
            runCatching { wm.removeView(v) }
                .onFailure { Log.w(TAG, "Failed to remove keep-alive overlay: ${it.message}") }
        }
        view = null
        windowManager = null
    }
}
