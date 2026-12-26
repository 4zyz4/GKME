package com.zyz4.gkme.log

import android.util.Log as AndroidLog

/**
 * Drop-in replacement for `android.util.Log` that forwards to logcat and also
 * records the entry in [AppLog] for the in-app log viewer.
 */
@Suppress("unused")
object GkLog {
    const val VERBOSE = 2
    const val DEBUG = 3
    const val INFO = 4
    const val WARN = 5
    const val ERROR = 6
    const val ASSERT = 7

    @JvmStatic
    fun isLoggable(tag: String, level: Int): Boolean = AndroidLog.isLoggable(tag, level)

    @JvmStatic
    fun v(tag: String, msg: String) {
        AndroidLog.v(tag, msg)
        AppLog.append('V', tag, msg, null)
    }

    @JvmStatic
    fun v(tag: String, msg: String, tr: Throwable) {
        AndroidLog.v(tag, msg, tr)
        AppLog.append('V', tag, msg, tr)
    }

    @JvmStatic
    fun d(tag: String, msg: String) {
        AndroidLog.d(tag, msg)
        AppLog.append('D', tag, msg, null)
    }

    @JvmStatic
    fun d(tag: String, msg: String, tr: Throwable) {
        AndroidLog.d(tag, msg, tr)
        AppLog.append('D', tag, msg, tr)
    }

    @JvmStatic
    fun i(tag: String, msg: String) {
        AndroidLog.i(tag, msg)
        AppLog.append('I', tag, msg, null)
    }

    @JvmStatic
    fun i(tag: String, msg: String, tr: Throwable) {
        AndroidLog.i(tag, msg, tr)
        AppLog.append('I', tag, msg, tr)
    }

    @JvmStatic
    fun w(tag: String, msg: String) {
        AndroidLog.w(tag, msg)
        AppLog.append('W', tag, msg, null)
    }

    @JvmStatic
    fun w(tag: String, msg: String, tr: Throwable) {
        AndroidLog.w(tag, msg, tr)
        AppLog.append('W', tag, msg, tr)
    }

    @JvmStatic
    fun e(tag: String, msg: String) {
        AndroidLog.e(tag, msg)
        AppLog.append('E', tag, msg, null)
    }

    @JvmStatic
    fun e(tag: String, msg: String, tr: Throwable) {
        AndroidLog.e(tag, msg, tr)
        AppLog.append('E', tag, msg, tr)
    }
}
