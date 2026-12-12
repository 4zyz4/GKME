package com.zyz4.gkme.view

import android.view.MotionEvent
import android.view.View

/**
 * Layered button touch architecture:
 *
 * Layer 1 - View layer: OnTouchListener consumes MotionEvent → delegates to ButtonTracker
 * Layer 2 - ButtonTracker: tracks per-view pressed/autoHold state, calls handler
 * Layer 3 - StateManagement (handler impl): consumes events → manages bit state, haptic, gyro
 */
internal class ButtonTracker(
    private val autoHold: AutoHoldController,
    private val outputTokens: () -> List<String>,
) {
    private val holdState = mutableMapOf<String, Boolean>()

    fun feed(
        event: MotionEvent,
        view: View,
        viewId: String,
        bit: Int,
        holdEnabled: Boolean,
        gyroActivate: Boolean,
        handler: ButtonEventHandler,
    ): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                view.setControlPressed(true)
                view.performClick()
                if (holdEnabled) {
                    val oldHeld = holdState[viewId] == true
                    val tokens = outputTokens()
                    if (oldHeld) {
                        holdState[viewId] = false
                        autoHold.release(viewId)
                        handler.onRelease(viewId, bit)
                        handler.onGyroActivateUp(viewId)
                        autoHold.releaseOutputs(tokens)
                    } else {
                        holdState[viewId] = true
                        autoHold.hold(viewId, tokens) {
                            // 输出已被同键值的普通控件松开：只同步锁存状态，不重复上报。
                            view.setControlPressed(false)
                            holdState[viewId] = false
                            handler.onAutoHoldCancel(viewId)
                            handler.onGyroActivateUp(viewId)
                        }
                        handler.onPress(viewId, bit)
                        handler.onGyroActivateDown(viewId)
                    }
                } else {
                    handler.onPress(viewId, bit)
                    handler.onGyroActivateDown(viewId)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (holdEnabled && holdState[viewId] == true) {
                    view.setControlPressed(true)
                } else {
                    val wasHeld = holdState[viewId] == true
                    view.setControlPressed(false)
                    holdState[viewId] = false
                    autoHold.release(viewId)
                    if (!wasHeld && !holdEnabled) {
                        handler.onRelease(viewId, bit)
                        handler.onGyroActivateUp(viewId)
                        autoHold.releaseOutputs(outputTokens())
                    }
                }
            }
        }
        return true
    }

    fun clear(viewId: String) {
        holdState.remove(viewId)
        autoHold.forget(viewId)
    }
}

internal interface ButtonEventHandler {
    fun onPress(viewId: String, bit: Int)
    fun onRelease(viewId: String, bit: Int)

    /**
     * 自动保持锁存因同输出被普通控件松开而取消。输出已经为抬起状态，处理方只需
     * 清理自己的来源状态（例如组合键 sequencer），不要再次触发按下/抬起反馈。
     */
    fun onAutoHoldCancel(viewId: String) {}
    fun onGyroActivateDown(viewId: String)
    fun onGyroActivateUp(viewId: String)
}
