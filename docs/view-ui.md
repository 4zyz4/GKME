# UI 与视图层（view / MainActivity / GkViewModel）

> 覆盖 `MainActivity*.kt`（8 个 partial）、`GkViewModel.kt`、`FloatingModeController.kt`、`CustomDialog.kt`、
> `GkmeApp.kt` 与 `view/`、`view/inputdispatcher/` 全部文件。
>
> UI 层是 MVVM + 自定义 ViewGroup + 纯函数策略层的组合。状态收敛在 `GkViewModel` + `AppSettings`，
> 布局/绘制/命中收敛在 `GamepadLayout` 与它的 4 个深模块。

---

## 1. 总体结构

```mermaid
flowchart TB
    subgraph Activity["MainActivity (8 partial)"]
        MA["MainActivity.kt 外壳"]
        MAP["Appearance 外观"]
        MAC["Controls 控件工厂/触摸"]
        MAE["Editor 编辑器"]
        MAO["Observation 状态订阅"]
        MAM["PhysicalMapping 映射页"]
        MAS["Settings 设置页"]
        MAU["Usb USB 引导"]
    end
    VM["GkViewModel"]
    GL["GamepadLayout"]
    subgraph Deep["GamepadLayout 深模块"]
        R["GamepadRenderer 绘制"]
        A["GamepadLayoutApplier 几何/运行态"]
        G["GamepadEditGesture 编辑手势"]
        D["GamepadInputDispatcher 策略入口"]
    end
    subgraph ID["view/inputdispatcher 纯策略"]
        LE["LayoutEngine"]
        HR["HitResolver"]
        FA["FollowAreaStrategy"]
        SW["SwipeTriggerStrategy"]
        SM["SlotMatcher"]
        TC["TouchpadClickDetector"]
        MI["MouseInputDispatcher"]
        EC["EditCommands"]
    end
    MAO -->|collect StateFlow| VM
    MA --> GL
    GL --> Deep
    D --> ID
    GL -->|onButtonDown/...| VM
    VM -->|_gamepadState| CM["ConnectionManager"]
```

---

## 2. MainActivity 各 partial

`MainActivity.kt` 是同一个 class 的多个 Kotlin partial 扩展函数文件。

### 2.1 MainActivity.kt（外壳、生命周期、悬浮、屏幕关闭、触觉、按键分发）

- `onCreate`：`setContentView` → 取 `gamepadLayout` → 构造 `FloatingModeController`、
  `PhysicalControllerHandler` → `GamepadInjector.init` / `HapticInjector.init` → `setupMediaSession`
  （音量键）→ `setupGamepadLayoutListener` → 延迟 500ms `ensureSettingsInflated()` → `observeState()`
  → `autoStartService()` → SDL 初始化 → `physicalControllerHandler.start()`。
- 返回优先级：屏幕关闭 → 预览放大 → 曲线放大 → 布局全局设置 → 全局设置 → 编辑模式确认 → 设置页。
- 悬浮模式：`enterFloatingMode` / `continueEnterFloating` / `startFloatingMode` / `exitFloatingMode`；
  自动悬浮 `onUserLeaveHint → maybeAutoEnterFloating`（仅 LOCAL、已开启「自动进入悬浮模式」
  且服务已启动、非编辑、已有悬浮权限）。本应用自己发起的 Activity 跳转（图片/文件选择、
  系统设置、外部链接等）统一经 `noUserLeaveHint()` / `NoUserLeaveHintContract` 附加
  `FLAG_ACTIVITY_NO_USER_ACTION`，避免被误判成 Home/最近任务。
- 屏幕关闭模式：`enterScreenOffMode` / `exitScreenOffMode`（`R.id.screenOffOverlay` 纯黑 + KEEP_SCREEN_ON）。
- 物理手柄桥接：`dispatchKeyEvent` / `onKeyDown` / `onKeyUp`（含音量键映射）、
  `dispatchGenericMotionEvent`、`dispatchTouchEvent`（仅 Sony vendorId `0x054c` 走手柄分发）、
  `syncPhysicalControllerState`。
- 触觉：`performHaptic`（VIEW 走 RichTap 预置效果，VIBRATION_EFFECT 走 `PhoneHdHaptics`）、
  `vibratePhoneForAdaptive`。
- 外观去重：`applyAppearanceIfChanged` 用 `lastAppliedSettings` 避免重复全树 restyle。
- Chip 组与音量映射 UI：`selectChipGroup`、`updateVolumeBits`、`updateVolumeComboTiming`、
  `populateVolumeMapping` 等；每个音量键映射卡片带组合键时序选择（同时按下 / 分帧按下 / 自定义间隔）。

### 2.2 MainActivityAppearance.kt（外观页）

