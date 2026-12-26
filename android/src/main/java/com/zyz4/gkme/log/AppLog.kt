package com.zyz4.gkme.log

import android.util.Log
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * In-memory ring buffer of application log lines.
 *
 * [GkLog] feeds every log line here after forwarding it to logcat, so the
 * Settings → Log page can display and copy the app's runtime output.
 */
object AppLog {
    /** Number of recent log entries retained in memory and shown in Settings. */
    const val MAX_ENTRIES = 1000
    private const val MAX_MESSAGE_CHARS = 8000

    private val lock = Any()
    private val entries = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    fun append(level: Char, tag: String, message: String, throwable: Throwable?) {
        val msg = if (message.length > MAX_MESSAGE_CHARS) {
            message.take(MAX_MESSAGE_CHARS) + "…"
        } else {
            message
        }
        val stack = throwable?.let { Log.getStackTraceString(it).trimEnd() }.orEmpty()
        val line = synchronized(lock) {
            val detail = when {
                stack.isEmpty() -> msg
                msg.isEmpty() -> stack
                else -> "$msg\n$stack"
            }
            val formatted = "${timeFormat.format(Date())} $level/$tag: $detail"
            entries.addLast(formatted)
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
            formatted
        }
        for (listener in listeners) {
            // A broken UI listener must never break the logging call site.
            try {
                listener(line)
            } catch (_: Throwable) {
            }
        }
    }

    fun snapshot(): List<String> = synchronized(lock) { entries.toList() }

    fun fullText(): String = synchronized(lock) {
        if (entries.isEmpty()) "" else entries.joinToString("\n", postfix = "\n")
    }

    fun size(): Int = synchronized(lock) { entries.size }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    fun addListener(listener: (String) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (String) -> Unit) {
        listeners.remove(listener)
    }
}
