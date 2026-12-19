package com.zyz4.gkme.input

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 检测 Home / Select 的组合长按手势：
 *
 * - 服务已启动：单独长按 Home 达到 [stopThresholdMs] 停止服务；
 * - 服务未启动：单独长按 Home 达到 [startThresholdMs] 启动服务；
 * - 服务未启动：同时长按 Home + Select 达到 [bluetoothPairThresholdMs]，切换到蓝牙模式并重新配对。
 *
 * 实体手柄与屏幕虚拟按键共用同一个检测器：任一来源按住都会开始计时，只有所有来源都
 * 松开才取消；同一次 Home 按压周期最多触发一次手势。Home + Select 组合期间会抑制
 * Home 单独启动服务的计时，避免组合手势先在 1 秒时把服务启动。[onStartTriggered] 等
 * 回调只发出请求，最终是否执行由调用方结合当前服务状态判断。
 */
class HomeGestureDetector(
    private val scope: CoroutineScope,
    private val startThresholdMs: Long = DEFAULT_START_THRESHOLD_MS,
    private val stopThresholdMs: Long = DEFAULT_STOP_THRESHOLD_MS,
    private val bluetoothPairThresholdMs: Long = DEFAULT_BLUETOOTH_PAIR_THRESHOLD_MS,
    private val isServiceRunning: () -> Boolean,
    private val onStartTriggered: () -> Unit,
    private val onStopTriggered: () -> Unit,
    private val onBluetoothPairTriggered: () -> Unit,
) {
    private val homeSources = HashSet<String>()
    private val selectSources = HashSet<String>()
    private var homeHeld = false
    private var selectHeld = false
    private var cycleStartedServiceRunning = false
    private var startTriggered = false
    private var stopTriggered = false
    private var bluetoothPairTriggered = false

    private var startJob: Job? = null
    private var stopJob: Job? = null
    private var bluetoothPairJob: Job? = null

    /** 更新某个来源的 Home 按键状态。重复上报相同状态会被忽略。 */
    fun setHomePressed(source: String, pressed: Boolean) {
        val changed = if (pressed) homeSources.add(source) else homeSources.remove(source)
        if (!changed) return
        val nowHeld = homeSources.isNotEmpty()
        if (nowHeld == homeHeld) return
        homeHeld = nowHeld
        if (nowHeld) onHomeDown() else onHomeUp()
    }

    /** 更新某个来源的 Select 按键状态。重复上报相同状态会被忽略。 */
    fun setSelectPressed(source: String, pressed: Boolean) {
        val changed = if (pressed) selectSources.add(source) else selectSources.remove(source)
        if (!changed) return
        val nowHeld = selectSources.isNotEmpty()
        if (nowHeld == selectHeld) return
        selectHeld = nowHeld
        if (nowHeld) onSelectDown() else onSelectUp()
    }

    /** 取消计时并清空全部来源状态（例如手柄断开或 ViewModel 清理）。 */
    fun reset() {
        homeSources.clear()
        selectSources.clear()
        homeHeld = false
        selectHeld = false
        cancelAllTimers()
        resetCycleState()
    }

    private fun onHomeDown() {
        startTriggered = false
        stopTriggered = false
        bluetoothPairTriggered = false
        cycleStartedServiceRunning = isServiceRunning()
        when {
            cycleStartedServiceRunning -> scheduleStop()
            selectHeld -> scheduleBluetoothPair()
            else -> scheduleStart()
        }
    }

    private fun onHomeUp() {
        cancelAllTimers()
        resetCycleState()
    }

    private fun onSelectDown() {
        if (!homeHeld || cycleStartedServiceRunning) return
        // 组合键正在形成：取消 Home 单独启动服务，避免 1 秒时先启动。
        cancelStart()
        if (!startTriggered && !stopTriggered) scheduleBluetoothPair()
    }

    private fun onSelectUp() {
        cancelBluetoothPair()
        if (!homeHeld || cycleStartedServiceRunning) return
        if (!startTriggered && !stopTriggered && !bluetoothPairTriggered && !isServiceRunning()) {
            scheduleStart()
        }
    }

    private fun scheduleStart() {
        if (startTriggered || startJob != null || cycleStartedServiceRunning) return
        startJob = scope.launch {
            delay(startThresholdMs)
            startJob = null
            if (!homeHeld || selectHeld || startTriggered || cycleStartedServiceRunning) return@launch
            if (isServiceRunning()) return@launch
            startTriggered = true
            onStartTriggered()
        }
    }

    private fun scheduleStop() {
        if (stopTriggered || stopJob != null) return
        stopJob = scope.launch {
            delay(stopThresholdMs)
            stopJob = null
            if (!homeHeld || stopTriggered || !cycleStartedServiceRunning) return@launch
            if (!isServiceRunning()) return@launch
            stopTriggered = true
            onStopTriggered()
        }
    }

    private fun scheduleBluetoothPair() {
        if (bluetoothPairTriggered || bluetoothPairJob != null) return
        if (cycleStartedServiceRunning || startTriggered || stopTriggered) return
        bluetoothPairJob = scope.launch {
            delay(bluetoothPairThresholdMs)
            bluetoothPairJob = null
            if (!homeHeld || !selectHeld || bluetoothPairTriggered) return@launch
            if (cycleStartedServiceRunning || startTriggered || stopTriggered) return@launch
            if (isServiceRunning()) return@launch
            bluetoothPairTriggered = true
            onBluetoothPairTriggered()
        }
    }

    private fun cancelStart() {
        startJob?.cancel()
        startJob = null
    }

    private fun cancelStop() {
        stopJob?.cancel()
        stopJob = null
    }

    private fun cancelBluetoothPair() {
        bluetoothPairJob?.cancel()
        bluetoothPairJob = null
    }

    private fun cancelAllTimers() {
        cancelStart()
        cancelStop()
        cancelBluetoothPair()
    }

    private fun resetCycleState() {
        cycleStartedServiceRunning = false
        startTriggered = false
        stopTriggered = false
        bluetoothPairTriggered = false
    }

    companion object {
        const val DEFAULT_START_THRESHOLD_MS = 1000L
        const val DEFAULT_STOP_THRESHOLD_MS = 5000L
        const val DEFAULT_BLUETOOTH_PAIR_THRESHOLD_MS = 3000L
    }
}
