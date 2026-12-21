# 输入层（input）

> 覆盖 `android/src/main/java/com/zyz4/gkme/input/`（**不含** `input/usb/*` Java 驱动，见
> [usb-drivers.md](usb-drivers.md)）与 `model/GamepadState.kt`、`model/PhysicalControllerMapping.kt`、
> `model/MouseGestureAction.kt`、`model/SlideDirection.kt`。
>
> 输入层的产物是统一的 `GamepadState`：无论来自触屏控件、手机传感器，还是实体手柄，
> 最终都在 `GkViewModel` 汇总，再由 [service-transport.md](service-transport.md) 发出。

---

## 1. 职责边界与数据流

```mermaid
flowchart LR
    subgraph 触屏
        GL["GamepadLayout<br/>onButtonDown/onLeftStick/..."]
    end
    subgraph 传感器
        SH["SensorHandler"]
        ASM["AccelSteeringMapper"]
    end
    subgraph 实体手柄
        PCH["PhysicalControllerHandler"]
        SDL["SdlPhysicalControllerBackend"]
        USBb["UsbPhysicalControllerBackend"]
        IM["InputManagerPhysicalControllerBackend"]
        EVD["EvdevInputSource<br/>(后台/悬浮)"]
    end
    subgraph 反馈
        AT["AdaptiveTriggerHandler"]
    end

    GL --> VM["GkViewModel<br/>_gamepadState"]
    SH --> VM
    ASM --> VM
    PCH --> VM
    SDL --> PCH
    USBb --> PCH
    IM --> PCH
    EVD --> PCH
    VM -->|toProto| CM["ConnectionManager"]
    PC["PC 下行效果"] --> AT
    AT --> VM
    AT --> PCH
    AT --> PHH["手机马达"]
```

- **状态容器**：`model/GamepadState.kt`。
- **触屏路径**：`view/GamepadLayout` → `GkViewModel.on*` → `_gamepadState`。
- **物理手柄路径**：`PhysicalControllerHandler` facade，四选一 backend（SDL3 / GKME-USB / InputManager / DualSense 蓝牙），默认 `AUTO`。Activity 失焦时由 `EvdevInputSource`（Shizuku + evdev）接管输入，见 §4.6。
- **体感路径**：`SensorHandler`（手机）+ `AccelSteeringMapper`（加速度计转向）+ `SensitivityCurve`。
- **反馈路径**：`AdaptiveTriggerHandler` 解析 PC 自适应扳机并路由到各执行器。
- **去回环**：`VirtualGamepad` 排除 GKME 自建的虚拟手柄。

---

## 2. 核心数据模型

### 2.1 GamepadState

`model/GamepadState.kt`。统一手柄状态，含按钮位、模拟量、传感器、鼠标、触摸板、键盘。

