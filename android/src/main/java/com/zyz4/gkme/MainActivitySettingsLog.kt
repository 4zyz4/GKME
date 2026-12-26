package com.zyz4.gkme

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import com.zyz4.gkme.log.AppLog

internal const val LOG_SETTINGS_INDEX = 9
internal const val ABOUT_SETTINGS_INDEX = 10

/** Wires the Settings → Log page's copy and clear actions. */
internal fun MainActivity.setupLogPage() {
    val a = this
    a.findViewById<Button>(R.id.btnLogCopy)?.setOnClickListener {
        val text = AppLog.fullText()
        if (text.isEmpty()) {
            a.showToast(a.getString(R.string.i18n_log_empty))
            return@setOnClickListener
        }
        val clipboard = a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("GKME log", text))
        a.showToast(a.getString(R.string.i18n_log_copied))
    }
    a.findViewById<Button>(R.id.btnLogClear)?.setOnClickListener {
        AppLog.clear()
        a.renderLogSnapshot()
    }
}

/** Starts live updates while the log page is visible. */
internal fun MainActivity.startLogPageUpdates() {
    val a = this
    a.stopLogPageUpdates()
    val listener: (String) -> Unit = { a.scheduleLogRefresh() }
    a.settingsLogListener = listener
    AppLog.addListener(listener)
    a.renderLogSnapshot()
    val scroll = a.findViewById<ScrollView>(R.id.scrollLog)
    scroll?.post { scroll.fullScroll(View.FOCUS_DOWN) }
}

/** Stops live updates when leaving the log page or closing Settings. */
internal fun MainActivity.stopLogPageUpdates() {
    val a = this
    val listener = a.settingsLogListener ?: return
    a.settingsLogListener = null
    a.settingsLogRefreshPending = false
    a.settingsLogHandler.removeCallbacksAndMessages(null)
    AppLog.removeListener(listener)
}

/** Coalesces bursts of log lines into one TextView refresh on the main thread. */
private fun MainActivity.scheduleLogRefresh() {
    val a = this
    a.settingsLogHandler.post {
        if (a.settingsLogListener == null || a.settingsLogRefreshPending) return@post
        a.settingsLogRefreshPending = true
        a.settingsLogHandler.post {
            a.settingsLogRefreshPending = false
            if (a.settingsLogListener == null) return@post
            a.renderLogSnapshot()
        }
    }
}

/** Renders the whole retained buffer; keeps the view pinned to the bottom unless scrolled up. */
private fun MainActivity.renderLogSnapshot() {
    val a = this
    val tv = a.findViewById<TextView>(R.id.tvLogContent) ?: return
    val scroll = a.findViewById<ScrollView>(R.id.scrollLog)
    val atBottom = scroll == null || !scroll.canScrollVertically(1)
    val text = AppLog.fullText()
    tv.text = text.ifEmpty { a.getString(R.string.i18n_log_empty) }
    if (atBottom && scroll != null && text.isNotEmpty()) {
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }
}
