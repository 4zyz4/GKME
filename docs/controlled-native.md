# 被控端与原生虚拟 HID（controlled / cpp）

> 覆盖 `android/src/main/java/com/zyz4/gkme/controlled/`、`service/KeepAliveOverlay.kt`、`cpp/uinput_gamepad.c`、`cpp/uhid_input.c`、
> `cpp/gkme_hid_descriptors.h`、`aidl/com/zyz4/gkme/controlled/*.aidl`、`AndroidManifest.xml`。
>
> 本模块让手机在没有电脑的情况下创建**本地虚拟手柄**（本机模式），或作为**被控端**接收远端输入后
> 创建本地虚拟手柄 / 键鼠。核心依赖 Shizuku 以 shell/root 身份运行用户服务，直接操作
> `/dev/uinput` 与 `/dev/uhid`。

---

## 1. 总览

```mermaid
flowchart TB
    subgraph APP["App 进程"]
        CA["ControlledActivity"]
        CHM["ControlledHostManager<br/>UDP 37284"]
        CS["ControlledSession × N<br/>每路控制端一个虚拟手柄"]
        RHH["RemoteHidHub<br/>共享键鼠 + 触摸板合并"]
        GI["GamepadInjector"]
        HI["HapticInjector"]
        RHS["RemoteHapticService<br/>进程内 RichTap"]
        SB1["ShizukuServiceBinding"]
    end

    subgraph SHELL["shell/root 用户服务进程"]
        RGS["RemoteGamepadService<br/>IGamepadService.Stub"]
        RGD["RemoteGamepadDevice<br/>System.loadLibrary(gkme_uinput)"]
    end

    subgraph NATIVE["native"]
        UI["uinput_gamepad.c"]
        UH["uhid_input.c"]
    end

    CA --> CHM
    CHM --> CS
    CS -->|updateGamepad(handle)| GI
    CS -->|键盘 / 鼠标 / 触摸板| RHH
    RHH -->|合并后提交| GI
    CA --> GI
    GI --> SB1 --> RGS
    HI --> RHS
    RGS --> RGD
    RGD --> UI
    RGD --> UH
```

- **手柄用户服务走 Shizuku**：`IGamepadService` 由 Shizuku 以 shell/root 身份运行并维护 binder；
  Shizuku 权限为应用级一次授权。
- **震动不再依赖 Shizuku**：`HapticInjector` 在 app 进程内直接实例化普通 Kotlin 类
  `RemoteHapticService` 反射调用 RichTap hidden API（前台 uid），不再有 AIDL 接口/用户服务。
- **两层保活**：被控端由 `ControlledHostService`（`specialUse` FGS）常驻，同时挂一个
  1×1 透明 `TYPE_APPLICATION_OVERLAY`（`service/KeepAliveOverlay`，做法对齐 gkd）：
  AOSP 在 `Session.onWindowSurfaceVisibilityChanged` 里记录应用自己的
  `TYPE_APPLICATION_OVERLAY` 表面，`OomAdjuster` 据此把进程从 cached 提升到
  `PERCEPTIBLE_APP_ADJ`（`has-overlay-ui`，procState `IMPORTANT_FOREGROUND`），
  cached-app freezer 不再冻结它。
  悬浮窗与电池白名单都由 `KeepAliveGrants` 通过 Shizuku 用户服务直接授予
  （`appops` / `deviceidle`，AIDL 事务 21/22），不需要用户手动开启；Shizuku 不可用时
  才回退到被控端「后台保活」卡片或主界面「设置 → 杂项 → 后台保活」的系统设置跳转。
- **两条原生路径**：uinput（伪装 Xbox One S，Linux FF 震动）与 uhid（真实 HID 身份 + HID 键鼠）。

---

## 2. Shizuku UserService 绑定

### 2.1 通用绑定器 ShizukuServiceBinding

`controlled/ShizukuServiceBinding.kt`。与业务解耦的“授权 + 绑定”封装。

构造参数：`tag / processNameSuffix / serviceClass / onConnected / onDisconnected`。

- **应用级权限共享（`ShizukuPermission`）**：Shizuku 权限按 uid 授予，与具体用户服务无关，
   因此授权状态集中在同文件的 `internal object ShizukuPermission`，所有 binding 读同一份，
   避免重复缓存 `permissionGranted` 而出现「显示已授权但操作被拒」
  或「显示已授权但操作被拒」。`requestCode`（`0x5A17`）与 `autoPrompted` / `requestInFlight`
  也在此统一管理，保证同一时刻只真正申请一次、被拒后不重复弹窗。