- 图片选择：`setupAppearanceImageLaunchers` / `savePickedImage`（缩放压缩 JPEG 到 `filesDir/appearance_images`）。
- 变更入口：`onAppearanceChange` → `viewModel.updateAppearance` → `applyAppearanceIfChanged` → 同步 UI。
- `setupAppearancePage` 绑定背景/按钮/摇杆/触发区/触摸板/一体十字键的填充类型、颜色、描边、图片。
- 颜色选择：`showColorPickerDialog`（HSV + HEX + “使用控制 LED 颜色”）、`showAppearanceColorPicker`。
- 预览：`renderAppearancePreview`（直接把 `gamepadLayout.draw(canvas)` 画到 Bitmap）、`showPreviewZoom`。
- 导入导出：`exportAppearanceToUri`（JSON + 图片打 ZIP）、`importAppearanceFromUri`。

### 2.3 MainActivityControls.kt（控件常量、触摸处理、鼠标/触摸板手势、标签）

- `Kb`：HID keyboard scan code 常量表；`BitNameMapper`：bit ↔ 中文名、键盘上档字符。
- `CtrlEntry` / `allControls`：所有可添加控件的元数据。
- `setupGamepadLayoutListener`：接 `GamepadLayoutListener`，处理选中态、编辑模式、触摸板事件、
  指针捕获与鼠标报文。
- 视图工厂与触摸：`createSettingsButtonView`、`setupTouchHandler`（`ButtonTracker` 手势状态机）、
  `createDpadPadView/setupDpadPadTouch`、`createCustomKeypadView/setupCustomKeypadTouch`、
  `setupTouchpadView`（10 槽多点跟踪、单击/双击、旋转与扩展区域）、`setupMousepadView` /
  `attachMousepadGestures`（完整鼠标手势）。
- 鼠标报文：`moveRaw`（时间归一化加速度 `PointerAcceleration` + 旋转补偿 + 累积小数 + 16 位有符号）、`doScroll`
  （WIFI/USB 用 33f 高精度，蓝牙用 1f）、`sendMouseReportDirect`。
- 标签刷新：`updateButtonLabels`（XBOX/PS/SWITCH）、`updateKeyboardLabels`（Shift 上档）。

### 2.4 MainActivityEditor.kt（浮动编辑器、全局设置、添加控件、视图重建）

- `createFloatingEditor`：懒加载 `FloatingEditorPanel`，实现 `EditorListener`，挂到 `android.R.id.content`
  （宽 40% 高 80%）。尺寸与初始位置取宿主视图的真实像素尺寸而非 `resources.displayMetrics`
  （首次冷启动时后者可能仍是竖屏值），挂载后还会按父视图尺寸再校正一次。
- `showLayoutGlobalSettings` / `hideLayoutGlobalSettings`：全屏 `LayoutGlobalSettingsPanel`。
- 曲线放大：`showCurveZoom` / `hideCurveZoom`。
- `showAddButtonDialog`（4 个 Tab：手柄/鼠标/键盘/自定义；栅格列数按对话框可用宽度自适应，窄屏不裁切）。
- `addControl`：按 `CtrlEntry` 创建 View、寻找不重叠网格位置、addView + 绑定触摸。
- `ensureViewsForAllPresetButtons`：**整树重建**所有按钮视图（含 settings 按钮），重算 `addCounter`。
- `createStandardControlView`、`showOutputValuePicker`（负值 = 键盘 scan code）、`recreateViewForButton`。

### 2.5 MainActivityObservation.kt（状态订阅）

`observeState` 在 `repeatOnLifecycle(STARTED)` 中并发收集：

- `connectionState`：状态文字、服务按钮、WIFI IP、断连时 `stopAllVibration`、清 trigger effect。
- `displayMode` / `keyboardShiftActive`。
- `settings`：KEEP_SCREEN_ON、swap motor、input controller index、driver、物理手柄设置、外观。
- `currentPreset`：`applyLayoutGyroSettings`，非编辑模式 `applyPreset`。
- `_gamepadState`：把 buttons/dpad/扳机与 `ctrlEntryBitMap` 同步给 `GamepadLayout`，驱动 `AdaptiveTriggerHandler`。
- `heldKeys`：键盘按键集合，驱动屏幕键盘/自定义按钮的按下高亮。
- `stickOutput`：合并后的摇杆输出（触摸 + 实体手柄 + 宏 + 体感），由 `GkViewModel.publishStickOutput`
  在各输入路径即时发布，屏幕摇杆据此同步摇杆帽位置。
- `ledState`：被控端 LED 与拟真动画共用；仅 `hostLedActive` 为真时持久化到外观，拟真帧只做临时渲染。
- `ledState` + `simulatedLedPattern` 在独立于 STARTED 的收集器中写入实体手柄并驱动外观 60 Hz 增量刷新，
  悬浮/后台仍继续动画。
- `physicalControllerHandler` 的 `isConnected`/`connectedControllers`/`controllerState`/`activeDriver`/`gyroData`。

### 2.6 MainActivityPhysicalMapping.kt（实体手柄重映射页）

- `currentSupportedPhysicalButtons`：当前手柄支持掩码，无手柄回退 `STANDARD_BUTTON_MASK`。
- `writePhysicalMapping`：默认值不落盘（从 map 移除）；同时保存组合键时序。
- `populatePhysicalMapping` / `buildPhysicalMappingRow` / `fillPhysicalMappingChips`；
  每个按键卡片通过 `addComboTimingControls` 提供组合键时序。
