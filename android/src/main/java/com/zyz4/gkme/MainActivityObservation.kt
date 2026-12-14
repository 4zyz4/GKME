package com.zyz4.gkme

import com.zyz4.gkme.R
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.Switch
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.zyz4.gkme.model.ButtonPosition
import com.zyz4.gkme.model.ConnectionMode
import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.model.GyroActivateMode
import com.zyz4.gkme.service.BluetoothTransportType
import com.zyz4.gkme.service.ConnectionPhase
import com.zyz4.gkme.service.LedSimulationPattern
import android.os.SystemClock
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

/** 实体手柄 LED 的写 HID 间隔；屏幕外观仍可按 60 Hz 刷新。 */
private const val LED_PHYSICAL_FRAME_MS = 40L

/** 陀螺仪数值面板刷新间隔（约 20 Hz）；传感器本身仍按原始频率进入输入链路。 */
private const val GYRO_UI_REFRESH_NANOS = 50_000_000L

// ── State Observation ────────────────────────────────────

// X/Y/Z 与数值格式为调试读数，不含可翻译文案。
@SuppressLint("SetTextI18n")
internal fun MainActivity.observeState() {
    val a = this
    // LED 拟真动画需要在后台/悬浮模式继续运行，因此不跟随 STARTED 生命周期。
    a.lifecycleScope.launch {
        val initialLed = a.viewModel.ledState.value
        a.physicalControllerHandler.setLedColor(initialLed.color, initialLed.playerLed)
        var lastPhysicalFrame = 0L
        var lastPattern = LedSimulationPattern.OFF
        var wasSimulated = false
        combine(
            a.viewModel.ledState,
            a.viewModel.simulatedLedPattern,
        ) { led, pattern -> led to pattern }.collect { (led, pattern) ->
            val now = SystemClock.uptimeMillis()
            val simulated = pattern != LedSimulationPattern.OFF
            val forcePattern = pattern != lastPattern

            // 实体手柄 LED 限频写入 HID；动画/外观帧本身仍按 60 Hz 产生。
            val applyPhysical = !simulated || forcePattern ||
                pattern == LedSimulationPattern.BLUE_TRIPLE_FLASH ||
                now - lastPhysicalFrame >= LED_PHYSICAL_FRAME_MS
            if (applyPhysical) {
                lastPhysicalFrame = now
                a.physicalControllerHandler.setLedColor(led.color, led.playerLed)
            }

            if (simulated) {
                val visible = a.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
                    a.floatingController.isActive
                if (visible) {
                    // 只更新 LED 绑定的颜色，避免每帧重建整棵控件树。
                    a.gamepadLayout.applyLedColorFrame(a.viewModel.settings.value, led.color)
                }
            } else if (wasSimulated) {
                // 拟真结束：丢弃增量缓存并完整恢复持久化的外观颜色。
                a.gamepadLayout.resetAppearanceCache()
                a.lastAppliedSettings = null
                a.applyAppearanceIfChanged(a.viewModel.settings.value)
            }
            if (wasSimulated != simulated && a.settingsInflated) {
                a.syncAppearanceUI()
            }
            wasSimulated = simulated
            lastPattern = pattern
        }
    }
    a.lifecycleScope.launch {
        a.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                var lastRestartToken = 0
                var wasConnected = false
                a.viewModel.connectionState.collect { st ->
                    a.externalMouseController.updateCapture()
                    for (label in a.touchpadLabels) label.text = st.statusText
                    for (label in a.mousepadLabels) label.text = st.statusText
                    if (a.settingsInflated) {
                        a.findViewById<TextView>(R.id.tvConnectionStatus).text = st.statusText
                        val btn = a.findViewById<Button>(R.id.btnConnectAction)
                        btn.text = if (st.phase != ConnectionPhase.IDLE) getString(R.string.i18n_stop_service) else getString(R.string.i18n_start_service)
                        val ip = if (a.viewModel.settings.value.connectionMode == ConnectionMode.WIFI &&
                            st.phase != ConnectionPhase.IDLE
                        ) {
                            getString(R.string.i18n_local_ip_0, a.viewModel.getServerIp())
                        } else ""
                        a.findViewById<TextView>(R.id.tvServerIp).text = ip
                    }
                    if (st.restartToken != lastRestartToken) {
                        lastRestartToken = st.restartToken
                        a.discoverableRequested = false
                    }

                    val transportType = st.transportType
                    val isClassicBt = transportType == BluetoothTransportType.CLASSIC

                    if (st.phase == ConnectionPhase.DISCOVERABLE
                        && !a.discoverableRequested
                        && a.viewModel.settings.value.connectionMode == ConnectionMode.BLUETOOTH
                        && isClassicBt
                    ) {
                        a.discoverableRequested = true
                        val hasSavedDevice = a.viewModel.pairedDeviceName.value != null
                        if (!hasSavedDevice) {
                            val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
                            }
                            a.discoverableLauncher.launch(intent)
                        }
                    }
                    if (st.phase == ConnectionPhase.IDLE) {
                        a.discoverableRequested = false
                    }
                    if (wasConnected && !st.connected) {
                        // The stream ended while a rumble may still be latched on the
                        // pad (the host never got to send its zero). Command every
                        // motor off so it cannot keep vibrating after the host is gone.
                        a.physicalControllerHandler.stopAllVibration()
                    }
                    wasConnected = st.connected
                    // 会话开始/结束时同步后台保活前台服务；本方法在 STARTED 期间运行，
                    // 不会出现“从后台启动前台服务”的限制。
                    a.syncSessionKeepAlive()
                    if (st.phase == ConnectionPhase.IDLE || st.phase == ConnectionPhase.DISCONNECTED) {
                        a.viewModel.connectionManager.clearTriggerEffects()
                    }
                }
            }
            launch {
                a.viewModel.displayMode.collect { mode ->
                    a.updateButtonLabels(mode)
                }
            }
            launch {
                a.viewModel.keyboardShiftActive.collect { shift ->
                    a.updateKeyboardLabels(shift)
                }
            }
            launch {
                a.viewModel.settings.collect { s ->
                    a.externalMouseController.updateCapture()
                    a.controlViews["touchpad"]?.visibility = View.VISIBLE
                    if (a.settingsInflated) {
                        a.updatePairedDeviceVisibility(a.viewModel.pairedDeviceName.value)
                        listOf(
                            R.id.btnGyroOriLandscape,
                            R.id.btnGyroOriPortrait,
                            R.id.btnGyroOriPortraitInverted,
                        ).forEach { id ->
                            a.findViewById<Button>(id).alpha = 1.0f
                        }
                    }
                    if (s.keepScreenOn || a.isScreenOff) {
                        a.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        a.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    a.physicalControllerHandler.swapPhoneMotors = s.swapPhoneMotors
                    a.physicalControllerHandler.swapControllerMotors = s.swapControllerMotors
                    a.physicalControllerHandler.inputControllerIndex = s.inputControllerIndex
                    a.physicalControllerHandler.setDriver(s.controllerDriver)
                    a.applyEffectivePhysicalControllerSettings()
                    a.applyAdaptiveTriggerSettings()
                    a.applyAppearanceIfChanged(s)
                }
            }
            launch {
                var appliedOnce = false
                a.viewModel.currentPreset.collect { preset ->
                    // 初始 currentPreset 是空布局，应用它只会在默认位置闪出一个设置按钮，
                    // 故跳过第一次空布局；之后（含用户主动使用的空布局）都正常渲染。
                    // 这里不能再依赖 settingsLoaded：StateFlow 在生命周期切换期间会合并只投递
                    // 最新值，若投递真实布局时 settingsLoaded 恰好仍为 false，真实布局会被丢弃，
                    // 导致偶发启动后手柄空白。
                    if (!appliedOnce && preset.buttons.isEmpty()) return@collect
                    appliedOnce = true
                    a.viewModel.applyLayoutGyroSettings(preset)
                    if (!a.gamepadLayout.isEditModeActive()) {
                        a.applyPreset(preset)
                    }
                    if (a.settingsInflated) a.updateGyroChipsLockState(preset.gyroOrientation)
                }
            }
            launch {
                a.viewModel._gamepadState.conflate().collect { state ->
                    a.gamepadLayout.applyGamepadState(state)
                    a.gamepadLayout.ctrlEntryBitMap = com.zyz4.gkme.ctrlEntryBitMap
                    a.adaptiveTriggerHandler.onTriggerPositions(state.leftTrigger, state.rightTrigger)
                }
            }
            launch {
                a.viewModel.heldKeys.conflate().collect { keys -> a.gamepadLayout._gamepadKeys = keys }
            }
            launch {
                a.viewModel.stickOutput.conflate().collect { sticks -> a.gamepadLayout._gamepadStickOutput = sticks }
            }
            launch {
                a.viewModel.ledState.collect { led ->
                    // 只有被控端下发的 LED 才写入持久化外观；拟真帧只做临时渲染。
                    if (!a.viewModel.hostLedActive.value) return@collect
                    a.viewModel.applyLedColorToAppearance(led.color)
                    if (a.settingsInflated) a.syncAppearanceUI()
                }
            }
            launch {
                a.viewModel.presetInfos.collect { _ ->
                    if (a.inSettings) a.refreshPresetList()
                }
            }
            launch {
                a.viewModel.pairedDeviceName.collect { name ->
                    a.updatePairedDeviceVisibility(name)
                }
            }
            launch {
                // 体感/手柄陀螺仪按传感器上报率产生数值（可达 500 Hz），UI 只需 ~20 Hz。
                var lastGyroUiNanos = 0L
                var seekX: android.widget.SeekBar? = null
                var seekY: android.widget.SeekBar? = null
                var seekZ: android.widget.SeekBar? = null
                var textX: TextView? = null
                var textY: TextView? = null
                var textZ: TextView? = null
                a.viewModel.gyroDisplay.conflate().collect { (x, y, z) ->
                    if (!a.settingsInflated) return@collect
                    val now = SystemClock.elapsedRealtimeNanos()
                    if (now - lastGyroUiNanos < GYRO_UI_REFRESH_NANOS) return@collect
                    lastGyroUiNanos = now
                    if (seekX == null) {
                        seekX = a.findViewById<android.widget.SeekBar>(R.id.seekGyroSensitivityX)
                        seekY = a.findViewById<android.widget.SeekBar>(R.id.seekGyroSensitivityY)
                        seekZ = a.findViewById<android.widget.SeekBar>(R.id.seekGyroSensitivityZ)
                        textX = a.findViewById<TextView>(R.id.tvGyroSensitivityX)
                        textY = a.findViewById<TextView>(R.id.tvGyroSensitivityY)
                        textZ = a.findViewById<TextView>(R.id.tvGyroSensitivityZ)
                    }
                    seekX?.progress = (x * 100).toInt().coerceIn(-3000, 3000)
                    seekY?.progress = (y * 100).toInt().coerceIn(-3000, 3000)
                    seekZ?.progress = (z * 100).toInt().coerceIn(-3000, 3000)
                    textX?.text = "X: %.2f".format(x)
                    textY?.text = "Y: %.2f".format(y)
                    textZ?.text = "Z: %.2f".format(z)
                }
            }
            launch {
                a.physicalControllerHandler.isConnected.collect { connected ->
                    a.viewModel.setPhysicalControllerConnected(connected)
                    a.viewModel.connectionManager.setPhysicalControllerConnected(connected)
                    a.applyEffectivePhysicalControllerSettings()

                    if (!a.settingsInflated) return@collect

                    a.syncPhysicalControllerUI()
                    a.syncGyroSourceUI()

                    a.syncVoiceCoilUI()
                    a.syncControllerAudioUI()
                    a.syncGameVibrationUI()
                    a.syncAdaptiveTriggerUI()
                }
            }
            launch {
                a.physicalControllerHandler.connectedControllers.collect {
                    if (a.settingsInflated) {
                        a.syncGameVibrationUI()
                        a.syncAdaptiveTriggerUI()
                        a.syncPhysicalControllerUI()
                        a.syncVoiceCoilUI()
                        a.syncControllerAudioUI()
                        a.syncGyroSourceUI()
                    }
                    if (a.isLayoutGlobalSettingsVisible()) {
                        a.layoutGlobalSettingsPanel?.refreshCurrentTab()
                    }
                    a.syncPhysicalControllerState()
                    // 手柄连接时重新应用当前LED状态
                    val led = a.viewModel.ledState.value
                    a.physicalControllerHandler.setLedColor(led.color, led.playerLed)
                }
            }
            launch {
                a.physicalControllerHandler.controllerState.collect {
                    a.syncPhysicalControllerState()
                }
            }
            launch {
                a.physicalControllerHandler.activeDriver.collect {
                    if (a.settingsInflated) a.syncControllerDetailUI()
                }
            }
            launch {
                var lastGyroUiNanos = 0L
                var textX: TextView? = null
                var textY: TextView? = null
                var textZ: TextView? = null
                var seekX: android.widget.SeekBar? = null
                var seekY: android.widget.SeekBar? = null
                var seekZ: android.widget.SeekBar? = null
                a.physicalControllerHandler.gyroData.collect { gyro ->
                    // 所有后端统一输出 rad/s
                    val x = gyro[0]
                    val y = gyro[1]
                    val z = gyro[2]
                    if (a.settingsInflated) {
                        val now = SystemClock.elapsedRealtimeNanos()
                        if (now - lastGyroUiNanos >= GYRO_UI_REFRESH_NANOS) {
                            lastGyroUiNanos = now
                            if (textX == null) {
                                textX = a.findViewById<TextView>(R.id.tvControllerGyroX)
                                textY = a.findViewById<TextView>(R.id.tvControllerGyroY)
                                textZ = a.findViewById<TextView>(R.id.tvControllerGyroZ)
                                seekX = a.findViewById<android.widget.SeekBar>(R.id.seekControllerGyroX)
                                seekY = a.findViewById<android.widget.SeekBar>(R.id.seekControllerGyroY)
                                seekZ = a.findViewById<android.widget.SeekBar>(R.id.seekControllerGyroZ)
                            }
                            textX?.text = "X: %.2f".format(x)
                            textY?.text = "Y: %.2f".format(y)
                            textZ?.text = "Z: %.2f".format(z)
                            seekX?.progress = (x * 100).toInt().coerceIn(-3000, 3000)
                            seekY?.progress = (y * 100).toInt().coerceIn(-3000, 3000)
                            seekZ?.progress = (z * 100).toInt().coerceIn(-3000, 3000)
                        }
                    }
                    val s = a.viewModel.settings.value
                    val gyroEnabled = if (a.physicalControllerHandler.isConnected.value) s.controllerGyroEnabledConnected else s.controllerGyroEnabled
                    val activateMode = s.gyroActivateMode
                    val actualGyroEnabled = if (activateMode == GyroActivateMode.BUTTON) {
                        a.viewModel.gyroOverrideEnabled.value
                    } else {
                        gyroEnabled
                    }
                    if (actualGyroEnabled && a.physicalControllerHandler.controllerHasGyro) {
                        val accel = a.physicalControllerHandler.accelData.value
                        // 所有后端已统一输出 rad/s
                        a.viewModel.onPhysicalControllerGyro(gyro[0], gyro[1], gyro[2], accel[0], accel[1], accel[2])
                    }
                }
            }
        }
    }
}
