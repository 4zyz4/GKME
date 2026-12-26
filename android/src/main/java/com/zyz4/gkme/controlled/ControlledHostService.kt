package com.zyz4.gkme.controlled

import com.zyz4.gkme.i18n.AppLocale
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.zyz4.gkme.log.GkLog as Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.zyz4.gkme.R
import com.zyz4.gkme.service.KeepAliveOverlay
import com.zyz4.gkme.web.WebServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 被控端前台服务：以常驻通知持有 [ControlledHostManager] 的生命周期，避免熄屏或
 * 切到后台后被系统杀进程。[ControlledActivity] 只负责界面展示，离开页面后服务
 * 继续监听控制端；用户可通过通知的“停止”操作结束。
 *
 * 保活分两层：
 * - `specialUse` 前台服务：把进程钉在 `FOREGROUND_SERVICE` 优先级；
 * - 1×1 透明悬浮窗（[KeepAliveOverlay]，对齐 gkd 的做法）：让进程带上可见窗口，
 *   从 `cached` 提升到 `perceptible`，避免部分 ROM 在切到其它应用时把进程“暂停”/冻结。
 *   没有悬浮窗权限时自动退回仅前台服务。
 */
class ControlledHostService : Service() {

    companion object {
        private const val TAG = "GKME_ControlledHost"
        private const val KEEP_ALIVE_OWNER = "controlled_host"

        const val ACTION_STOP = "com.zyz4.gkme.action.STOP_CONTROLLED"
        private const val CHANNEL_ID = "controlled_mode"
        private const val NOTIFICATION_ID = 4102

        /** 启动（或确认）被控端前台服务；重复调用会重新确保保活悬浮窗已挂载。 */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, ControlledHostService::class.java),
                )
            } catch (t: Throwable) {
                // Android 12+ 在后台可能拒绝启动前台服务；已有实例时忽略即可。
                Log.w(TAG, "Failed to start controlled host service: ${t.message}")
            }
        }

        /** 停止前台服务并结束被控端主机。 */
        fun stop(context: Context) {
            context.stopService(Intent(context, ControlledHostService::class.java))
        }
    }

    private var scope: CoroutineScope? = null
    private var notifyJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        enterForeground(ControlledHostManager.state.value.statusText)
        // 悬浮窗保活：权限缺失/挂载失败时返回 false，此时仍保留前台服务。
        val overlayReady = KeepAliveOverlay.acquire(this, KEEP_ALIVE_OWNER)
        Log.i(TAG, "Entering foreground, overlay=$overlayReady")
        // 进程被系统重建时 Activity 可能尚未创建，这里兜底初始化 Shizuku 环境。
        GamepadInjector.init(this)
        GamepadInjector.ensureBound()
        ControlledHostManager.start()
        WebServer.start(this)
        startNotificationUpdates()
        return START_STICKY
    }

    /**
     * 用显式的前台服务类型进入前台。
     *
     * 两参数 `startForeground()` 在部分 ROM 上会丢掉 manifest 里的 `specialUse` 类型，
     * 少数场景还会直接抛异常把进程打回 cached；这里显式传类型并兜底，保证服务本身
     * 至少不会因为进入前台失败而崩溃。
     */
    private fun enterForeground(statusText: String) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(statusText), type)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to enter foreground: ${t.message}")
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 从最近任务划掉页面后继续监听控制端；顺便重新确认悬浮窗仍然挂着。
        super.onTaskRemoved(rootIntent)
        KeepAliveOverlay.acquire(this, KEEP_ALIVE_OWNER)
        Log.i(TAG, "Task removed; keeping service alive")
    }

    override fun onDestroy() {
        KeepAliveOverlay.release(KEEP_ALIVE_OWNER)
        notifyJob?.cancel()
        notifyJob = null
        scope?.cancel()
        scope = null
        WebServer.stop()
        ControlledHostManager.stop()
        super.onDestroy()
    }

    private fun startNotificationUpdates() {
        if (notifyJob != null) return
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = s
        notifyJob = s.launch {
            ControlledHostManager.state.collect { st ->
                val manager = getSystemService(NotificationManager::class.java) ?: return@collect
                manager.notify(NOTIFICATION_ID, buildNotification(st.statusText))
            }
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.i18n_controlled_mode_5bf179),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.i18n_persistent_notification_while_controlled)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(statusText: String): Notification {
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, ControlledActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            piFlags,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ControlledHostService::class.java).setAction(ACTION_STOP),
            piFlags,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.i18n_gkme_controlled_mode_is_running))
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_home)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(contentIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.i18n_stop), stopIntent)
            .build()
    }
}