- 摇杆卡片额外调用 `LayoutGlobalSettingsPanel.appendStickTuning`：
  - 「摇杆映射」下拉：原生 / 4 向按钮 / 8 向按钮 / 左摇杆 / 右摇杆 / 鼠标。
  - 4/8 向模式在下方按方向渲染输出编辑器（chips + 添加/清除 + 组合键时序），
    输出选择复用 Activity 的 `showOutputValuePicker`（通过
    `Listener.onPickPhysicalStickOutputs` 回调）。
  - 鼠标模式显示「鼠标灵敏度」滑块（10–300%，默认 100）。
  - 时序/灵敏度编辑不重建列表，避免拖动滑块时控件被替换。
- 触摸板卡片额外调用 `LayoutGlobalSettingsPanel.appendTouchpadTuning`：
  - 「触摸板映射」下拉：原生映射 / 鼠标。
  - 鼠标模式展开手势配置：单击、双指点击、双击后滑动、单指滑动、双指滑动；
    点击类动作复用 `MouseGestureAction.TAP_ACTIONS`，拖动/滑动分别使用
    `DRAG_ACTIONS` / `SWIPE_ACTIONS`。
  - 另有鼠标灵敏度、滚动灵敏度（10–300%）与横向/纵向滚动反转。
  - 触摸板按压已作为实体按键映射，不在该卡片中重复配置；最多支持两指手势。
  - 设置写入 `LayoutPreset.touchpadSettings`，默认值不落盘。

### 2.7 MainActivitySettings.kt（设置页，最大 partial）

- `SETTINGS_PAGES` / `SETTINGS_CATEGORY_BUTTONS`（10 个分类）。
- 惰性 inflate：`ensureSettingsInflated`（`ViewStub`）；`showSettings`/`hideSettings` 用圆形揭示
  `ViewAnimationUtils.createCircularReveal`。
- `selectSettingsCategory`：页面位移动画 + 侧边栏高亮；第 2 页触发外观预览，第 4 页启动震动 UI 轮询，
  第 6 页启动音频指示轮询。
- `setupSettings` 绑定各页；大量 `sync*`/`build*` 辅助。
- 本机模式（Shizuku）：`startLocalMode` / `tryStartLocalVirtualDevice`（rumble=true、mouse=true）/
  `startShizukuPolling`；创建后按 `autoEnterFloating`（设置页「自动进入悬浮模式」，默认开）决定是否
  调用 `enterFloatingMode`；关闭后启动服务与离开应用都不再自动创建悬浮窗。创建后经 Shizuku 读取
  `vibrate_input_devices` 决定是否转发震动。
- 预设管理：`refreshPresetList` + `PresetGridAdapter`、新建/导入/导出/重命名/复制。
- 连接页 `setupConnectionPage`：启动/停止服务、蓝牙权限、USB adb 检查、轮询率选项
  `[30,45,60,90,100,120,200,250,300,500,750,1000]`。

### 2.8 MainActivityUsb.kt（USB/adb 引导）

- `isUsbDebuggingEnabled`（读 `Settings.Global.ADB_ENABLED`）、`checkUsbAdbAndStart`、
  `showUsbAdbGuideDialog`、`openDeveloperOptions`。

### 2.9 MainActivityMacros.kt（宏页 / 录制 / 预览与裁切）

- `setupMacrosPage` / `refreshMacroList`：宏设置页，录制、预览、重命名、删除、单宏导入/导出。
- `startMacroRecordingFlow`：关闭设置页，把游戏界面的设置按钮变成录制按钮（红色圆点，可拖动）；
  点按开始/结束录制，结束后进入命名/重录/放弃流程。
- `showMacroDetail`：全屏只读详情页，分「预览」与「裁切」两页。预览用曲线展示模拟量、
  用点展示数字量，进入时沿时间轴从左向右揭示；裁切页拖动预览两侧把手选择保留区间，
  `Macro.trimmed` 负责平移时间并补齐初始状态。切换两页时复用设置页的页面滑动淡入淡出与
  侧栏填充动画。
- `setupMacroTouchHandler`：宏按键触摸逻辑（点击播放一次 / 长按播放并在松开时中止 / 循环 /
  独占）；宏按键不输出普通键值。
- `showMacroPicker`：布局编辑器中为宏按键选择宏。

---

## 3. GkViewModel

`GkViewModel @Inject constructor(connectionManager, layoutRepository, app)`，继承 `AndroidViewModel`。
是唯一 UI 状态中枢。

### 3.1 主要 StateFlow

| 状态 | 说明 |
|------|------|
| `connectionState` | 来自 `ConnectionManager` |
| `settings` | `AppSettings` 唯一持久化源 |
| `ledState` / `pairedDeviceName` | LED / 蓝牙配对 |
| `_gamepadState` / `gamepadState` | 最终上报的 `GamepadState` |
| `_displayMode` / `displayMode` | XBOX / PS / SWITCH |
| `_currentPreset` / `currentPreset` | 当前 `LayoutPreset` |
| `_presetInfos` / `presetInfos` | 预设列表 |
| `_gyroDisplay` / `gyroDisplay` | 实时陀螺读数 |
| `_physicalControllerConnected` | 实体手柄连接标志 |
| `_gyroOverrideEnabled` | 按钮激活陀螺仪的覆盖开关 |
| `_keyboardShiftActive` | Shift 状态（键盘标签上档） |