- **不做粘滞缓存**：`ShizukuPermission.refresh(force)` 以服务端真实返回值刷新（仅按 1s 节流），
  绑定前、授权结果回调后与 `requiredAction()` 展示前都会刷新；绑定抛 `SecurityException` /
  `IllegalStateException` 时调用 `invalidate()` 作废缓存，使界面重新提示「申请授权」。
- 状态：`binderAlive`、`permissionGranted`、`permissionDenied`、`bound`、`lastError`。
- init：
  1. 主线程 `Handler`；
   2. `Shizuku.UserServiceArgs(ComponentName(app.packageName, serviceClass.name))`，设置
      `daemon(...)`（构造参数，默认 `false`）、`processNameSuffix`、
      `debuggable(false)`、`version(8)`、`tag`；
  3. 注册 `addBinderReceivedListenerSticky`、`addBinderDeadListener`、`addRequestPermissionResultListener`。
- `requestPermission(force)`：主线程执行；先 `ShizukuPermission.refresh(force=true)`，已授权则 `ensureBound`；
  `requestInFlight` 防重入；`autoPrompted && !force` 时不再弹窗（避免反复弹窗）；`force` 清除 `denied`。
- `ensureBound`：`!binderAlive` 返回；`refresh()` 复核授权（缓存为 true 也复核），未授权则申请；否则
  `Shizuku.bindUserService(args, connection)`；捕获权限类异常后 `ShizukuPermission.invalidate()`。
  - **自愈重试**：`bound` 表示「已 `onServiceConnected`」而非「已发出绑定请求」；绑定请求在途时按
    `BIND_RETRY_INTERVAL_MS`(5s) 超时重发。因为 Shizuku 服务端启动用户服务失败/超时会直接移除记录，
    **不会回调 `onServiceDisconnected`**（`RemoteCallbackList.kill()` 不触发 `died()`），若不重发会永久
    卡在 `bound=false`、`service=null`，表现为「已授权但操作无法完成」。
- `connection`：`onServiceConnected → bound=true + onConnected(binder)`；`onServiceDisconnected → bound=false + onDisconnected()`。
- `detach`：移除监听并 `unbind`（不清空共享权限状态，避免影响其它仍在运行的 binding）。
- 常量：`SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"`；`requiredAction` 依据
  「未安装→DOWNLOAD / binder 未活→OPEN / 未授权→REQUEST_PERMISSION / 否则 NONE」。

### 2.2 AIDL 实现与退出

- `RemoteGamepadService : IGamepadService.Stub()`。
- `RemoteGamepadService` 由 Shizuku 以 shell/root 用户服务运行，支持带 `Context` 的构造器（Shizuku v13 优先）；
  `RemoteHapticService` 已改为普通 Kotlin 类，由 `HapticInjector` 在 app 进程内直接实例化，同样带 `Context` 构造器。
- App 通过 `Stub.asInterface(binder)` 拿手柄用户服务代理；震动为进程内直接调用。
- 退出事务 `exitService() = 16777114`（实际事务号 16777115）；手柄用户服务的 `exitService()` 会先
  `releaseAll()/stop()` 再 `Process.killProcess(Process.myPid())`，因为 Shizuku 不会自动杀用户服务进程。
