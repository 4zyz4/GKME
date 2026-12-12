package com.zyz4.gkme.input

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 检测「长按 Home 键达到阈值」手势，用于启动服务。
 *
 * 实体手柄与屏幕虚拟按键共用同一个检测器：任一来源按住都会开始计时，只有所有来源都
 * 松开才取消；同一次按压周期最多触发一次。[onTriggered] 只发出启动请求，停止服务不
 * 经过这里，因此长按不会被当成开关。
 */
class HomeLongPressStartDetector(
    private val scope: CoroutineScope,
    private val thresholdMs: Long = DEFAULT_THRESHOLD_MS,
    private val onTriggered: () -> Unit,
) {
    private val pressedSources = HashSet<String>()
    private var timerJob: Job? = null
    private var triggered = false

    /** 更新某个来源的 Home 按键状态。重复上报相同状态会被忽略。 */
    fun setPressed(source: String, pressed: Boolean) {
        val changed = if (pressed) pressedSources.add(source) else pressedSources.remove(source)
        if (!changed) return
        if (pressedSources.isEmpty()) {
            cancelTimer()
            triggered = false
            return
        }
        if (!triggered && timerJob == null) startTimer()
    }

    /** 取消计时并清空全部来源状态（例如手柄断开或 ViewModel 清理）。 */
    fun reset() {
        pressedSources.clear()
        triggered = false
        cancelTimer()
    }

    private fun startTimer() {
        timerJob = scope.launch {
            delay(thresholdMs)
            timerJob = null
            if (pressedSources.isEmpty() || triggered) return@launch
            triggered = true
            onTriggered()
        }
    }

    private fun cancelTimer() {
        timerJob?.cancel()
        timerJob = null
    }

    companion object {
        const val DEFAULT_THRESHOLD_MS = 1000L
    }
}