### 3.2 主要方法

- 初始化：`init`（同步 displayMode、`initializeLayouts`、启动传感器显示、LED 绑定同步）、
  `refreshPresetList`。
- 预设：`loadPreset` / `savePreset` / `saveCurrentPreset` / `deletePreset` / `renamePreset` /
  `updatePresetButtons` / `applyLayoutGyroSettings`。
- 设置：一长串 `updateXxx` → `connectionManager.updateSettings(copy(...))`。
- 陀螺仪：`updateGyroMode/Orientation/BaseDirection/CoordinateSystem/ModeSensitivity/DeadZone/
  ReverseDeadZone/StickCurve/ActivateMode`、`onGyroActivateButtonDown/Up`、`onPhysicalControllerGyro`。
- 输入上报核心：
  - `onPhysicalControllerInput`：合并手机端与物理端、应用映射、合并鼠标键位、计算 hat、写 `_gamepadState`。
  - `applyPhysicalMappings`。
  - `onButtonDown/Up`、`onMouseGestureButton`、`onCustomButtonDown/Up`、`onVolumeKeyDown/Up`。
  - `onLeftStick/onRightStick`、`onDpad`、`updateDpad`、`onLeftTrigger/onRightTrigger`。
  - 键盘：`onKeyDown/onKeyUp`（内部走 `applyKeyboardChanges`，组合键一次性批量上报）、`updateKeyboardShiftState`、`sendKeyboardReport`。
  - 触摸板：`onTouchpadTouches`。
- 服务与发送循环：`startServer`（注册 `onMouseReport`）、`startPeriodicSendLoop`（`:852`）、
  `startSensorSendLoop`（`:939`）、`stopServer`。
- 外观 LED：`applyLedColorToAppearance`（`lastAppliedLedColor` 去重）。

### 3.3 与 Activity 的交互

Activity **不直接改 ViewModel 内部状态**：

1. Activity 调 `updateXxx`（写 settings）或输入方法；
2. `observeState` 用 `repeatOnLifecycle` 订阅 `StateFlow`，把状态映射回 View；
3. `FloatingModeController.startObservers` 在 Activity 停止后继续订阅，保证悬浮窗仍刷新。

---

## 4. GamepadLayout：解析、绘制、命中

### 4.1 网格与布局

- **布局级可调网格**：`LayoutPreset.useGrid`（默认开启）与 `LayoutPreset.gridDensity`（30..240，默认 120）。
  - 开启时 `gridCols = gridDensity`，`onLayout` 中 `cellW = width / gridCols`、`cellH = cellW`；
    调整密度会按 `newCols / oldCols` 缩放所有控件的网格坐标，屏幕位置与尺寸保持不变。
  - 关闭时 `gridCols = 视图宽度（px）`，即 1 单位 = 1 px，彻底取消按列取整；不绘制网格，控件像素级自由摆放。
  - 持久化的 `x/y/width/height` 仍换算回旧版 **120 列**坐标系（`BASE_GRID_COLS`），保证网页编辑器与旧版兼容；
    同时写入 `freeX/freeY/freeWidth/freeHeight` 等百分比字段（x/y 为屏幕宽/高百分比，尺寸为长边百分比），
    载入时优先用这些字段还原，避免高密度网格丢精度。
- `ButtonPosition` 以网格坐标 `x/y/width/height` 存储；旋转 90/270 且 `!lockAspect` 时交换屏幕宽高。
- `loadPreset`：旧 `centerArea` 迁移为 `touchpad`；缺设置按钮自动补顶部中间 6×6 的 `btnSettings`；
  `sanitizeSettingsButton`（禁止旋转/滑动触发、强制重叠触发、钳制屏幕内）；`normalizeTouchpadArea`。
- 子 View measure/layout 委托 `GamepadLayoutApplier.applyLayout`：
  visibility、`measure(EXACTLY)` + `layout`、旋转（Joystick 用 `axisRotation` 等）、
  透明度（编辑模式恒 1；运行时按 `ctrlEntryBitMap` + pressed bits 选 idle/active opacity）、
  以及 Joystick/DpadPad/CustomKeypad 的特殊属性。

### 4.2 绘制

- `GamepadLayout.onDraw` 只调 `GamepadRenderer.render`：
  - follow-area / touchpad-area / dpadPad-area 描边矩形；
  - `LinearTriggerView` 行程线框；
  - 编辑模式网格；
  - 选中框 + resize handle + 旋转方向标记；
  - 多选控件的青色虚线框；
  - 框选矩形的半透明填充与描边。
- 各控件外观由自身 `onDraw`：`JoystickView`（含死区黄环、反死区蓝环）、`DpadPadView`（9 区域）、
  `CustomKeypadView`（4/8 方向楔形或 3×3）。