- 接口细节见 [protocol.md §7](protocol.md#7-aidl-接口被控端--本机模式)。

### 2.3 绑定参数

| 封装 | 进程后缀 | 服务类 | daemon |
|------|----------|--------|--------|
| `GamepadInjector` | `gkme_remote_input` | `RemoteGamepadService` | false |

只有手柄走 `ShizukuServiceBinding`；绑定参数不再携带 requestCode，`daemon` 由
`ShizukuServiceBinding` 构造参数控制（当前为默认 `false`）。

---

## 3. GamepadInjector 与 HapticInjector

### 3.1 GamepadInjector

`controlled/GamepadInjector.kt`。object，持有 `service: IGamepadService?`、本机句柄 `localHandle`、`lastError`
及当前配置。设备分两类：**虚拟手柄按句柄创建**（本机模式一个、被控端每路会话各一个），
**虚拟键盘/鼠标与精确触摸板全进程共享一套**。

- `ensureServiceReady()`：只确认 Shizuku 用户服务已连接（不创建设备），供被控端多路会话共用。
- `ensureReady(rumble, mouse, backendId, profileId)` 是本机模式核心状态机：
  1. `binding==null || !binderAlive` → `lastError="Shizuku 未运行"`，false；
  2. `!permissionGranted` → 写 lastError、`requestPermission()`，false；
  3. `service==null` → `lastError="正在启动 Shizuku 用户服务…"`、`ensureBound()`，false；
  4. 配置全一致且 `localHandle>=0` → true；
  5. 配置变化 → 只销毁**本机**手柄后按新配置重建；
  6. `svc.createGamepad(backend, profile, rumble)` 返回句柄（>=0 成功）。
- `configure(backend, profile)`：设置变化时同步；若本机手柄已创建则释放并立即重建（被控端会话不受影响）。
- `createRemoteGamepad(backend, profile, rumble)` / `releaseRemoteGamepad(handle)`：
  被控端每一路会话各自创建/销毁手柄；`updateGamepad(handle, input)` 只写该句柄。
- 本机 `update` 转发：`updateGamepad(localHandle, ...)` + `submitKeyboard` + `submitMouse` + `submitTouchpad`。
- **共享设备创建与退避**：`ensureSharedKeyboardMouse(uhid, mouse)` / `ensureSharedTouchpad()`；
  后端在第一次创建时固定（`keyboardUhid/mouseUhid`），创建失败按 10s 退避重试（与电脑端一致）；
  最后一个使用者释放时销毁。
- `toXInputButtons`：GKME 位 → XInput wButtons（触摸板点击用保留位 `0x20000`，十字键写低 4 位）。
- `buildTouches`：最多 2 点 × `[id,x,y,active]`，x 0..1919、y 0..942。
- `pumpRumble(handle)`：返回 long（高 16 位左、低 16 位右）；无参重载用于本机模式。
- `refreshSystemVibrateInputDevices`：虚拟手柄创建后经用户服务以 shell 身份读取
  `Settings.System.vibrate_input_devices`（1 = 系统振动器输出被重定向到输入设备，
  本机模式不能再用系统振动器转发，否则回环），供 `ConnectionManager` 判断本机震动
  是否转发（`readSystemSetting`，null = 不存在/失败，按“未重定向”处理）。
- `updateExclusion`：按活跃手柄数量维护 `VirtualGamepad.virtualGamepadActive` 与
  `SdlNative.nativeSetVirtualGamepadExclusion`，最后一路销毁才关闭排除。
- `statusText`：按 binder/授权/service/lastError/本机手柄顺序给出用户可读状态。
- **降级**：Shizuku 未运行/未授权/服务未起 → false，由调用方轮询重试；原生库加载失败返回 `-19`（-ENODEV）；
  打开 `/dev/uinput` 或 `/dev/uhid` 失败返回负 errno。

### 3.2 HapticInjector

`controlled/HapticInjector.kt`。见 [haptic.md §3.2](haptic.md#32-hapticinjector)。

- 在 app 进程内直接实例化 `RemoteHapticService`，不经 Shizuku 授权/绑定。
- 能力查询回退：每个后加能力都 try/catch 兼容。
- 内嵌 `HapticArbiter`；`startEffect` 在实现无该通路时回退 `startPattern`。
- `isHapticReady()` 不满足时，调用方回退系统 `Vibrator`。

### 3.3 用户服务侧实现

- `RemoteGamepadService`：`gamepads: HashMap<handle, GamepadHandle(fd, backend, rumble)>` +
  `AtomicInteger kbdFd/mouseFd/touchpadFd` + 单一 `lock`。`createGamepad` 返回递增句柄，
  `updateGamepad/pumpRumbleGamepad/releaseGamepad` 按句柄查表；`releaseAllGamepads()` 释放全部手柄。
- 共享键盘/鼠标各自的 `kbdUhid/mouseUhid` 在创建时固定（`createKeyboard(uhid)` / `createMouse(uhid)`），
  与任一路手柄后端无关；`releaseAll()` 一次性销毁手柄、键鼠与触摸板。
- `RemoteHapticService`：`tryInitType2()` 失败才 `tryInitType1()`。

---

## 4. ControlledHostManager 与 ControlledHostService

### 4.1 ControlledHostManager

`controlled/ControlledHostManager.kt`。object，被控端主机：监听 GKME 协议、发现控制端、接收输入并注入本地手柄。
**支持多路控制端同时在线**（对齐电脑端 `NetworkService` 的会话账本 + `VirtualHidHub`）。

- 常量：`PORT=37284`、广播前缀 `"GKME|"`、包类型 `0x00/0x01/0x02`、设备超时 15s、输入超时 3s、
  UDP 缓冲 4MB。
- `Phase`：`IDLE/STARTING/LISTENING/CONNECTING/CONNECTED/RECONNECTING/ERROR`。
- `start()`：创建 `SupervisorJob+Dispatchers.IO` scope，`bindSockets()`，启动 `pruneLoop`/`watchdogLoop`。
- `bindSockets`：对每个本机 IP 绑 `DatagramSocket(PORT, ip)`；全部失败回退通配地址；`BindException`
  置 `portInUse`。
- `receiveLoop`：匹配 `"GKME|"` 前缀 → `handleBroadcast`；否则按首字节类型分派。
- **会话表**：`sessionMap: key → ControlledSession`（key = MAC，网页控制端为浏览器 UUID）、
  `ipToKey: IP → key`（UDP 上行路由）、`connecting: key → device`（握手中的端点）。
  `sessionMap/ipToKey/connecting/aborted` 共用 `sessionLock`。
- `sessions: StateFlow<Map<key, SessionStatus>>` 供界面显示每一路的连接/重连状态；
  `connectingIps: StateFlow<Set<IP>>` 供卡片显示“连接中…”。
- `updateDeviceModes(map)` / `updateDefaultGamepadType(type)`：由界面同步按设备记忆的类型与全局默认；
  建立会话时按 `groupKey` 解析，多路会话可以各用各的手柄类型，不再改动全局设置。
- 发现/握手：`handleBroadcast` 拆出 name/mac，命中已有会话时更新 IP 并 `onHello()`；
  `handleClientToServer` 解析 `Hello`，按 `sessionByIp` 或 MAC 命中会话；手动 IP 连接建立的
  临时以 IP 为键的会话在此 `rekeySession` 到 MAC。
- `connect(device)` / `connectWeb(device, sender)`：按 `groupKey` 去重后登记 `connecting`，
  在 IO 协程里 `openSession`（会话先注册再握手，期间即可接收上行帧）。
- `openSession`：`session.start()`（等服务就绪 → 创建手柄 → 预热共享键鼠 → 回 ServerHello → 启动震动泵）；
  失败只回收这一路，并置 `ERROR`（用户主动断开/停止服务不算失败）。
- `handleGamepadInput`：按来源 IP（网页为浏览器 device）路由到会话；`reconnecting` 或句柄未就绪时
  只刷新保活时间；否则写该会话的手柄，并把键盘/鼠标/触摸板交给 `RemoteHidHub` 合并。
- `pruneLoop`：剔除 15s 无广播且不在任一会话中的设备，每秒刷新 Shizuku 状态。
- `watchdogLoop`：逐会话检查 >3s 未收包 → `onTimeout()`（释放该会话手柄与合并状态，保留会话）。
- `disconnect(key)` / `disconnectAll()`：只结束指定会话/全部会话，并向对端发 `Disconnect(reason)`。
- `setGamepadType(key, type)`：只重建该会话的虚拟手柄。
- `onInjectorLost()`：Shizuku 用户服务断开时把全部会话标记为待重建（句柄随进程失效）。
- ServerHello：protocol=1、hostName=Build.MODEL、maxDownlinkRateHz=1000、recommendedUplinkIntervalUs=0。
- `publish`：按 `groupKey`（MAC，未知退回 IP）分组，同一物理设备多 IP 合并为一张卡。
- `updateOverallState`：按在线会话数生成通知/状态栏文案（`Connected controllers: N`）。

### 4.2 ControlledSession

`controlled/ControlledSession.kt`。一路控制端会话（对齐电脑端 `GamepadSession`）。

- 独立虚拟手柄句柄 `handle` 与 `RemoteHidHub.Source`；断开/超时只释放自己的状态。
- `start` / `onHello` / `onInput` / `onTimeout` / `onInjectorLost` / `changeGamepadType` / `close`。
- `onHello` 在句柄被超时释放后自动重建（`recreateLock` 保证与 `start`/切换类型互斥，
  不会重复创建手柄）。
- 震动泵每 8ms 读取本会话句柄；震动变化立即下发，否则每 500ms 保活（0..255 的
  `CompactFrame.Vibration`），重连中不发包以触发控制端重连。

### 4.3 RemoteHidHub

`controlled/RemoteHidHub.kt`。共享虚拟键盘/鼠标/精确触摸板与输入合并（对齐电脑端 `VirtualHidHub`）。

- **合并规则**：键盘修饰键按位或、按键取并集；鼠标按键按位或、相对位移逐源透传；
  触摸板按来源分配 `ContactIdStride=16` 的 Contact ID 区段（描述符 8 位 id，最多 16 个来源），
  合并后按注册顺序截断到 5 个触点。
- **生命周期**：第一个来源注册时创建共享设备，最后一个来源注销时销毁（本机模式占用时保留）。
- `releaseSource`：链路超时只清空该来源贡献的按键/鼠标键/触点，其它控制端保持生效。
- 设备创建失败按 10s 退避重试；后端由第一个注册来源决定（键盘/鼠标 uinput 或 uhid），
  精确触摸板恒走 uhid。

### 4.4 ControlledHostService

`controlled/ControlledHostService.kt`。前台常驻服务，防止熄屏/后台被杀。

- `ACTION_STOP="com.zyz4.gkme.action.STOP_CONTROLLED"`、`CHANNEL_ID="controlled_mode"`、
  `NOTIFICATION_ID=4102`。
- `start/stop` 用 `ContextCompat.startForegroundService` / `stopService`；`onBind` 返回 null。
- `onStartCommand`：STOP 则 `stopSelf()`；否则 `startForeground`，兜底 `GamepadInjector.init/ensureBound`、
  `ControlledHostManager.start()`；`START_STICKY`。
- `onDestroy`：取消通知任务、`ControlledHostManager.stop()`。
- 通知收集 `ControlledHostManager.state` 刷新常驻通知（`IMPORTANCE_LOW`），含“停止” action 与
  点击回 `ControlledActivity`。

### 4.5 ControlledActivity / ControlledDevice / ControlledDeviceCard

- `ControlledActivity`：初始化并绑定 injector、启动前台服务、虚拟手柄类型选择器、订阅 Flow
  （`devices`、`sessions`、`connectingIps`、`state`）；每张卡片按 `groupKey` 判断是否已连接，
  断开按钮只结束该路会话；退出确认框后停服务。
- `ControlledDevice`：单 IP 端点，`groupKey=mac 否则 ip`；网页控制端 `mac` 为浏览器 UUID。
- `ControlledDeviceCard`：同 MAC 多 IP 合并，`hasMultipleEndpoints` 决定是否展开。

---

## 5. 原生虚拟 HID

### 5.1 两条路径对比

| 维度 | uinput | uhid |
|------|--------|------|
| 设备节点 | `/dev/uinput` | `/dev/uhid` |
| 总线/身份 | `BUS_VIRTUAL` + `0x045E:0x02FD`，名 `Xbox One S Controller` | `BUS_USB` + 真实厂商/产品 |
| 描述符 | 无，直接 Linux input 事件 | `gkme_hid_descriptors.h` 真实 HID report descriptor |
| 报告 | 11 EV_KEY + 8 EV_ABS + 1 EV_SYN | 各 profile 的 HID 报告（Switch 为 12B 简单帧或 64B 全量帧） |
| 震动回读 | Linux FF（upload/erase/EV_FF） | 解析 output report |
| 支持身份 | Xbox One S、GKME 键盘/鼠标 | DS4 / DualSense / Switch Pro、HID 键鼠、精确触摸板 |
| 库 | `libgkme_uinput.so` | 同上 |

由 `VirtualGamepadType`（`model/AppSettings.kt:19-30`）的 `nativeBackend`/`uhidProfileId` 选择。

### 5.2 uinput 路径（`cpp/uinput_gamepad.c`）

- **ioctl 常量自造**，避免依赖 NDK 头版本；`struct gkme_*` 与内核 ABI 对齐。
- **Xbox One S 伪装**：`bustype=0x0006`、`vendor=0x045E`、`product=0x02FD`、名 `"Xbox One S Controller"`
  （名称是 App 排除自建虚拟手柄的依据，需与 `VirtualGamepad.kt`/`sdl_bridge.cpp` 一致）。
- 手柄能力：11 按键码 + 8 轴（左/右摇杆 ±32767、扳机 0..255、十字键 -1..1）。
- 按键/轴打包：`g_key_masks` → `g_key_codes`；十字键由 buttons 低 4 位算 hat。
- **FF 能力始终暴露**：EV_FF/FF_RUMBLE/FF_GAIN 恒注册，由 `rumble_enabled` 决定是否回传数据。
- 震动回读线程 `gkme_ff_thread`：`read input_event`，处理 `EV_UINPUT` 的 FF_UPLOAD/FF_ERASE 与 `EV_FF`；
  `gkme_recompute_rumble` 遍历最多 16 个 effect（`GKME_MAX_FF=16`），取 `strong/weak_magnitude` 最大值。
- `nativeRumble` 返回 `left<<16 | right`。
- **虚拟键盘**：`0x045E:0x00B0`、名 `"GKME Remote Keyboard"`；EV_KEY + EV_REP；
  `nativeWriteKeyboard` 为“全量状态 + 只写变化”。
- **虚拟鼠标**：`0x045E:0x00B1`、名 `"GKME Remote Mouse"`；5 键 + 6 相对轴；
  滚轮双路输出：高精度 `REL_WHEEL_HI_RES`（协议 120/格 → 系统 30/格，余量累加）与传统 `REL_WHEEL`。

### 5.3 uhid 路径（`cpp/uhid_input.c`）

- 协议结构 `gkme_uhid_*` 均 `__attribute__((packed))`；`GKME_UHID_DATA_MAX=4096`。
- 设备种类：DS4=1、DualSense=2、Switch Pro=3、Keyboard=10、Mouse=11、精确触摸板=12。
- **身份伪装**：DS4 `0x054C:0x09CC`、DualSense `0x054C:0x0CE6`、Switch Pro `0x057E:0x2009`。
- 创建走 `gkme_uk_create`（`open("/dev/uhid")` + `CREATE2`），起 `reader` 线程；
  仅 Switch Pro 额外起 `streamer` 线程（每 15000us 重发一帧当前输入模式的报告）。
- **报告格式**：
  - DS4：64 字节，`rpt[0]=0x01`；hat/face 在 `rpt[5]`，肩键在 `rpt[6]`，Guide/触摸板在 `rpt[7]`，
    LT/RT 在 `rpt[8..9]`，IMU 在 `13..24`，`rpt[33]`=触点报告数、`rpt[34]`=时间戳、触摸从 `rpt[35]` 起。
  - DualSense：64 字节，`rpt[0]=0x01`；IMU 在 `16..27`，触摸从 `rpt[33]` 起（y 按 1080/943 缩放）、`rpt[41]`=时间戳。
  - 触摸点编码对齐 hid-playstation `ps_touch_point`（DS4/DualSense 相同）：byte1=X 低 8 位、
    byte2 低半字节=X 高 4 位、byte2 高半字节=Y 低 4 位、byte3=Y 高 8 位。
  - Switch Pro **同一时刻只发一种帧形状**，由子命令 0x03 选择：
    - `0x3F`（默认）：12 字节标准 HID 手柄帧，`frame[1..2]`=16 个按键、`frame[3]` 低半字节=hat、
      `frame[4..11]`=X/Y/Rx/Ry 四个 16 位小端轴（Y/Ry 向下为正）。描述符只把 0x3F 声明为标准
      gamepad，因此 HID 栈在协议主机接管前就有可用输入。
    - `0x30/0x31`：64 字节全量 Nintendo 帧，`frame[0]=0x30`、`frame[1]=timer`、`frame[2]=0x91`、
      `frame[12]=0xB0`；12 位 nibble 打包摇杆 + 3 组 IMU。描述符把 0x30 声明为不透明 vendor 输入，
      避免把 timer/battery 字节当成按键。
- **Feature 应答** `gkme_build_feature`：DS4/DualSense 的校准/固件/MAC；键盘/鼠标 `rnum==0` 时返回
  `{0x01}`（鼠标 Resolution Multiplier 必须回有效值，否则内核写 feature 可能阻塞）。
- **Output（震动回读）** `gkme_handle_output`：`rumble_enabled==0` 时忽略（保留给不需要回读的调用方）；
  本机/被控模式均传 1，是否真正驱动振动器由 App 侧决定；
  DS4 rid 0x05、DualSense rid 0x02、Switch rid 0x01/0x10。
- **Switch 专有协议**：`gkme_switch_proprietary`（0x01/0x02/0x03）与 `gkme_switch_subcommand`
  （0x02/0x03/0x04/0x10/0x21/0x40/0x48）；`gkme_switch_spi_byte` 镜像校准数据。
  子命令 0x03 只接受 0x30/0x31/0x3F，切换输入帧形状（切换与发送共用 `dev->lock`）。
- **线程**：`gkme_uk_reader`（poll 200ms + read，处理 STOP/GET_REPORT/SET_REPORT/OUTPUT）；
  `gkme_uk_streamer`（仅 Switch Pro）。
- `nativeWriteUhid` 在 `dev->lock` 内更新 gyro/accel/touch、打包并发送，保证模式切换后
  不会发出旧形状的 Switch 帧。
- 键鼠：`nativeWriteKeyboardUhid` 写 34 字节（modifier + 保留 + 256 位位图）；
  `nativeWriteMouseUhid` 写 9 字节。
- **精确触摸板**：`nativeCreateTouchpadUhid` 创建 `045E:0B0D` 设备；`nativeWriteTouchpadUhid`
  写 35 字节（report id 1 + 5×6 字节触点 + Scan Time + Contact Count + Button 1），
  每点 `Confidence|TipSwitch`、Contact ID、X/Y（0..4095，小端）。设备由
  `GamepadInjector` 在首次收到 `GamepadInput.precision_touchpad` 时懒创建，避免未使用
  精确模式时多出一个触摸板。feature 应答：2 = 最大触点数/板类型、3 = 257 字节认证报告、
  4 = Input Mode、5 = Surface/Button Switch；`gkme_uk_reader` 的 GET_REPORT 缓冲已扩大到
  `GKME_UHID_DATA_MAX` 以容纳认证报告。

### 5.4 HID 描述符（`cpp/gkme_hid_descriptors.h`）

文件头注明「Auto-generated from GKMD StaticProfileRegistry.cs. Do not edit.」。5 个描述符：

| 描述符 | 长度 | 对应报告 |
|--------|------|----------|
| `GKMD_DESC_DS4` | 507B | `gkme_pack_ds4` 64B；feature 0x02/0x81/0x20/0xA3 |
| `GKMD_DESC_DUALSENSE` | 273B | `gkme_pack_dualsense`；feature 0x05/0x09/0x20/0x22 |
| `GKMD_DESC_SWITCH_PRO` | 149B | `gkme_switch_build_frame`：0x3F 短帧（12B）或 0x30 全量帧（64B）；0x30/0x21/0x81 为 vendor 输入 |
| `GKMD_DESC_KEYBOARD` | 68B | 标准 Boot Keyboard，报告 34B |
| `GKMD_DESC_MOUSE` | 119B | HID Mouse，报告 9B |
| `GKMD_DESC_TOUCHPAD` | 494B | Windows Precision Touchpad（5 触点，110×70 mm），报告 35B；feature 2/3/4/5（含 257B 认证报告） |

这些描述符与 `nativeWrite*Uhid` 的字节布局、`gkme_build_feature` 的 feature 长度严格对应，
是 uhid 路径被内核 `hid-playstation`/`hid-nintendo` 正确枚举的关键。

---

## 6. AndroidManifest 相关声明

- **权限**：`INTERNET`、`ACCESS_NETWORK_STATE`、`BLUETOOTH*`、`VIBRATE`、`SYSTEM_ALERT_WINDOW`、
  `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`POST_NOTIFICATIONS`、
  `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`、`moe.shizuku.manager.permission.API_V23`。
- **uses-feature**：gyroscope、BLE、USB host，均 `required=false`。
- **queries**：`moe.shizuku.privileged.api`。
- **Activity**：`.MainActivity`（launcher，landscape）、`.controlled.ControlledActivity`（exported=false）。
- **Service**：`.input.usb.UsbDriverService`、`.service.FloatingOverlayService`（specialUse:
  `floating_gamepad_overlay`）、`.controlled.ControlledHostService`（specialUse: `controlled_host_keepalive`）。
- **Provider**：`.GkmeShizukuProvider`（承继 `rikka.shizuku.ShizukuProvider`），authority
  `${applicationId}.shizuku`，permission `INTERACT_ACROSS_USERS_FULL`。子类仅把 `call` 加
  `@Synchronized`，串行化 Shizuku 服务端并发的 binder 下发，规避库内 `onBinderReceived` 竞态
  （见 §8）。

---

## 7. 关键常量

| 项 | 值 |
|----|----|
| UDP 端口 | 37284 |
| 广播前缀 | `GKME|` |
| 包类型 | 0x00 C2S / 0x01 S2C / 0x02 GamepadInput |
| 设备超时 / 输入超时 | 15s / 3s |
| Shizuku 包名 | `moe.shizuku.privileged.api` |
| Shizuku 权限 requestCode（全局共享） | `0x5A17` |
| 用户服务进程后缀 | `gkme_remote_input` |
| 退出事务号 | 16777114 |
| 原生库名 | `gkme_uinput` |
| 通知 id / 渠道 | 4102 / `controlled_mode` |
| uinput 身份 | `0x045E:0x02FD` Xbox One S |
| uhid 身份 | DS4 `0x054C:0x09CC`、DS5 `0x054C:0x0CE6`、Switch `0x057E:0x2009`、精确触摸板 `0x045E:0x0B0D` |
| FF 上限 | `GKME_MAX_FF=16` |
| 滚轮换算 | 协议 120/格 → 系统 30/格（高精度） |
| 实时调参门槛 | RichTap core 主版本 ≥ 32 |

---

## 8. 已知问题 / 注意事项

| 问题 | 证据 |
|------|------|
| `ensureReady` 默认 `rumble=true, mouse=true`；本机模式同样读回震动（是否转发见 `vibrate_input_devices`），鼠标照常创建（实体手柄映射鼠标需要） | `GamepadInjector.kt:145-150`；`MainActivitySettings.kt:1836-1839` |
| [已修复] 震动数值范围注释不一致（AIDL/注释已统一为 0..65535） | `IGamepadService.aidl:27`；`ControlledHostManager.kt:483-484` |
| `configure()` 重建沿用旧 `rumbleEnabled`，未重新同步 `mouseEnabled` | `GamepadInjector.kt:113` |
| [已修复] `swapVibrationIndex` 未接入设置（已删除未接线的字段） | `RemoteHapticService.kt:78-80` |
| `ensureReady` 自动流程只弹一次权限，拒绝后需用户手动 `force` | `ShizukuServiceBinding.kt`（`ShizukuPermission.autoPrompted`） |
| [已修复] 授权状态各自缓存导致「显示已授权但无法操作 / 显示未授权但 Shizuku 已授权」：改为 `ShizukuPermission` 应用级共享 + 每次绑定按服务端真实状态复核 + 权限异常作废缓存 | `ShizukuServiceBinding.kt`（`ShizukuPermission`） |
| [已修复] 启动时用户服务进程启动失败/超时导致「已授权但无法完成操作」：`bound` 改为以 `onServiceConnected` 为准，绑定请求按 5s 超时重发（服务端超时移除不回调 `onServiceDisconnected`） | `ShizukuServiceBinding.kt`（`BIND_RETRY_INTERVAL_MS`） |
| [已修复] 启动时 Shizuku 服务端并发下发 binder（同进程多线程），库内 `onBinderReceived` 未同步导致重复 `unlinkToDeath` 抛 `NoSuchElementException` 并回抛服务端：改用 `GkmeShizukuProvider` 串行化 `call`（升级到最新 13.1.5 仍在，属上游问题） | `GkmeShizukuProvider.kt`；`AndroidManifest.xml` |
| 设备上存在**两个 `shizuku_server` 实例**时，用户服务 token 建在一个 server、`attachUserService` 查另一个，报 `unable to find token`，两个用户服务全部连不上。App 无法选择 server，连续多次失败后置 `bindFailed` 并提示「Shizuku 服务状态异常，请重启手机后重试」；根治需重启 Shizuku/手机 | `ShizukuServiceBinding.kt`（`BIND_FAILED_MESSAGE`） |
| `VirtualGamepad` 仅含 4 个手柄身份，不含 GKME 键鼠；按 vendor/product 限定运行期排除 | `VirtualGamepad.kt:21-26` |
| [已修复] uinput Xbox 名称仅用于展示；运行期排除依据是 vendor/product，不依赖名称（文档已更正） | `uinput_gamepad.c:327-328`；`VirtualGamepad.kt:21-26` |
| [已修复] uhid 创建竞态：先起 reader 线程、后设 `rumble_enabled` | `uhid_input.c:798-803` |
| `last_report/last_len` 在 uhid 仅赋值未使用（预留） | `uhid_input.c:145-147,886-889` |
| [已修复] Watchdog 释放手柄并进入 RECONNECTING，保留会话等待 Hello 重建（设计如此，文档已更正） | `ControlledHostManager.kt:449-464` |
| 前台服务需 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`（Android 14+） | `AndroidManifest.xml:70-77` |
| `specialUse` FGS 只保证不被按 cached 回收，挡不住部分 ROM 的「后台暂停/冻结」。被控端因此额外挂 1×1 `TYPE_APPLICATION_OVERLAY`：AOSP `OomAdjuster` 对 `hasOverlayUi()` 的进程给 `PERCEPTIBLE_APP_ADJ` / `IMPORTANT_FOREGROUND`，不再进入 frozen 列表；无悬浮窗权限时自动退回纯 FGS，界面「后台保活」卡片提示授权 | `KeepAliveOverlay.kt`；`ControlledHostService.kt`；`ControlledActivity.kt` |
| 鼠标高精度 30 单位/格为实测值，不同 ROM 可能不同 | `uinput_gamepad.c:564-566` |
| uinput FF 能力恒暴露，本机/被控模式在系统里都显示为“带震动设备” | `uinput_gamepad.c:312-319` |

---

## 9. 相关文档

- AIDL 接口与协议：[protocol.md](protocol.md)
- HD 震动（进程内 RichTap）：[haptic.md](haptic.md)
- 物理手柄 USB 驱动（对照 uhid 伪装）：[usb-drivers.md](usb-drivers.md)
- 虚拟手柄类型设置持久化：[model-data.md](model-data.md)
