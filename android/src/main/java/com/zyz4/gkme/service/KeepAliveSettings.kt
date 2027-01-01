package com.zyz4.gkme.service

import com.zyz4.gkme.R
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.core.net.toUri

/**
 * 保活相关系统能力的查询、状态文案与设置页跳转。
 *
 * 被控端页面（`ControlledActivity`）和主设置「杂项」页共用同一套判断，保证两处显示的
 * 状态和按钮行为一致：悬浮窗授权 → 电池白名单。
 */
internal object KeepAliveSettings {

    enum class Action { OVERLAY, BATTERY }

    fun isOverlayGranted(context: Context): Boolean =
        KeepAliveOverlay.isPermissionGranted(context)

    fun isBatteryOptimizationIgnored(context: Context): Boolean = try {
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true
    } catch (_: Throwable) {
        false
    }

    /** 两步应用内措施（悬浮窗 + 电池白名单）是否都已完成。 */
    fun isOptimized(context: Context): Boolean =
        isOverlayGranted(context) && isBatteryOptimizationIgnored(context)

    /** 下一步需要用户处理的项；两项都完成后返回 null（无需再操作）。 */
    fun currentAction(context: Context): Action? = when {
        !isOverlayGranted(context) -> Action.OVERLAY
        !isBatteryOptimizationIgnored(context) -> Action.BATTERY
        else -> null
    }

    /** 两行状态（悬浮窗 / 电池白名单）。 */
    fun statusText(context: Context): String {
        val overlay = isOverlayGranted(context)
        val battery = isBatteryOptimizationIgnored(context)
        return buildString {
            append(context.getString(
                if (overlay) R.string.i18n_keepalive_overlay_on
                else R.string.i18n_keepalive_overlay_off,
            ))
            append('\n')
            append(context.getString(
                if (battery) R.string.i18n_keepalive_battery_on
                else R.string.i18n_keepalive_battery_off,
            ))
        }
    }

    fun actionText(context: Context): String = when (currentAction(context)) {
        Action.OVERLAY -> context.getString(R.string.i18n_keepalive_action_overlay)
        Action.BATTERY -> context.getString(R.string.i18n_keepalive_action_battery)
        null -> context.getString(R.string.i18n_keepalive_done)
    }

    // 本项目通过 APK / 应用商店外分发，保活白名单由用户在设置页主动发起，不涉及 Play 政策限制。
    @SuppressLint("BatteryLife")
    fun intentFor(context: Context, action: Action): Intent = when (action) {
        Action.OVERLAY ->
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri(context))
        Action.BATTERY ->
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri(context))
    }

    /** 个别 ROM 没有「直接申请白名单」界面时的兜底：电池优化总开关页。 */
    fun batterySettingsIntent(): Intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

    private fun packageUri(context: Context): Uri = "package:${context.packageName}".toUri()
}