### 4.3 运行时触摸分发与命中

`GamepadLayout.dispatchTouchEvent`：

- **编辑模式**：直接转 `onTouchEvent`，绕过子 View（`onInterceptTouchEvent` 返回 `isEditMode`）。
- **运行模式**：有 swipeTrigger 控件走 `handleSwipeTriggerTouch`；否则 `pointerDown` 记录并分发。
- 命中检测核心在 `GamepadLayoutGeometry`：`findAllChildrenAt` 用**网格坐标**而非 view bounds；
  `filterOverlapChildren` 过滤 `overlapTrigger=false`；settings 按钮永远优先。
- 触摸板/鼠标板按 id 特殊路由，用 `GamepadTouchDispatchUtils.dispatchFilteredToTouchpad` 只派发属于该控件的 pointer。
- 扩展跟随区（follow-area）：`GamepadFollowAreaTrigger` 命中后设子控件 `forceFollowFinger=true`。

### 4.4 编辑机制

- `enterEditMode` 保存 `editSnapshot`；退出编辑用 `exitEditMode`；放弃编辑统一走
  `MainActivity.discardLayoutEdits()`：除还原布局外，还会把 ViewModel 的 `currentPreset`
  恢复为快照，避免“全局设置”写回的重新吸附几何在退出编辑后被再次应用。
- `onTouchEvent`（编辑）→ `GamepadEditGesture.dispatch` → `GamepadInputDispatcher.dispatchEdit`。
- 命令是纯数据 `EditCommand`：`MoveButton`、`ResizeButton`、`MoveFollowArea`、`ResizeFollowArea`；
  `applyTo` 返回新列表，无副作用。
- 未选中按钮拖动按约 8dp 触摸容差（换算为当前坐标单位，保底 1 格）才进入拖动，避免误触。
- 空白区域按下并滑动进入**框选**：`GamepadEditGesture` 维护 marquee 矩形，实时高亮相交控件，
  抬手后把命中集合提交给 `GamepadLayout.selectButtons()`；轻点空白取消选择。
- **多选批量拖拽**：选中集合保存在 `GamepadLayout.selectedButtonIds`，`GamepadInputDispatcher`
  在按下任何已选控件时把整组起始网格坐标写入 `ChildDragStart.groupStartGrid`，移动中按主控件
  位移统一生成 `MoveButton`（touchpad 同时联动 `MoveFollowArea`），保持组内相对位置。
- **重叠控件澄清选择**：轻点重叠区域时不会立刻改变选择；抬手后在触点附近弹出候选列表
  （自顶向下，候选忽略 `overlapTrigger` 过滤，保证被压住的控件也能选中），点选后才切换选中项。
  若按下后直接拖动，则优先拖动已选中的控件，否则拖动视觉最顶层的控件，并在越过约 8dp
  触摸容差后才开始移动；此时不再弹选择器。候选列表由 `OverlapSelectionPopup` 显示，
  控件名与 `allControls` 的本地化名称一致，重名控件追加 id 后缀区分。
- **双指缩放**：编辑模式下第二根手指落下即进入缩放（优先于拖拽/缩放柄/框选），目标优先取
  正在拖拽/缩放的控件，其次取手指命中的控件（命中多选成员时整组缩放），空白处则缩放当前选中集合。
  等比控件（`lockAspect=true`）按两指距离等比缩放；矩形控件按屏幕 x/y 轴向指距**分别修改宽度和高度**
  （旋转 90/270 时自动映射到存储的宽高）。缩放按“初始触摸帧 → 当前触摸帧”同步平移控件，
  手指按住的控件位置始终跟随手指。三指及以上抬起一根时按剩余两指重新锚定，缩放不中断。
- 多选时浮动面板切换为多选卡片：显示「已选择 N 个控件」，并提供「取消选中」与「全部删除」
  （确认后逐个 `removeButtonPosition`，settings 按钮跳过）。
- settings 按钮置顶用 `translationZ`（Material elevation 会导致 `bringChildToFront` 无效）。

---

## 5. 浮动编辑面板系列

| 视图 | 职责 |
|------|------|
| `view/FloatingEditorPanel.kt` | 参数编辑面板，可拖动/折叠，参数区切换动画 |
| `view/ComboTimingControls.kt` | 复用的组合键时序选择器（3 模式 + 自定义间隔 seekbar） |
| `view/LayoutGlobalSettingsPanel.kt` | 全屏布局级全局设置（网格/陀螺仪/实体手柄/音量键 4 Tab，网格居首） |
| `view/CurveEditorView.kt` / `CurveZoomOverlay.kt` | 灵敏度曲线编辑与放大 |
| `view/ColorPickerView.kt` | HSV 取色 |
| `view/PresetPreviewView.kt` | 预设图形预览 |

