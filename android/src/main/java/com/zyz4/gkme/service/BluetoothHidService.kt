package com.zyz4.gkme.service

import android.annotation.SuppressLint
import com.zyz4.gkme.model.AppSettings
import kotlinx.coroutines.flow.StateFlow

enum class BluetoothTransportType { CLASSIC, BLE, GKME }

@SuppressLint("MissingPermission")
interface BluetoothHidService {
    fun start(settings: AppSettings, onOutputReport: (ByteArray) -> Unit)
    fun sendReport(report: ByteArray)
    fun sendMouseReport(button: Byte, dx: Short, dy: Short, wheel: Short, hWheel: Short)
    fun sendKeyboardReport(modifier: Byte, keys: ByteArray)
    fun restart(settings: AppSettings, onOutputReport: (ByteArray) -> Unit)
    fun stop()
    val connectionPhase: StateFlow<ConnectionPhase>
    /** Human-readable reason for the last failure, surfaced in the UI (may be null). */
    val lastError: StateFlow<String?>
    val transportType: BluetoothTransportType
}