- 按钮位定义在 §[protocol 8.1](protocol.md#81-gamepadinputbuttonsmodelgamepadstatektxinput-掩码)。
- `dpad` 为 hat（1/2/4/8/组合），与 `buttons` 里的十字键位并存，映射时折叠。
- `mouseButtons` 与 `mouseGestureButtons` 故意分离，序列化时取并集。
- `data class TouchPoint(id, x, y, active)`。

### 2.2 GamepadInputProcessor

`input/GamepadInputProcessor.kt`。扩展函数 `GamepadState.toProto(...)` 把状态序列化为
protobuf `GamepadInput`。要点：

- `mouseButtons or mouseGestureButtons` 取并集。
- gyro/accel 全零时**不写入**字段（表示无传感器）。
- 键盘 scanCode 与 modifier 一并写入。

> 同文件的 `object GamepadInputProcessor {}` 为空壳，当前无调用点（dead code）。

### 2.3 VirtualGamepad

`input/VirtualGamepad.kt`。识别 GKME 自建虚拟手柄（uinput/uhid），避免“本机输入 → 虚拟手柄 →
被当实体读回”的回环。

- `VIRTUAL_VENDOR_PRODUCTS`：
  - `0x045E/0x02FD`（uinput Xbox One S）
  - `0x054C/0x09CC`（uhid DS4）
  - `0x054C/0x0CE6`（uhid DualSense）
  - `0x057E/0x2009`（uhid Switch Pro）
- `@Volatile virtualGamepadActive` 由 `GamepadInjector` 维护；仅在 active 期间按 vendor/product 排除
  （否则会连真手柄一起隐藏）。
- Switch Pro 经内核 `hid-nintendo` 后 input 名称被改写，故只按 vendor/product 判断。

---

## 3. 传感器与体感

### 3.1 SensorHandler

`input/SensorHandler.kt`。注册手机 `SensorManager`，以 `StateFlow<SensorData>` 暴露。

- 注册 `GYROSCOPE` / `ACCELEROMETER` / `GAME_ROTATION_VECTOR` / `ROTATION_VECTOR`，`SENSOR_DELAY_GAME`。
- `SensorData`：gyro、accel、rotVec、worldDx/worldDy。
- `remapToOrientation`：按 `GyroOrientation`（LANDSCAPE/PORTRAIT/PORTRAIT_INVERTED）重映射，再按
  `isDeviceInverted` 翻转。
- `computeWorldDelta`：用重力方向把 gyro 分解为世界 yaw/roll 两轴并加权。
- `onSensorChanged` 中 GAME_ROTATION_VECTOR 分支通过差分四元数算角轴增量。

> **实现注意**：旋转矢量分支存在语义混乱——`SensorManager.getOrientation` 结果写入名为 `quat` 的
> `FloatArray(4)`，`quat[3]` 恒为 0；该分支也**不经过** `remapToOrientation`，`GyroOrientation`
> 在此路径不生效。`TYPE_ROTATION_VECTOR` 被注册但无对应分支。

### 3.2 SensitivityCurve

`input/SensitivityCurve.kt`。陀螺仪/加速度计转摇杆、陀螺仪转鼠标与屏幕摇杆共用的灵敏度曲线。

- 单调三次 Hermite（Fritsch–Carlson）插值，防止过冲。
- `evaluate(curve, t)`：空曲线恒等。
- `applyRadial(curve, x, y, fullScale)`：按模长做曲线并保持方向。
- 曲线格式：扁平 `[x0,y0,x1,y1,...]`，与 `view/CurveEditorView` 强耦合。
- 使用点：屏幕摇杆（`JoystickView`）、陀螺仪转摇杆/转鼠标（`GkViewModel`）、加速度计转向（`AccelSteeringMapper`）。
- 应用顺序统一为“死区之后、灵敏度/缩放之前”。
- 屏幕摇杆另有 `joystickSensitivity`（10-300%）**在死区之前**应用：手指位移归一化后按比例缩放，
  <100% 时手指可超出控件范围继续推动摇杆，直到达到满量程才到边界。
- 屏幕摇杆的**触摸板模式**（`JoystickView.touchpadMode`）：不以手指绝对位置映射，而是把手指
  速度矢量映射为摇杆偏移（`归一化 = 速度 × 0.1s ÷ 最大行程 × 灵敏度`），手指停下即回中。
  仍复用同一条死区/反死区/曲线管线，只是输入量由位移模长换成速度模长；手指停下速度立即归零，摇杆瞬间回中。
  速度由 `view/EmaVelocityTracker` 估计：遍历 `MotionEvent` 批处理中的全部历史样本，逐样本算瞬时速度
  并做 EMA 平滑，获取频率随屏幕触控采样率自适应，不使用固定定时器；
  手指停下后按估计的采样间隔触发一次归零回中。识别到的采样率会以控件标签输出日志（变化时输出，1s 节流）。
- **预测**（`ButtonPosition.prediction` = “快速响应模式”，默认关）：摇杆（绝对模式）与模拟线性扳机在输入移动时，
  用 history + EMA 速度外推下一帧位置（`预测位置 = 当前位置 + 平滑速度 × 外推时长`），以更快响应；
  手指/滑杆停下后速度归零、不再外推。外推时长与识别到的触控采样间隔同步
  （未识别时退回 `ButtonPosition.PREDICTION_FRAME_MS`），首个 `DOWN→首次 MOVE` 间隔只用于速度播种。
  摇杆的触摸板模式本就以速度驱动，不再叠加预测。
- **鼠标板光标位移**：同样使用 `EmaVelocityTracker`（批处理历史样本 + EMA 速度），
  位移按平滑速度积分，不再取逐事件的原始坐标差；滚动与拖拽复用同一位移量。手柄触摸板不适用。
- **鼠标板精确模式**（`ButtonPosition.precisionTouchpad`）：开启后不再在本机合成光标/滚动/
  轻点，而是把每根手指的绝对坐标按控件旋转映射到 Windows Precision Touchpad 的逻辑范围
  （0..4095），写入 `GamepadState.precisionTouchpad`，由对端创建/驱动精确触摸板设备。
  WiFi / USB / 本机模式生效；蓝牙没有对应 HID 设备，运行时回退到上面的鼠标手势路径。
- **指针加速度**（`input/PointerAcceleration.kt`）：倍率由 EMA 速度（px/ms）决定，
  再换算到固定 120Hz 的“参考帧位移”后套用 `1 + accel × 位移`。因此同一物理手势在
  120/240Hz 触控、任意 WiFi/USB 轮询率下倍率一致；旧实现按单次事件位移计算，
  会随触控采样率与网络发送间隔漂移。滑块手感以 120Hz 为基准，与旧行为对齐。
- **触控采样率识别**：`view/TouchSampleRateTracker`（由 `EmaVelocityTracker` 统一驱动，
  `JoystickView` 的触摸板/快速响应模式、`LinearTriggerView` 的快速响应模式、鼠标板共用）。
  从相邻触摸样本间隔做 EMA 估计并夹取（2–50ms），识别值变化时以控件标签（`JoystickView`/`LinearTriggerView`/`Mousepad`）输出日志，1s 节流；
  `DOWN→首次 MOVE` 的间隔只用于速度播种，过长的停顿间隔不计入采样率。

### 3.3 AccelSteeringMapper

`input/AccelSteeringMapper.kt`。加速度计→摇杆（“方向盘”），带陀螺仪融合抗平移、多圈角度追踪。

- `update(aX,aY,aZ, baseDirection, orientation, inverted, sensitivity, deadZone, reverseDeadZone, curve, gyro..., dt)`。
- 有陀螺仪时用陀螺仪积分 + 慢速加速度计校正（含 180° 歧义消解）；无陀螺仪时用离面重力符号推断半圈。
- 常量：`DEFAULT_DT=0.02`、`MAX_DT=0.05`、`TAU=1.0`、`GRAVITY_TAU=2.0`、
  `LINEAR_ACCEL_TOLERANCE=0.4`、`MIN_GRAVITY=0.1`、`MAX_WHEEL_CORRECTION=0.05`。
- **非线程安全**，由单一 IO 发送循环串行调用；手机与手柄各一份实例。

### 3.4 GkViewModel 中的体感汇总

- `startSensorSendLoop` 在 IO 每循环读取 `sensorData`：
  - 陀螺仪模式（HANDHELD/MOUSE/LEFT_STICK/RIGHT_STICK）：按 `gyroCoordinateSystem` 映射、
    死区/反死区、`SensitivityCurve.applyRadial`（转鼠标与转摇杆共用 `gyroStickCurve`）。
  - 加速度计模式：调用 `AccelSteeringMapper.update`。
- `onPhysicalControllerGyro` 处理手柄陀螺仪，按 `gyroSensitivityX/Y/Z` 缩放。

---

## 4. 物理手柄：双后端 facade

### 4.1 PhysicalControllerBackend（接口）

`input/PhysicalControllerBackend.kt`。SDL3、GKME-USB、InputManager 与 DualSense 蓝牙四个 backend 的公共契约。

- `data class ControllerInfo(id, name, motorCount, hasTriggerRumble, hasAdaptiveTrigger, hasGyro,
  hasAnalogTrigger, hasTouchpad, supportedButtons)`。
- 只读 Flows：`isConnected`、`controllerState`、`connectedControllers`、`gyroData`、`accelData`。
- 配置项：`controllerGyroEnabled`、`inputControllerIndex`、`gyroControllerIndex`、
  `gameVibrationDevice`、`swapPhoneMotors`、`swapControllerMotors`。
- 生命周期：`start/stop/onControllerGyroSettingChanged/ensureGyroRegistered`。
- 事件：`handleKeyEvent/handleMotionEvent/setCapturedTouchpadState`。
- 输出：`setLedColor`、`setControllerMotorsVibration`、`rumble`、`setVoiceCoilMotorOutput`、
  控制器音频 / HD rumble / 自适应扳机 / compact frame（均有默认空实现）。

### 4.2 PhysicalControllerHandler（facade）

`input/PhysicalControllerHandler.kt`。按用户设置选择/切换 backend，透明 fallback，并把 backend Flows
镜像成自己的 Flows，保证切换时收集者不失效。

- `driver`（`ControllerDriver`：`AUTO` / `SDL3` / `GKME_USB` / `INPUT_MANAGER` / `DUALSENSE_BLUETOOTH`）+ `fallbackToSdl`。
- `AUTO`（默认）按当前接入设备解析具体 backend：USB 驱动 → DualSense 蓝牙 → SDL3 → InputManager 兜底；
  SDL3 始终优先于 InputManager，仅当 SDL3 无法枚举当前手柄时才回退 InputManager。
  可用性通过一次临时 SDL3 会话读取（`probeSdlAvailability`，结果按设备集合缓存），USB/蓝牙 DualSense 检查都是轻量的系统查询。
- 持久化使用 `controller_driver_v2`；旧键 `controller_driver` 的默认值 0（SDL3）一次性迁移为 AUTO，
  其余显式选择（USB / InputManager / DualSense 蓝牙）保留。
- `createAndStartBackend()`：new backend、回灌设置、`start()`、`startMirroring`。
- **兼容性监控**（`COMPATIBILITY_CHECK_INTERVAL_MS=1000`，Main 线程）：用户选 USB driver 但
  `hasSystemGamepad()` 为真且 `isUsbDriverCompatible()` 为假时自动切 SDL；支持的设备接入后恢复 USB。
  `AUTO` 模式复用同一循环，每秒重新解析并在接入设备集合变化时切换 backend。
- `isUsbDriverCompatible()`：遍历 `UsbManager.deviceList`，用各控制器 `canClaimDevice` 判断。
- `systemGamepads()`：遍历 `InputDevice`，过滤 `SOURCE_GAMEPAD/SOURCE_JOYSTICK`，排除 `VirtualGamepad`。

> thread：生命周期/切换/镜像 collect 均在 `Dispatchers.Main.immediate`；
> `isUsbDriverCompatible`/`hasSystemGamepad` 也在 Main（每秒一次）。
>
> 后台输入：`onPause`/`onResume` 调用 `setBackgroundInputActive`；`backgroundSyncJob`
> 在后台把 `_controllerState` 变化推给 `ViewModel`（覆盖 USB / SDL3 HIDAPI 轮询后端），
> 事件型后端由 `EvdevInputSource` 接管；backend 的镜像在 `backgroundInput != null` 时暂停。

### 4.3 SdlPhysicalControllerBackend

`input/SdlPhysicalControllerBackend.kt`（约 1090 行）。SDL3/HIDAPI 后端。

- 专用轮询线程 `GkmeSdlPoll`，每 2ms `nativePollState`；每 50 帧刷 USB 设备列表、每 125 帧刷控制器列表。
- `nativeInit()` 在返回前完成一次设备枚举，因此 `AUTO` 选驱时可以立即读取 `nativeGetControllerButtonMask` 判定背键。
- Android key/motion 事件经 `SdlPlatform` → native。
- **`nativePollState` out 布局**（`SdlNative.kt:58-61`）：
  `0 buttons, 1 lx, 2 ly, 3 rx, 4 ry, 5 lt, 6 rt, 7 dpad, 8 touchCount,
   9/10 touch0 x/y, 11/12 touch1 x/y, 13 touchpadTouch, 14 touchpadClick, 15 valid`。
- 传感器：`nativePollSensor` 返回 6 float（gyro0..2, accel0..2）。
- **振动策略**：优先 Android `Vibrator`（InputDevice 马达），SDL HIDAPI 仅作 fallback
  （SDL queued write 丢 stop 会永久 latched）。
- 触摸板：`assignSlots` 改编自 Moonlight（GPLv3），`canonicalSlots` 恒输出两个稳定 slot；
  坐标硬编码 1919/942。
- LED：`hasLed → nativeSetControllerLed`；`hasPlayerLed → playerIndex=bitCount-1`。

> thread：`pollLoop` 专用线程直接写 `StateFlow`；`handleKeyEvent/handleMotionEvent` 由 Main 调用；
> 触摸板状态可能同时来自 Main 与 pollLoop，二者通过 `_controllerState.value` 的
> read-modify-write 存在丢更新风险。

### 4.4 UsbPhysicalControllerBackend

`input/UsbPhysicalControllerBackend.kt`（约 770 行）。GKME-USB 驱动后端。

- 实现 `UsbDriverListener`，bind `UsbDriverService`；收到 `deviceAdded/Removed`、
  `reportControllerState/Motion/TouchpadEvent`。
- 轴：driver 的 float（-1..1）→ `*32767` Short；扳机 `*255`；陀螺仪 deg/s → rad/s。
- 触摸：driver 归一化 0..1 → `*1919/*942`，分配 2 个 slot。
- 额外支持 DualSense voice-coil PCM / 控制器音频 / Switch HD rumble（见 [usb-drivers.md](usb-drivers.md)）。
- 常量：`TRIGGER_DIGITAL_THRESHOLD=0.5`、`VOICE_COIL_SILENCE_TIMEOUT_NS=200ms`、
  `PLAYER_LED_PATTERNS=[0x04,0x0A,0x15,0x1B,0x1F]`。
- **互斥**：voice-coil 活跃时 HID 马达置 0，避免 DualSense 音频/震动 ping-pong。

### 4.5 InputManagerPhysicalControllerBackend

`input/InputManagerPhysicalControllerBackend.kt`。直接调用 Android 系统的 InputManager 驱动后端。

- 设备枚举：用 `InputManager.inputDeviceIds` 过滤 `SOURCE_GAMEPAD/SOURCE_JOYSTICK`，排除 `VirtualGamepad`；
  注册 `InputManager.InputDeviceListener` 监听增删改并刷新列表。
- 事件：MainActivity 转发来的 key/motion 事件在此直接解码（标准 Android 手柄映射），不经过 SDL/USB HID。
  - 按键：`KEYCODE_BUTTON_*` / `KEYCODE_DPAD_*` / `KEYCODE_MEDIA_RECORD(分享)` → `GamepadState` 位。
  - 轴解析对齐 Moonlight `createInputDeviceContextForDevice`：先识别扳机对
    （`LTRIGGER/RTRIGGER` → `BRAKE/GAS` → `BRAKE/THROTTLE`）；若都无则 `RX/RY` 视为右摇杆、
    `Z/RZ` 视为扳机（老 DS4 例外）；否则右摇杆取 `Z/RZ`，缺省回退 `RX/RY`。每设备结果缓存于 `axisMaps`。
  - 摇杆 → Short，扳机 → 0..255；十字键由 `AXIS_HAT_X/Y` 合并。
- 陀螺仪 / 加速度计：通过 `device.sensorManager`（`InputDevice.getSensorManager`，
  Android 12+ 起支持）注册 `TYPE_GYROSCOPE` / `TYPE_ACCELEROMETER`，输出 rad/s 与 m/s²。
- 触摸板：Android 手柄触摸板以 `SOURCE_TOUCHPAD` 独立设备或捕获指针形式出现；
  连接触摸板手柄时通过 `onPointerCaptureNeeded(true)` 让 `GamepadLayout` 进入捕获模式，
  其 `onTouchpadEvent` 经 `setCapturedTouchpadState` 回填。`hasTouchpad` 检查触摸板 MotionRange
  或同 vendor/product 的兄弟设备。
- 震动（执行器顺序对齐 GKME 的 SDL 后端）：quad（恰好 4 马达且均支持幅度）用
  `[低频, 高频, 扳机L, 扳机R]`，dual（恰好 2 马达）用 `[低频, 高频]`，否则回退 legacy
  `device.vibrator`；单马达用 `min(255, 低频*0.8 + 高频*0.33)` 模拟幅度。
  注意：Android VibratorManager 的枚举顺序与 SDL 相反，因此这里与 Moonlight 默认顺序
  `[高频, 低频]` 相反（Moonlight 的 `enableFlipRumbleFF` 相当于这里的行为）。
  API 33+ 使用 `VibrationAttributes.USAGE_MEDIA`。
  **仅在幅度全为 0 时 `vm.cancel()`**，非 0 时直接 `vm.vibrate(combo)`（新组合会替换旧效果，
  且避免高频流下 `cancel→vibrate` 竞争导致残留）。手机多马达路径启动于 `VibratorManager`，
  停止时也必须 `manager.cancel()`，只 cancel 默认马达会漏掉其余马达。
- 不可用能力：自适应扳机、LED（返回默认/`false`）。

### 4.5.1 JoyConPairPhysicalControllerBackend（蓝牙 Joy-Con 双手柄）

`input/JoyConPairPhysicalControllerBackend.kt` + `JoyConPlayerLights.kt`。把 Android 系统蓝牙已配对的
左右 Joy-Con（`057E:2006` / `057E:2007`）合并成一个逻辑手柄，输入继承 InputManager 后端。

- 输出通过隐藏 Bluetooth HID Host profile 直写 `0x01` 输出报文（`AndroidBluetoothHidHostTransport`）：
  连接时为每只 Joy-Con 下发启用震动（子命令 `0x48`）与玩家灯 1（子命令 `0x30`）。
- **HD 震动**：`controllerSupportsHdRumble` 返回真，`setControllerHdRumble` 用
  `HdRumbleCodec.writeClassicSide` 编码左右两个 4 字节经典 side 写入报文字节 2..9，并保留最新值
  在发送失败时重试；普通马达/游戏 rumble 通过 `driveRumbleOutput` 映射到固定频段的 HD 震动。
  停止/断开/切换驱动时发送中性震动报文，避免 Joy-Con 残留震动。
- 仅支持改驱动 `JOY_CON_PAIR`（实验性），`AUTO` 不会自动选择；需授予 `BLUETOOTH_CONNECT` 权限。

### 4.6 后台输入（悬浮 / 切后台）

悬浮模式执行 `moveTaskToBack(true)` 后 Activity 暂停、失去窗口焦点，Android 只把
key/motion 事件派发给前台焦点窗口，`dispatchKeyEvent` / `onKeyDown` 等不再被调用。
问题分成两类：

1. **事件型 backend**（InputManager、DualSense 蓝牙）：后台完全收不到事件；
2. **轮询型 backend**（USB 驱动、SDL3 HIDAPI）：状态还在更新，但 ViewModel 只在
   Activity dispatch 时被同步，后台状态也会丢。

对应的两层修复：

- **状态推送（所有 backend）**：`PhysicalControllerHandler.backgroundSyncJob` 在
  `backgroundInputActive` 时收集 `_controllerState` 并调用 `onStateChanged`
  （即 `MainActivity.syncPhysicalControllerState`），所以 USB / SDL3 HIDAPI 在后台照常工作；
- **evdev 输入源（事件型 backend）**：`EvdevInputSource` 配合 Shizuku 用户服务直接读
  `/dev/input/event*`，不依赖窗口焦点。

```mermaid
flowchart LR
    PAD["实体手柄"] --> K["内核 HID 驱动"]
    K --> EV["/dev/input/event*"]
    EV --> US["Shizuku 用户服务<br/>shell + input 组"]
    US -->|"AIDL oneway，8 字节/事件"| SRC["EvdevInputSource"]
    SRC --> PCH["PhysicalControllerHandler<br/>_controllerState"]
    USBb["USB / SDL3 HIDAPI<br/>轮询 backend"] --> PCH
    PCH -->|"backgroundSyncJob"| VM["GkViewModel"]
```

- **触发**：`MainActivity.onPause()` → `setBackgroundInputActive(true)`；
  `onResume()` → `false`（停止并输出一帧全松开状态）。启动延迟 250 ms，避免转屏/
  对话框造成的焦点抖动反复开关。
- **镜像门控**：backend 的 `controllerState` / `isConnected` 只在 `backgroundInput == null`
  时镜像；evdev 接管期间忽略 backend 的旧状态。
- **权限**：用户服务以 shell（uid 2000）运行，`Groups` 含 `1004(input)`，与
  `adb shell getevent` 相同；App 进程本身无权读 evdev。
- **不抢焦点**：evdev 支持多读者，系统 InputFlinger 仍然把同一份事件投递给前台游戏。
- **接管范围**：`INPUT_MANAGER`、`DUALSENSE_BLUETOOTH` 总是启用；`GKME_USB` 仅在
  驱动没有拿到设备（USB 权限被拒/驱动异常）时兜底——驱动成功 claim 时会 detach 内核
  HID，evdev 节点本身也会消失；`SDL3` P1 暂不接管（`ControllerInfo.id` 是 SDL instance
  id，HIDAPI 的 USB 路径已由轮询推送覆盖）。
- **设备匹配**：按 `InputDevice.name + vendorId + productId` 匹配主手柄节点；触摸板节点
  按相同的 `uniq`（蓝牙 MAC / uhid 标识）或名称前缀匹配。GKME 自建虚拟手柄通过
  `uniq` 以 `GKME-` 开头、或 `Xbox One S Controller` 且 `uniq`/`phys` 为空来排除——
  不能只按 vid/pid，因为真实 DualSense 也是 `054c:0ce6`。
- **事件编码**：native `evdev_reader.c` 用 `poll + read`，每条事件编码为 8 字节
  （`type:u16, code:u16, value:i32`，小端），最多 64 条一批，oneway Binder 回传。
  空闲时 100 ms 超时唤醒一次，有事件时立即返回。
- **解码**：主手柄节点映射 `BTN_SOUTH/EAST/WEST/NORTH`、`BTN_TL/TR/TL2/TR2`、
  `BTN_SELECT/START/MODE/THUMBL/THUMBR`、`ABS_X/Y/RX/RY`、`ABS_Z/RZ`（或
  `ABS_GAS/BRAKE`）、`ABS_HAT0X/Y`；触摸板节点映射 `ABS_MT_*`、`BTN_TOUCH`、
  `BTN_LEFT`（触摸板按压）。`EV_SYN/SYN_DROPPED` 时清空状态，避免丢事件后摇杆卡住。
- **输出不变**：震动/LED/自适应扳机仍由当前 backend 负责；evdev 只接管输入状态。
  陀螺仪/加速度继续走 backend 的 `InputDevice.getSensorManager()`（传感器与窗口焦点无关）。
- **AIDL**：`IGamepadService.listEvdevDevices/startEvdevCapture/stopEvdevCapture`
  （事务号 11/12/13），回调接口 `IEvdevListener`。接口/原生行为变化后
  `ShizukuServiceBinding` 的 `.version()` 必须递增（当前 8）。

#### 进程保活（SessionKeepAliveService）

后台输入修好之后，进程本身仍会被系统按 cached 进程回收（尤其是本机模式关闭
「自动进入悬浮模式」、或 WiFi/蓝牙控制端切到后台时）。因此只要会话处于运行状态，
就额外持有一个 `specialUse` 前台服务：

```mermaid
flowchart LR
    S["会话运行中<br/>phase != IDLE"] --> C{"已有前台服务？"}
    C -->|"悬浮 / 被控端"| OWN["FloatingOverlayService<br/>ControlledHostService"]
    C -->|"否"| K["SessionKeepAliveService<br/>specialUse"]
    K --> P["进程保持 FGS<br/>oom ≈ 50"]
```

- **触发**：`MainActivity.syncSessionKeepAlive()` 在连接状态变化、`onPause`、退出悬浮
  模式时调用；会话结束（`stopServer` → `IDLE`）或 Activity `onDestroy` 时停止。
- **互斥**：悬浮模式的 `FloatingOverlayService`、被控端的 `ControlledHostService`
  本身就是前台服务，此时不再启动 `SessionKeepAliveService`，避免两条常驻通知。
- **通知**：channel `session_keepalive`、id `4103`，`IMPORTANCE_LOW` + silent，
  点击回到 `MainActivity`；`START_NOT_STICKY`，进程被杀后不会留下没有功能的空通知。
- **启动/停止竞态**：服务内部维护 `IDLE / STARTING / RUNNING` 状态。`STARTING` 期间收到
  停止只置 `stopAfterStart`，等 `startForeground()` 成功后再 `stopSelf()`；`RUNNING` 的
  停止延迟 500 ms，期间重新 `start` 会取消。否则 `stopService()` 可能落在新的
  `startForegroundService()` 之后，系统销毁 ServiceRecord 后仍抛
  `ForegroundServiceDidNotStartInTimeException`，把应用打崩。
- **效果**（Xiaomi 23117RK66C / Android 16 实测）：按 Home 后进程从
  `cch/top-sleeping` 变为 `FGS`（`oom cur=50`），`adb shell am kill` 不会回收；
  去掉前台服务后同样的命令会立刻杀掉进程。
- **厂商限制**：`specialUse` + 保活悬浮窗足以挡住系统的 cached 回收与「后台暂停」，
  MIUI/HyperOS 实测无需开启「自启动」或修改省电策略也能保活；但用户「强行停止」、
  清理后台仍会结束服务。
- **悬浮窗保活**：`KeepAliveOverlay` 在 FGS 之外再挂一个 1×1、窗口级 `alpha=0` 的
  `TYPE_APPLICATION_OVERLAY`（与 gkd 相同做法）。AOSP 的 `Session` 会记录应用自己的
  overlay 表面并置 `hasOverlayUi`，`OomAdjuster` 据此给 `PERCEPTIBLE_APP_ADJ`
  （procState `IMPORTANT_FOREGROUND`），进程不再进入 cached 列表，因而不会被
  cached-app freezer / 部分 ROM 的「后台暂停」命中。没有悬浮窗权限时自动跳过；
  被控端 `ControlledHostService` 与 `SessionKeepAliveService` 共用这套实现。
  入口：被控端页面的「后台保活」卡片，以及主界面「设置 → 杂项 → 后台保活」。
- **免手动授权**：两项授权都是 shell 能直接改的系统状态，因此会话开始时
  `KeepAliveGrants` 会通过 Shizuku 用户服务静默执行
  `cmd appops set <pkg> SYSTEM_ALERT_WINDOW allow` 与
  `cmd deviceidle whitelist +<pkg>`（AIDL 事务 21/22）；只有 Shizuku 未运行/未授权
  时才退回系统设置页。授权结果以 `Settings.canDrawOverlays` /
  `PowerManager.isIgnoringBatteryOptimizations` 复核。

**限制**：

- evdev 拿不到只存在于厂商 HID 报告里的按键（例如 Xbox Elite 背键）；带背键的手柄在
  后台会回退到标准按键集。
- 切换瞬间如果某个键正被按住，evdev 只会在下一次状态变化时收到它（启动/停止时会输出
  一帧中性状态，避免卡键）。
- 设备热插拔由 1 s 兼容性监控重新绑定；evdev 节点本身不做 inotify。
- SDL3 的 Android-driver 手柄（例如部分蓝牙手柄）仍不在 P1 覆盖范围内。

### 4.7 SdlNative / SdlPlatform / AudioOutput

| 文件 | 职责 |
|------|------|
| `input/SdlNative.kt` | `libgkme_sdl.so` 的 JNI 声明（手柄/传感器） |
| `input/SdlPlatform.kt` | 初始化 SDL Java glue（`org.libsdl.app.*`），转发 key/motion 事件 |
| `audio/AudioNative.kt` | `libgkme_audio.so` 的 JNI 声明（AAudio） |
| `audio/AudioOutput.kt` | 通过 `AudioManager` 枚举设备，AAudio 优先、AudioTrack 回退 |
| `cpp/audio_out.cpp` | AAudio 低延迟输出（共享/独占模式） |

- `SdlPlatform.ensureCore` 先调 `nativeGetControllerCount()` 触发 `libSDL3.so` 的 `JNI_OnLoad`，
  再 `SDL.setupJNI/initialize/setContext`。应用**不继承 `SDLActivity`**，把 SDL 当 library 使用，
  因此事件需自行 forwarding。
- 音频**完全不经过 SDL3**：`AudioOutput` 用 `AudioManager.getDevices(GET_DEVICES_OUTPUTS)` 枚举，
  过滤掉听筒（`TYPE_BUILTIN_EARPIECE`）等无用输出，内置扬声器统一显示为“手机扬声器”，
  优先打开 AAudio 低延迟流（`AAUDIO_PERFORMANCE_MODE_LOW_LATENCY`，独占失败后重试共享），
  打开失败才回退到 `AudioTrack`（`PERFORMANCE_MODE_LOW_LATENCY` + `setPreferredDevice`）。
- `AudioOutput`：`HANDLE_VOICE_COIL=1`、`HANDLE_CONTROLLER_AUDIO=2`；
  `DEFAULT_DEVICE=0`（系统默认）与 `AudioDevice.AUTO_SOUND_DEVICE_ID=0` 使用同一 sentinel。

---

## 5. 自适应扳机

### 5.1 AdaptiveTriggerEffect

`input/AdaptiveTriggerEffect.kt`。解析 PC 的 11 字节效果包，抽象为“扳机位置 → 振幅(0..255)”曲线。

- 模式：`ZONE` / `RANGE` / `FROM_POSITION`。
- 常量：`SIMPLE_FEEDBACK=0x01`、`SIMPLE_WEAPON=0x02`、`OFF=0x05`、`SIMPLE_VIBRATION=0x06`、
  `LIMITED_FEEDBACK=0x11`、`LIMITED_WEAPON=0x12`、`FEEDBACK=0x21`、`BOW=0x22`、`GALLOPING=0x23`、
  `WEAPON=0x25`、`VIBRATION=0x26`、`MACHINE=0x27`；OFF 集合含 `0x00,0xFC,0xFD,0xFE`。
- 阻力类效果 `risingOnly=true`，只在实际按压加深时震动。
- `vibrationPacket(amplitude, freq)` 合成 DualSense `0x26 Vibration` 包；频率字节必须非 0。

### 5.2 AdaptiveTriggerHandler

`input/AdaptiveTriggerHandler.kt`。路由 PC 效果到选定执行器。

- 方法 `@Synchronized`（网络线程调 `onEffects`/`onTriggerRumble`，Main 调 `setTarget`）。
  高频的 `onTriggerPositions`（由实体扳机移动驱动）在专用单线程 `GkmeAdaptive` 上渲染，
  且只保留最新位置（队列容量 1 + `DiscardOldestPolicy`）：渲染可能触发阻塞 HID `bulkTransfer`（最长 1s），
  放 UI 线程上会连带冻结 `_gamepadState` 的产生，导致网络上行发送停滞。
- 目标分支（`AdaptiveTriggerTargetType`）：`NONE` / `PHONE_MOTOR` / `CONTROLLER_MOTOR` / `CONTROLLER_TRIGGER`。
- `rumbleActive`（Xbox 扳机）优先于效果字节；`swapAdaptiveTriggers` 交换左右。
- DualSense 支持 `hasAdaptiveTrigger` → 原生效果；仅 `hasTriggerRumble` → 扳机震动；否则手柄马达。
- 转手柄马达（`CONTROLLER_MOTOR` / `CONTROLLER_TRIGGER` 兜底）时同样携带效果的原生频率：目标支持
  `hasHdRumble`（Switch Pro/Pro 2）或语音线圈（DualSense）时经 `AudioPlaybackService` 以 HD 频带 /
  合成音圈音调下发，其余手柄忽略频率走幅度马达。该 HD/音圈输出**优先于同手柄的游戏 rumble**
  （`PhysicalControllerHandler.setAdaptiveTriggerActive` 抑制基马达/语音线圈马达）。见 [haptic.md](haptic.md)。

---

## 6. 物理手柄重映射目录

`model/PhysicalControllerMapping.kt`：

- `PhysicalInputKind { BUTTON, JOYSTICK, TOUCHPAD }`。
- `PhysicalInput(key, label, kind, defaultOutputs, bitMask)`。
- `PhysicalInputMapping(outputs, gyroActivate, comboTiming, comboIntervalMs)`。
- `PhysicalInputs`：
  - 背键位：`PADDLE_R1=0x400000`(bit22) … `PADDLE_L2=0x2000000`(25)（需与 `sdl_bridge.cpp` 一致）。
  - `STANDARD_BUTTON_MASK`、`BUTTONS`、`GYRO_ONLY`、`ALL`。
  - `byKey / defaultOutputsFor / isPaddle / PADDLE_MASK`。
- 语义：映射缺失键 = 用默认；空 outputs 显式禁用。
- 摇杆：`PhysicalStickSettings(deadZone, reverseDeadZone, curve, mode, mouseSensitivity, directions)`：
  - `PhysicalStickMode { FOUR_WAY, EIGHT_WAY, LEFT_STICK, RIGHT_STICK, MOUSE }`；`mode = null`
    表示原生（左摇杆→左轴、右摇杆→右轴，旧预设行为不变）。
  - `PhysicalStickDirection` 共 8 个（上/下/左/右 + 四个斜向），`ordinal` 即 `directions`
    的存储索引；`PhysicalStickDirectionSettings(outputs, comboTiming, comboIntervalMs)`
    让每个方向独立绑定组合键与时序。
  - `mouseSensitivity`（10–300%，默认 100）只影响鼠标模式。
  - `directions` 缺省索引按“未绑定”处理，末尾默认项在写入时裁掉。
- 触摸板：`PhysicalTouchpadSettings(mode, mouseSensitivity, scrollSensitivity,
  invertScrollV, invertScrollH, singleTapAction, twoFingerTapAction,
  doubleTapDragAction, oneFingerSwipeAction, twoFingerSwipeAction)`：
  - `PhysicalTouchpadMode { NATIVE, MOUSE }`。`NATIVE` 保持旧行为，原样透传
    `touchpadX/Y/touchpadTouch/touches`；`MOUSE` 把这些原生触摸字段清空，改由手势产生
    鼠标位移 / 滚轮 / 按键。
  - 触摸板按压仍作为普通实体按键（`TOUCHPAD_CLICK`）走按键映射，不在触摸板页重复配置。
  - 最多两指，因此手势只有单击 / 双指点击 / 双击后拖动 / 单指滑动 / 双指滑动；
    手势动作复用 `MouseGestureAction`（点击类只能选点击动作，滑动类可选移动 / 拖拽 / 滚动）。
  - `input/PhysicalTouchpadGesture.kt` 的 `PhysicalTouchpadGestureRecognizer` 是纯 JVM
    手势识别：按触点快照差分计算平均位移，
    位移超过 `MOVE_SLOP_UNITS=8` 才从点击转为滑动；短于 `TAP_TIMEOUT_MS=200ms`
    且未移动才触发轻点。双击窗口 `DOUBLE_TAP_WINDOW_MS=250ms`。
  - 鼠标灵敏度 100% = 1 个触摸板坐标单位映射 1 px；滚动灵敏度 100% =
    1 个坐标单位产生 `SCROLL_UNITS_PER_TOUCHPAD_UNIT=0.5` 个滚轮单位，可反转横/纵向。
    WiFi/USB 使用 120 计数的高精度滚轮；蓝牙 / 本机按传统单位下发，因此在
    `GkViewModel` 中再除以 `33`（与屏幕鼠标板一致）。
  - 轻点在 `GkViewModel` 中按下后延迟释放（40ms）；若第二击在释放前到达，
    `DragStart` 会取消这次释放并保持按键，无缝衔接触摸板拖拽。

`GkViewModel.applyPhysicalMappings` 把 raw 输入映射成 output bits / 负键盘码 / 陀螺激活；
`PHYSICAL_TRIGGER_MAP_THRESHOLD=128`。摇杆映射在塑形之后生效：

- **塑形与映射模式无关**：只要配置了死区/反死区/曲线，无论摇杆映射到轴、鼠标还是 4/8 向
  按钮，都先套用同一套 `StickShaping`；只有塑形参数全为默认值时才原样透传。
- `input/PhysicalStickRouting.kt` 负责纯路由：交叉到左/右摇杆、转鼠标（归一化速度 ×
  各自的 `mouseSensitivityScale`），以及 4/8 向判定（阈值 `DIRECTION_THRESHOLD=0.5`；
  4 向取主导轴，8 向两轴各自过阈值即斜向）。
- 4/8 向模式不产生隐式 D-pad，而是把当前方向的方向输出交给 `physicalComboSequencer`
  （每根摇杆一个 source：`stick:left` / `stick:right`）。方向切换时整体替换目标，因此
  两个方向的输出有重叠也不会互相取消。
- 鼠标模式在发送循环（`startPeriodicSendLoop` / `startSensorSendLoop`）里按时间积分，
  因为 `onPhysicalControllerInput` 只在控制器状态变化时回调，摇杆保持不动时不会继续触发。
  满偏转速度 `PHYSICAL_STICK_MOUSE_SPEED_PX_PER_SEC=2000`，累加器保留不足 1 px 的余量。
- 屏幕摇杆同步走 `GkViewModel.publishStickOutput()`（合并触摸/实体手柄/宏/体感，发布到
  `stickOutput`）。它在 `onPhysicalControllerInput`、宏设值/释放、体感循环与发送循环里都会调用，
  因此服务未启动时实体手柄仍能即时驱动屏幕摇杆，而不是等到下一次发送周期。

### 6.1 组合键时序

`input/ComboSequencer.kt` 把映射输出（负值 = 键盘 scan code，非负值 = 手柄/鼠标 bit）
从目标列表转成 HID 变化：

- `SIMULTANEOUS`：一次 `applyChanges(down, up)`，保持原有单报文同时按下。
- 顺序模式：按下按映射列表顺序逐项发送，松开按相反顺序发送；每一步间隔由
  `ComboTiming.effectiveIntervalMs` 决定（分帧 16 ms / 自定义 1–100 ms）。
- 每个来源（自定义按钮、按键盘区域、音量键、物理手柄整体、摇杆方向）各有独立状态；
  持续更新的物理映射用幂等 `setTarget`，目标不变时不会重启序列。
- 物理端有多个并发 source 时，`appliedOutputs()` 返回所有来源已应用输出的并集，
  `GkViewModel.applyPhysicalComboChanges` 据此重建 bit 与键盘状态，释放一个来源不会
  松开另一个来源仍按住的输出。

`GkViewModel` 中 `phoneComboSequencer` 处理屏幕自定义控件与音量键，
`physicalComboSequencer` 处理物理手柄映射与摇杆方向输出。

### 6.2 实体触摸板手势

`PhysicalTouchpadSettings.mode = MOUSE` 时，`onPhysicalControllerInput` 把后端给出的
`touches`（最多两个稳定 slot）交给 `PhysicalTouchpadGestureRecognizer`，并把事件应用到：

- `Move` → `GamepadState.mouseDx/Dy`
- `Scroll` → `mouseWheel/mousePan`
- `Tap` → `mouseGestureButtons`（与屏幕鼠标板共用，上报时与 `mouseButtons` 取并集）
- `DragStart/DragEnd` → 按住 / 释放对应鼠标键

手势只由触摸板快照驱动，因此不额外启动定时发送：发送循环会像处理屏幕鼠标板一样
把累积的鼠标字段随下一帧发出。触摸板按压、陀螺仪激活等仍由原有物理按键映射处理。

---

## 7. 枚举

| 文件 | 内容 |
|------|------|
| `model/MouseGestureAction.kt` | `NONE/MOVE_CURSOR/LEFT_CLICK/RIGHT_CLICK/MIDDLE_CLICK/LEFT_DRAG/RIGHT_DRAG/MIDDLE_DRAG/SCROLL`；`TAP_ACTIONS`/`SWIPE_ACTIONS`/`DRAG_ACTIONS`；`isDrag`/`mouseButtonBit` |
| `PhysicalTouchpadMode`（同上文件） | `NATIVE/MOUSE`，实体手柄触摸板映射模式 |
| `model/SlideDirection.kt` | `DOWN/UP/LEFT/RIGHT` + `jsonValue` |

> `fromString/fromName` 未知值分别静默回退 `DOWN`/`NONE`。

---

## 8. 已知问题 / 注意事项

| 问题 | 证据 |
|------|------|
| [已修复] `SensorHandler` 旋转矢量分支 `quat[3]` 恒 0，且绕过 `remapToOrientation` | `SensorHandler.kt:152-183` |
| [已修复] `TYPE_ROTATION_VECTOR` 注册但无处理分支 | `SensorHandler.kt:64` |
| [已修复] `SdlPhysicalControllerBackend` 的触摸板状态存在 Main/pollLoop 竞争 | `commitTouchpad` vs `updateStateFromNative` |
| [已修复] SDL 触摸坐标硬编码 1919/942 | `SdlPhysicalControllerBackend.kt:757-758, 917-918` |
| `nativeGetControllerMotorCount` 为占位值，实际优先 Android 马达数 | `SdlPhysicalControllerBackend.kt:259-263` |
| [已修复] `PhysicalControllerHandler.controllerHasGyro` setter 为空 | `PhysicalControllerHandler.kt:88` |
| [已修复] USB 后端 `supportedButtons` 恒为 `STANDARD_BUTTON_MASK`，不反映真实能力 | `UsbPhysicalControllerBackend.kt:377` |
| `inputControllerIndex` 是“连接列表索引”，backend 重建后语义可能漂移 | `PhysicalControllerHandler` |
| `AdaptiveTriggerHandler` 频率取“较响通道”，GALLOPING/MACHINE 两通道频率可能不同 | `AdaptiveTriggerHandler.kt:152-165` |
| `GamepadState.buttons` 为 `UInt` 而部分常量是 `Int` | `GamepadState.kt:44-65` |
| [已修复] `SensorHandler.computeWorldDelta` 含线性加速度耦合 | `SensorHandler.kt:93-128` |
| [已修复] 悬浮模式/切后台后实体手柄输入丢失（Activity 失焦） | §4.6 `EvdevInputSource` + `evdev_reader.c` |

---

## 9. 相关文档

- USB 驱动原始解析：[usb-drivers.md](usb-drivers.md)
- 触屏如何产生 `GamepadState`：[view-ui.md](view-ui.md)
- 自适应扳机下游（手机马达/音圈）：[haptic.md](haptic.md)
- 上报协议：[protocol.md](protocol.md)