`FloatingEditorPanel.populateParameterViews` 按控件类型构建参数：通用尺寸/旋转/透明度/重叠/陀螺激活/
自动保持；摇杆矩形跟随、触摸板模式、预测、灵敏度、死区/反死区、灵敏度曲线；触摸板扩展范围；
鼠标板 7 个手势动作 + 灵敏度/滑动判定/滚动灵敏度/指针加速度/滚动反转；线性扳机滑动方向/行程、预测；
`dpadPad`/`customKeypad` 中心形状、方向模式、每区域文本与映射；自定义按钮文本 + 映射键值；
宏按键的宏选择 + 独占 / 长按触发 / 循环模式；
自定义按钮「按下时阻止其他按键」开关 + 被阻止键位多选列表（不含时序）+「松开后恢复被打断的按键」开关
（默认开启）。阻止生效瞬间会先松开列表中已经按下的输出；开启恢复时，松开阻止按键后仍保持请求的按键
会重新按下，关闭恢复时则保持松开直到重新按一次。
自定义按钮和每个按键盘区域的映射编辑下方都有 `addComboTimingControls`（时序选择 + 1–100 ms seekbar）。

数值编辑统一封装 `addSeekbar` / `addSeekbarFloat`（输入框 + / - 按钮 + SeekBar，且
`requestDisallowInterceptTouchEvent`）。

**统一动效参数**：面板类浮层沿用同一套动效语言——缓动统一为 `easeOutQuint()`
（`PathInterpolator(0.22, 1, 0.36, 1)`），入场 200ms、退场 150ms。除淡入淡出外：

- 设置页用圆形揭示；分类页切换为 24dp 上滑淡出 / 下方上滑淡入。
- 编辑浮窗开关为淡入 + 0.96→1 缩放；布局全局设置与宏详情为背景淡入 + 侧栏内容 24dp 上滑。
- 预览放大与曲线放大为淡入 + 0.96→1 放大；设置按钮轮盘为淡入 + 1.12→1 收缩。
- 设置按钮轮盘手势由 `SettingsButtonWheelGesture` 计算：视觉轮盘固定在屏幕中心，用于判定方向的
  计算中心初始也位于屏幕中心；手指滑出轮盘（超出半径）时仅平移计算中心使手指停在轮盘边缘，
  确保位于屏幕边缘/角落的设置按钮也能通过继续滑动触发所有方向。
- 对话框统一使用 `dialog_scale_fade_in` / `dialog_scale_fade_out`（淡入 + 0.94→1 缩放）。

---

## 6. view/inputdispatcher 策略层

该子包是零 Android 依赖（除 `ViewExtensions` 适配器）的纯策略层，边界数据为 `RawTouchEvent`。

### 6.1 边界类型（InputDispatcher.kt）

`RawTouchEvent`、`Pointer`、`InteractionResult`、`FollowAreaAction`、`SlotAssignment`、
`OldSlotState`、`TouchCandidate`、`ClickResult`、`SwipeResult`、`FollowAreaResult`、`LayoutResult`、
`EditModeState`、`FollowAreaDragStart`/`ResizeStart`、`ChildDragStart`/`ResizeStart`、`ClarifyRequest`、`EditDispatchResult`；
接口 `InputDispatcher.dispatchInteraction` / `dispatchEdit`。

`ViewExtensions.toRawEvent` 是唯一把 `MotionEvent` 转 `RawTouchEvent` 的适配器。

### 6.2 组合根 GamepadInputDispatcher

构造时注入 6 个策略：`LayoutEngine`、`HitResolver`、`FollowAreaStrategy`、`SwipeTriggerStrategy`、
`SlotMatcher`、`TouchpadClickDetector`。

- **Run mode `dispatchInteraction`**：UP/CANCEL 释放全部 swipe 并清空 slot；
  `SlotMatcher.buildCandidates`（像素除以硬编码 1920/942 归一化）+ `assign`（最近邻分配 slot0/slot1）；
  `TouchpadClickDetector.detect`（XOR 求 primary/secondary 边沿）；
  swipe 模式用 `SwipeTriggerStrategy`，否则用 `FollowAreaStrategy`。
- **Edit mode `dispatchEdit`**：见 §4.4。

### 6.3 命中解析

- `HitResolver.findAllChildrenAt`（矩形判定）/ `filterOverlapChildren` / `resolve`。
- `GamepadLayoutGeometry` 提供网格坐标版，入口不同但逻辑一致。

### 6.4 MouseInputDispatcher

鼠标模式手势状态机：

| 手势 | 动作 |
|------|------|
| 单指移动 | 光标 |
| 双指移动 | 滚动 |
| 单指轻点 | 左键 |
| 双指轻点 | 右键 |
| 三指轻点 | 中键 |
| 三指拖拽 | 按住中键移动 |
| 双击后拖拽 | 按住左键 |

- `TAP_TIMEOUT=200ms`；`computeTwoFingerScroll` 用双指历史坐标均值差。

---

## 7. 外观

### 7.1 AppearanceApplier

`view/AppearanceApplier.kt`。入口 `applyToGamepadLayout`：背景（纯色/图片）→ 扩展区域描边 →
遍历子 View 分派。

- `applyToButton`：前景内容、图标上限（`CappedContentDrawable`）、文本上限（`applyContentTextCap`）、
  自适应 padding（`min(w,h)×10%`）、填充（纯色/图片，均用 `StateListDrawable` 区分 pressed/normal）。
- 摇杆 / 一体十字键 / 自定义按键盘 / 触摸板 各自的外观。
- `CappedContentDrawable`、`LetterIconDrawable`（LS/RS 三角 + 字母）。
- 文本“无限”上限 `UNLIMITED_TEXT_CAP_PX=8192`。

### 7.2 LED 绑定与拟真

链路：被控端 `LedState` 或拟真动画 → `ledState` → 实体手柄 + 外观绑定；
只有被控端下发的颜色会持久化到 `ledBoundColors`，拟真帧只做临时渲染。

- `LedAppearance.clamp` 把绑定色钳制到最低亮度 `#1A1A1A`。
- 默认绑定 `tpOutlineColor`。
- 颜色选择框勾选“使用控制 LED 颜色”即绑定，取消即解绑。
- `service/LedSimulation.kt`：被控端未下发 LED 时按状态拟真（周期均指完整循环）。
  - 服务运行但未连接：蓝色呼吸，1 s/轮。
  - 蓝牙模式且未配对：蓝色三连闪，单次闪烁 100 ms（亮 50 ms + 灭 50 ms），
    3 次后等待 700 ms，合计 1 s/轮。
  - 已连接（含蓝牙连接成功）：蓝色恒亮。
  - 手机电量 < 20% 且被控端未下发 LED：橙色呼吸，1 s/轮。
  - 优先级：被控端 LED > 蓝牙未配对三连闪 > 低电量橙色呼吸 > 已连接恒亮/未连接呼吸。
- 绘制优化覆盖整个外观：
  - `GamepadLayout.applyAppearance` 先比较去掉颜色后的结构键；只有颜色变化时走
    `AppearanceApplier.applyAppearanceDiff`，只更新变化的颜色字段。
  - 实色背景复用缓存 `GradientDrawable`（`setColor`/`setStroke`），图片描边用可变
    `ShapeImageDrawable`，图标着色复用亮度位图（`ShadedIconDrawable` + ColorFilter）。
  - 结构属性（填充类型、图片、宽度、图标尺寸等）变化时才完整重建。
- LED 拟真按约 60 Hz 写入 `ledState`；外观逐帧走颜色增量路径，实体 LED 写 HID 限频到 25 Hz。
  屏幕不可见时不重绘外观，悬浮/后台仍继续拟真。

---

## 8. FloatingModeController（悬浮窗）

`FloatingModeController.kt`。把 `GamepadLayout` 从 Activity 重新 parent 到 `WindowManager` overlay。

- `enter()`：创建**全屏悬浮窗**（隐藏态也常驻，不可触摸、无子视图，作为屏幕方向探针）
  与隐藏态 toggle 窗口（眼睛图标，可拖动），启动 observers。
- `showControls()`：把 `gamepadLayout` 移入全屏悬浮窗 `FrameLayout`；竖屏旋转 90°；`alpha=floatingOpacity`；
  临时把 gamepad 背景置 null；打开窗口触摸（`params.alpha=1f`）；`TYPE_APPLICATION_OVERLAY` +
  `FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`；窗口宽高用 `MATCH_PARENT`
  并设 `fitInsetsTypes=0`（铺满整屏，含系统栏）；添加失败会记日志并回滚。
- `hideControls()`：恢复 alpha、把 gamepad 移回 Activity、窗口改回「不可触摸 + 空 + `params.alpha=0f`」、
  恢复背景与设置按钮，并用刚量到的窗口尺寸把 toggle 贴回设置按钮位置。
- **探针窗口必须保持窗口级 alpha=0（关键）**：`View.alpha` / 空视图 / `PixelFormat.TRANSLUCENT`
  都不会让窗口对 InputDispatcher 透明。Android 12+ 的「不可信悬浮窗遮挡」按**窗口 alpha** 累计，
  全屏 + `alpha=1` 的穿透层会把下层所有应用的触摸判为 `Untrusted touch` 丢弃
  （`obscuring opacity = 1.00 > 0.80`）。所以隐藏态用 `params.alpha=0f`，显示态再置 1f。
- `exit()`：移除 toggle 与全屏窗口、恢复、注销 observers。
- **屏幕方向来源（关键）**：应用退到后台/悬浮后 `Display#getRealSize()`、`DisplayListener`、
  `WindowManager#getCurrentWindowMetrics()` 都可能长期返回进入后台前的旧尺寸（MIUI 会延迟给不可见
  进程下发显示信息），这会造成「手机已横屏、悬浮层仍按竖屏排版」和「小眼睛跑到屏幕外」。因此
  方向/尺寸一律以 **WMS 给出的窗口 frame** 为准：
  - 全屏窗口用 `MATCH_PARENT`，旋转后 WMS 会重新 layout → `addOnLayoutChangeListener` →
    `onOverlaySized(w, h)`；显示中重排 gamepad，隐藏中重排小眼睛按钮。
  - `getRealSize()` / `WindowMetrics` 只在窗口还没量出尺寸时作为初始估算。
- 方向一律由尺寸本身推导（`ScreenGeometry.portrait = height > width`），不混用 `getRotation()`；
  尺寸与上次应用的快照相同则不重复重建。
- observers 在 Activity 停止后继续订阅 `_gamepadState`、`settings`、`displayMode`、`keyboardShiftActive`。
- 与 Activity 交互：`FloatingOverlayService` 前台服务 + `enter()` + `moveTaskToBack`；
  `FLOATING_RESUME_GUARD_MS=2000` 防止刚进入就退出。

---

## 9. 关键常量

| 常量 | 值 | 位置 |
|------|----|------|
| 网格列数 | 旧版基准 120；当前为 `gridDensity`（30..240）或自由模式的视图像素宽度 | `GamepadLayout.kt`、`LayoutPreset.kt` |
| settings 按钮 id | `"btnSettings"` | `GamepadLayout.kt`；`EditCommands.kt` |
| 编辑手柄 | `HANDLE_SIZE_DP=8`、`HANDLE_HIT_DP=16` | `GamepadLayout.kt` |
| 触摸板归一化坐标 | x 0..1919、y 0..942 | `MainActivityControls.kt`；`SlotMatcher.kt`（1920/942） |
| 悬浮 resume 保护 | 2000ms | `MainActivity.kt` |
| 鼠标 tap 超时 | 200ms | `MouseInputDispatcher.kt` |
| 物理扳机按下阈值 | 128 | `GkViewModel.kt` |
| 摇杆 4/8 向判定阈值 | 0.5（归一化） | `PhysicalStickRouting.kt` |
| 摇杆转鼠标满偏转速度 | 2000 px/s | `GkViewModel.kt` |
| 陀螺满量程角速度 | 5 rad/s | `GkViewModel.kt` |
| 文本“无限”上限 | 8192px | `AppearanceApplier.kt` |

---

## 10. 已知问题 / 注意事项

| 问题 | 证据 |
|------|------|
| 设置页惰性 inflation，观察者必须在 `settingsInflated` 为 false 时跳过 UI 更新 | `MainActivitySettings.kt:113` |
| [已修复] `MouseInputDispatcher` 的 `ACTION_POINTER_DOWN` 未右移 `ACTION_POINTER_INDEX_SHIFT` 就当索引 | `MouseInputDispatcher.kt:91-95` |
| [已修复] `MouseInputDispatcher` 拖拽判定要求 dx、dy 同时非零，可能漏纯水平/垂直拖动 | `MouseInputDispatcher.kt:129` |
| [已修复] `SlotMatcher` 硬编码 1920/942，与调用方 1919/942 差 1px | `SlotMatcher.kt:97` |
| [已修复] `FollowAreaStrategy` 重叠/非重叠分支完全相同 | `FollowAreaStrategy.kt:43-56` |
| [已修复] `SwipeTriggerStrategy` 的 overlapTrigger 分支为空 | `SwipeTriggerStrategy.kt:46-52` |
| settings 按钮置顶必须用 `translationZ`，`bringChildToFront` 会被 elevation 抵消 | `GamepadLayout.kt:850-867` |
| 编辑模式必须整树重建，否则 `applyPreset` 堆叠重复 settings 按钮 | `MainActivityEditor.kt:924-944` |
| 鼠标键位需取并集，避免“按住屏幕按钮再点鼠标板把它松开” | `GkViewModel.kt:1005-1006,1272-1275` |
| 悬浮/本机模式特殊处理：本机 rumble=true、mouse=true（实体手柄映射鼠标可用，屏幕触摸板移动不注入）；震动是否转发由 `vibrate_input_devices`（防系统振动器回环）与 RichTap 决定 | `MainActivitySettings.kt:1836-1839` |
| Shizuku 授权只自动尝试一次，拒绝后停止轮询 | `MainActivitySettings.kt:1670-1676` |
| [已修复] 悬浮模式在后台拿不到屏幕方向更新（`getRealSize`/`DisplayListener`/`WindowMetrics` 都可能停在进后台前的值），导致「手机已横屏、悬浮层仍按竖屏排版」 | `FloatingModeController.kt`；改为以窗口 frame 为准 |
| [已修复] 隐藏态旋转后小眼睛按钮留在旧坐标（竖屏下跑到屏幕外）：隐藏态已无全屏窗口可量尺寸 | 全屏窗口在隐藏态常驻（不可触摸、空内容）作为方向探针 |
| [已修复] 悬浮模式开启后下层应用全部无法点击（Android 12+ 日志 `Untrusted touch ... obscuring opacity = 1.00`）：隐藏态探针窗口是全屏穿透层且窗口级 `alpha=1`，被输入系统计入不可信遮挡 | `FloatingModeController.kt`；隐藏态 `params.alpha=0f`，显示态恢复 1f |
| 全 UI 层无 `TODO/FIXME`，注意事项以散文注释形式存在 | — |

---

## 11. 相关文档

- 输入如何流向网络：[input.md](input.md)、[service-transport.md](service-transport.md)
- 布局 JSON 持久化：[model-data.md](model-data.md)
- 自适应扳机与触觉：[haptic.md](haptic.md)
