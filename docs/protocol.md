# 协议与接口

> 覆盖：protobuf 报文、UDP/USB/蓝牙 GKME 帧格式、WiFi/USB/蓝牙发现与握手、DSU、经典蓝牙 HID 报告、AIDL 接口。
>
> 相关代码：`android/src/main/proto/gamepad_state.proto`、`service/UdpService.kt`、`service/UsbService.kt`、
> `service/BluetoothGkmeService.kt`、`service/FramedStreamConnection.kt`、`service/DsuCodec.kt`、
> `service/GamepadStateMapper.kt`、`service/ClassicHidTransport.kt`、
> `aidl/com/zyz4/gkme/controlled/*.aidl`、`cpp/gkme_hid_descriptors.h`。

---

## 1. 总览

GKME 的线上协议统一以 **protobuf**（lite runtime）描述，三种传输共用同一套消息，仅**帧格式**不同：

| 传输 | 方向 | 帧格式 | 端口 |
|------|------|--------|------|
| UDP (WiFi) | 双向 | `[1 byte type][protobuf]` | 37284 |
| USB (adb) | 双向 | `[4 byte BE length][1 byte type][protobuf]` | 37284（loopback） |
| USB (AOA) | 双向 | `[4 byte BE length][1 byte type][protobuf]` | 配件 bulk 端点 |
| 蓝牙 GKME (BLE GATT) | 双向 | `[4 byte BE length][1 byte type][protobuf]` | BLE 广播服务 UUID + GATT 连接 |
| DSU | 双向 | 独立二进制协议（非 protobuf） | 发现 26761 / 数据 26760 |
| 经典蓝牙 HID | 设备→主机 | HID report（非 protobuf） | — |

被控端模式在 WiFi 上复用同一 UDP 协议（角色反转）。

```mermaid
flowchart LR
    APP["GkViewModel / ConnectionManager"]
    APP -->|GamepadInput 0x02| UDP/UDP
    PC["PC 端"]
    PC -->|ServerToClient 0x01| UDP
    PC -->|ClientToServer 0x00| UDP
```

---

## 2. `gamepad_state.proto`

文件：`android/src/main/proto/gamepad_state.proto`。`java_package = com.zyz4.gkme.proto`，
`java_multiple_files = true`。PC 端命名空间为 `GKME.Protocol`（C#）。

### 2.1 上行（手机 → PC）

```proto
message ClientToServer {
  oneof payload {
    Hello hello = 1;
    MicrophoneFrame microphone_frame = 2;
  }
}

message Hello {
  uint32 protocol_version = 1;   // 当前 = 1
  string device_name = 2;
  uint32 controller_index = 4;
  string mac_address = 5;        // 实为 Settings.Secure.ANDROID_ID
}

// 手机麦克风上行：单声道 PCM。sample_rate_hz/bits_per_sample 为实际上行格式（WiFi/USB 为
// 48 kHz 16-bit，BLE GKME 降采样为 4 kHz 有符号 8-bit），电脑端负责展开/重采样到虚拟手柄的
// 麦克风端点（DS4 单声道 16 kHz / DualSense 双声道 48 kHz）。
message MicrophoneFrame {
  uint32 sample_rate_hz = 1;
  uint32 channels = 2;          // 固定 1
  uint32 bits_per_sample = 3;   // 固定 16
  uint32 frame_index = 4;
  uint32 sample_count = 5;
  bytes pcm = 6;
}

message GamepadInput {
  uint32 buttons = 1;            // GKME 自定义按键位掩码（见 §8.1）
  sint32 left_stick_x = 2;
  sint32 left_stick_y = 3;
  sint32 right_stick_x = 4;
  sint32 right_stick_y = 5;
  uint32 left_trigger = 6;       // 0..255
  uint32 right_trigger = 7;      // 0..255
  uint32 dpad = 8;               // hat：1 上 2 下 4 左 8 右
  float  gyro_x/y/z  = 9..11;    // rad/s
  float  accel_x/y/z = 12..14;   // m/s²
  uint32 battery_level = 16;     // 0..100
  bool   is_charging = 17;
  repeated TouchPoint touches = 22;
  sint32 mouse_dx = 23;
  sint32 mouse_dy = 24;
  sint32 mouse_wheel = 25;
  sint32 mouse_pan = 26;
  uint32 mouse_buttons = 27;     // bit0 左 / bit1 右 / bit2 中 / bit3 后退 / bit4 前进
  repeated uint32 pressed_scan_codes = 28;   // HID Keyboard/Keypad 用法 ID（Usage 0x04..0xFF）
  uint32 keyboard_modifiers = 30;            // bit0 LCtrl … bit7 RGui
  PrecisionTouchpad precision_touchpad = 31; // 精确触摸板（存在 = 有效帧）
}

message PrecisionTouchpadContact { uint32 id = 1; uint32 x = 2; uint32 y = 3; }

message PrecisionTouchpad {
  repeated PrecisionTouchpadContact contacts = 1;  // 当前按下的触点，空 = 全部抬起
  uint32 buttons = 2;                              // bit0 左键 … bit4 前进
}

message TouchPoint { uint32 id = 1; uint32 x = 2; uint32 y = 3; bool active = 4; }
```

**注意**：gyro/accel 三元组在**全零时被省略**（`GamepadInputProcessor.toProto`），表示“该帧无传感器数据”。

### 2.2 下行（PC → 手机）

```proto
message ServerToClient {
  oneof payload {
    CompactFrame compact_frame = 11;   // 振动 + 扳机 + LED + 测试音
    TriggerEffects trigger_effects = 2;
    Disconnect disconnect = 3;
    ServerHello server_hello = 7;
    AudioFrame audio_frame = 8;
    LedState led_state = 9;
    TestTone test_tone = 10;
    HdRumble hd_rumble = 12;
  }
}

message CompactFrame {               // 单 UDP 包内原子处理，避免同端点 bulkTransfer 竞争
  Vibration vibration = 1;
  TriggerEffects trigger_effects = 2;
  LedState led_state = 3;
  TestTone test_tone = 5;
}

message Vibration { uint32 large_motor = 1; uint32 small_motor = 2; }

message TriggerEffects {
  bytes left_trigger_effect = 1;     // DualSense 自适应扳机 11 字节效果
  bytes right_trigger_effect = 2;
  optional uint32 left_trigger_rumble = 3;   // Xbox 脉冲扳机，与行程无关
  optional uint32 right_trigger_rumble = 4;
}

message LedState { uint32 color = 1; uint32 player_led = 2; }  // color=0xRRGGBB，player_led 位掩码

message AudioFrame {
  uint32 sample_rate_hz = 1; uint32 channels = 2; uint32 bits_per_sample = 3;
  uint32 frame_index = 4; uint32 sample_count = 5; bytes pcm = 6;
  uint32 codec = 7; // 0 = 4 声道 16-bit 交错 LPCM；1 = BLE 紧凑 IMA-ADPCM
}

message TestTone { bool enabled = 1; }   // DualSense 扬声器 1 kHz 本地合成
message ServerHello {
  uint32 protocol_version = 1; string host_name = 2;
  uint32 max_downlink_rate_hz = 3; uint32 recommended_uplink_interval_us = 4;
}
message HdRumble {                 // Switch Pro 本地合成参数（左右各高低频 + 幅度）
  float left_high_freq_hz=1; float left_high_amp=2;
  float left_low_freq_hz=3;  float left_low_amp=4;
  float right_high_freq_hz=5; float right_high_amp=6;
  float right_low_freq_hz=7;  float right_low_amp=8;
}
message Disconnect { string reason = 1; }
```

> `TriggerEffects.left/right_trigger_rumble` 使用 `optional`：**未设置 = 无扳机震动源；显式 0 = 合法停止值**。
> 收到 rumble 字段走 Xbox 脉冲扳机通路，否则把 effect 字节块转发给自适应扳机处理。

---

## 3. UDP(WiFi) 帧与发现握手

`service/UdpService.kt`。手机是 UDP server，端口 `37284`；对**每个本机 IPv4 地址**各绑一个 `DatagramSocket`。

### 3.1 帧格式

```
[1 byte type][protobuf payload]
```

| type | 名称 | 方向 | payload |
|------|------|------|---------|
| `0x00` | `TYPE_CLIENT_TO_SERVER` | PC → 手机 | `ClientToServer` |
| `0x01` | `TYPE_SERVER_TO_CLIENT` | PC → 手机 | `ServerToClient` |
| `0x02` | `TYPE_GAMEPAD_INPUT` | 手机 → PC | `GamepadInput`（键盘报告也复用它） |

手机接收端只处理 `0x01`（`UdpService.kt:253`）。

### 3.2 发现（广播）

手机周期性向 `255.255.255.255:37284` 发送**纯文本**（非 protobuf）：

```
GKME|<deviceName>|<mac>
```

周期约 1s，每个本机地址各一个广播协程。`<mac>` 实为 `Settings.Secure.ANDROID_ID`
（`ConnectionManager.getMacAddress()`），用作稳定设备标识。

### 3.3 握手时序

```mermaid
sequenceDiagram
    participant P as 手机 (GKME)
    participant C as PC
    P->>C: UDP 广播 "GKME|name|mac"
    C->>P: ServerToClient (任意非 DISCONNECT)
    P->>C: ClientToServer.Hello{protocol_version=1, device_name, mac_address}
    C->>P: ServerToClient ...
    loop 每帧
        P->>C: GamepadInput (0x02)
    end
    Note over P: 3s 无包 → LISTENING，恢复广播并 2s 一次向已知地址重发 Hello
```

- 收到任意非 `DISCONNECT` 的 `ServerToClient` 且当前 `activeProtocol != WIFI` 时，手机触发 `doReconnect()`，
  切换 `activeProtocol=WIFI` 并回发 `Hello`（`ConnectionManager.kt:532-551, 685-694`）。
- **未校验来源端口**：`pcAddress` 的端口硬编码为 `PORT`（`UdpService.kt:255`），PC 必须从 37284 源端口发包。

---

## 4. USB(ADB) 帧

`service/UsbService.kt`。手机是 loopback TCP server，绑定 `127.0.0.1:37284`；PC 经
`adb forward tcp:<local> tcp:37284` 接入。复用完全相同的 protobuf 消息，帧格式：

```
[4 byte big-endian length][1 byte type][protobuf payload]
```

- `length` 计入 type 字节 + payload。
- type 常量与 UDP 相同（`0x00/0x01/0x02`）。
- `MAX_FRAME = 16 MiB`；超出即断开连接。
- 握手与 UDP 平行：收到非 `DISCONNECT` 且 `activeProtocol != USB` 时 `doUsbConnect()` 回发同一个 `Hello`。
- bind 失败会回退到 `ServerSocket(PORT)`（通配地址），以应对部分设备 adbd 的地址解析差异。

---

### 4.1 蓝牙 GKME（BLE GATT）

`service/BluetoothGkmeService.kt`。蓝牙模式下的「连接 GKME」（`bluetoothTransport = GKME`，与原有
蓝牙 HID 二选一）：手机同时作为 BLE 广播者和 GATT server，电脑端 GKME 作为 BLE central 连接。
发现与数据链路都只使用 BLE，不依赖经典蓝牙、inquiry 或系统配对。

- 服务名 `GKME`，服务 UUID：`7c4f2d6e-9a1b-4e3f-8c5d-2b6a8e0f4c71`；
  TX 特征（手机 → 电脑，Notify）：`7c4f2d6e-9a1b-4e3f-8c5d-2b6a8e0f4c72`；
  RX 特征（电脑 → 手机，Write / Write Without Response）：`7c4f2d6e-9a1b-4e3f-8c5d-2b6a8e0f4c73`
  （电脑端 `Core/Bluetooth/BluetoothGkmeProtocol.cs` 同值）。
- 发现：手机启动服务后广播可连接的 BLE 广告包（含 128-bit 服务 UUID），扫描响应携带手机蓝牙名称；
  电脑端只扫描该服务 UUID，匹配后显示 Bluetooth 卡片。没有 300 秒可被发现窗口限制，也不需要配对。
- 传输：GATT 按协商 MTU 分片，但 GATT 属性值上限为 512 字节（即使 MTU=517），所以两端 chunk 取
  `min(MTU-3, 512)`；两端重新拼成字节流，复用 [FramedStreamConnection](service-transport.md) 的分帧：
  `[4 字节大端长度][1 字节类型][protobuf]`。GamepadInput（含鼠标、键盘、精确触摸板、陀螺仪）、
  麦克风上行以及 ServerToClient 下行（震动、LED、音频等）原样复用。
- 低延迟：手机端把 15 ms 内排队的多个小帧合并进一条 MTU 大小的通知，避免每条 GamepadInput/麦克风帧
  单独占用一个连接事件并在协议栈里堆积数秒延迟；BLE GKME 下输入轮询率上限 60 Hz，麦克风帧在发送队列
  积压时丢弃以优先保证手柄/键鼠/触摸板响应。电脑端下行限制反馈流量：CompactFrame 最多 20 Hz（只保留
  最新状态快照），AudioFrame 以 25 Hz / 40 ms 帧持续发送（每帧约 250 字节，约 6.5 KB/s），避免写操作在
  Windows BLE 栈里无限排队。
- 握手与 USB/AOA 一致：电脑端连接并订阅 TX 通知后发送 `ServerToClient.ServerHello`；手机在 peer 打开后
  循环发送 `ClientToServer.Hello`（最多 30 次，1 秒间隔），收到任一方向消息后进入 CONNECTED 并回发带设备名/ANDROID_ID 的 Hello。
- 音频：BLE 模式下 PC 端音频下行使用 `AudioFrame.codec = 1` 的紧凑格式：40 ms 帧内包含 8 kHz 单声道
  IMA-ADPCM 控制器扬声器音频（约 32 kbit/s）与 2 kHz 立体声 IMA-ADPCM 左右音圈（约 16 kbit/s），
  每个声道块自带 3 字节预测器/步长头，丢帧不会导致解码器永久失步；手机端解码并线性插值音圈到 8 kHz 后
  交给现有 4 声道音频管线。手机麦克风上行由 48 kHz 降采样到 4 kHz 单声道有符号 8-bit（40 ms 帧，约
  4.5 KB/s），整体约 13 KB/s 双向流量，属于 BLE 下的尽力而为模式。
- 端点标识 `bt:<BLE_ADDR>`；链路断开后手机重新广播，电脑端可在同一会话上重新连接 GATT。
- 被控端支持 Windows（WinRT BLE API）与 Linux（BlueZ D-Bus：ObjectManager 发现、Device1.Connect、GattCharacteristic1 WriteValue/StartNotify/PropertiesChanged）；Linux 端需要系统总线上的 BlueZ 正在运行。

---

## 5. DSU（Emotion 兼容）

`service/DsuCodec.kt` + `service/DsuService.kt`。实现 Cemuhook/Dolphin 的 DSU 协议，版本
`1001`。端口：发现 `26761`，数据 `26760`。

### 5.1 头部（16 字节，小端）

```
magic(4) | version(2) | payloadLen(2) | crc32(4) | clientId(4)
```

- magic：服务端 `"DSUS"`，客户端 `"DSUC"`。
- CRC32 计算覆盖 `[0,8) + 4 个零字节 + [12,end)`（跳过 CRC 字段本身）。
- **CRC 参与校验**：`decodeHeader` 计算 `computedCrc`，`DsuService` 仅在 `crcValid` 时才处理报文。
- 校验范围按**实际收到的整包长度**计算，而非头部声明的 `payloadLen`：Emotion（非标准）部分报文两者不符
  （rumble 报文声明 `12`、实际 30 字节），否则会按错误范围计算 CRC 而把报文丢弃（`DsuCodec.kt:105-114`）。

### 5.2 事件类型

| 类型 | 值 | 说明 |
|------|----|------|
| `TYPE_VERSION_INFO` | `0x100000` | 版本信息 |
| `TYPE_CONTROLLER_INFO` | `0x100001` | 连接信息（回复） |
| `TYPE_CONTROLLER_DATA` | `0x100002` | 手柄数据 |
| `TYPE_MOTOR_INFO` | `0x110001` | 马达信息 |
| `TYPE_RUMBLE` | `0x110002` | rumble（PC → 手机） |

### 5.3 数据上报

- 手机周期性向 `255.255.255.255:26761` 广播**本机 IP 原始字节**（无 DSU 头），供 PC 识别。
- 在 `26761` 监听 PC 的控制器请求，在 `26760` 收发数据。
- 一旦 `isDataActive`，数据 socket 每轮 `soTimeout=8ms` 后主动发送一帧 `GamepadData`，
  即发送节奏由超时驱动（约 125 Hz，`DsuService.kt:131-147`）。
- `GamepadData`：80 字节 payload + 4 字节 eventType。按钮三字节位映射、START/SELECT 写 255、
  摇杆右移 8 位、Y 轴取负、十字键同时写字节位与四个 0/255 通道、两路触摸（x clamp 0..3838、y 0..1884）、
  陀螺仪转 deg/s、加速度转 g 并翻转符号（`DsuCodec.kt:195-270`）。
- 受被控端 Emotion 限制：其虚拟 DS4 从不写入报告第 6 字节（PS/Home 与触摸板点击），Home 无法送达。
- 电量映射见 `batteryFromAndroid()`（`DsuCodec.kt:49-59`）。

---

## 6. 经典蓝牙 HID 报告

`service/ClassicHidTransport.kt` + `service/GamepadStateMapper.kt`。通过 Android
`BluetoothHidDevice` 注册 HID 描述符，PC 作为 HID host 连接。**不使用 protobuf**，直接发 HID report。

### 6.1 Report ID 分配

| 功能 | Report ID | 长度 | 备注 |
|------|-----------|------|------|
| Gamepad（combo） | 19 | 11 字节（Windows） | 与键鼠组合描述符 |
| Gamepad（仅手柄） | 1 | 9 或 11 字节 | 依平台 |
| Keyboard | 17 | 7 字节（modifier + 6 keys） | |
| Mouse | 18 | 9 字节（buttons + 4×int16 LE） | 传统滚轮，1 单位 = 1 格 |

### 6.2 目标平台描述符

`TargetPlatform` 决定描述符与报告布局：

- `WINDOWS` / `UNIVERSAL_KM`：11 字节手柄报告（3 字节按钮含 18 按钮 + 4×int16 轴）。
- `ANDROID` / `LINUX` / `*_GAMEPAD_ONLY`：9 字节报告（2 字节按钮 + LX/LY + hat + 右摇杆 + RT/LT）；
  Android 与 Linux 的 X/Y 位互换。
- `UNIVERSAL_KM` 仅键鼠，无手柄报告；`sendGamepadState` 在该模式下直接返回。

平台切换 `switchTargetPlatform()` 会清空软件配对、递增 `restartToken`、重新注册描述符，无需重启 App。

#### 6.2.1 真机 uhid 验证（Android 目标）

在 Android 16（SDK 36，Linux 6.1.138）上以 `shell` 身份直接写 `/dev/uhid`，用当前
`COMBO_ANDROID_HID_DESCRIPTOR` / `ANDROID_GAMEPAD_ONLY_HID_DESCRIPTOR` 创建
`BUS_BLUETOOTH(5)` 设备，再以 `UHID_INPUT2`（首字节为 Report ID）回放报告，`getevent -lt`
与 `dumpsys input` 实测：

| 报告字节 | HID usage | Linux evdev | Android |
|---|---|---|---|
| 0..1 | Button 1..15 | `BTN_GAMEPAD/EAST/C/NORTH/WEST`、`TL/TR/TL2/TR2`、`SELECT/START/MODE/THUMBL/THUMBR` | `BUTTON_A/B/C/X/Y`、`L1/R1/L2/R2`、`SELECT/START/MODE`、`THUMBL/THUMBR` |
| 2..3 | X / Y | `ABS_X` / `ABS_Y`（-127..127） | `AXIS_X` / `AXIS_Y` |
| 4 | Hat switch（1..8，0=null） | `ABS_HAT0X/0Y`（-1/0/1） | `AXIS_HAT_X/Y` |
| 5..6 | Z / Rz | `ABS_Z` / `ABS_RZ` | `AXIS_Z` / `AXIS_RZ` |
| 7 | 0xC4 Accelerator | `ABS_GAS` | `AXIS_RTRIGGER` + `AXIS_GAS` |
| 8 | 0xC5 Brake | `ABS_BRAKE` | `AXIS_LTRIGGER` + `AXIS_BRAKE` |

- 触摸板点击按 `TOUCHPAD_CLICK -> Button 3` 映射为 `BTN_C -> BUTTON_C`；HID Button 6 未使用。
- Combo 描述符（手柄 Report ID 19）会创建**手柄 / 键盘 / 鼠标三个 input 设备**，
  `InputReader` 会按相同 `uniq` 合并为一个 `KEYBOARD|GAMEPAD|MOUSE|JOYSTICK` 设备；
  键盘 Report ID 17（7 字节）与鼠标 Report ID 18（9 字节）均验证可正常出事件。
- 仅手柄描述符（Report ID 1）与 Combo 的 9 字节手柄报告完全一致。
- 滚轮已移除 Resolution Multiplier Feature：`wheel=1` → `REL_WHEEL=1`（`REL_WHEEL_HI_RES=120`），
  `wheel=120` → `REL_WHEEL=120`，`pan=1` → `REL_HWHEEL=1`；注册时 `UHID_START` flags=6，
  不再出现 Feature Report 20 的 GET/SET 请求。

### 6.3 鼠标滚轮

蓝牙描述符**不再声明 Resolution Multiplier Feature**（原 Report ID 20）。实测蓝牙主机不会
让该 Feature 生效：设备注册时虽然会收到 `SET_REPORT`，但滚轮仍按传统“1 单位 = 1 格”解释
（Android 16 / Linux 6.1 经 `/dev/uhid` 验证）。移除后 `UHID_START` 不再带 numbered-feature
标志，发送 `wheel=1` 得到 `REL_WHEEL=1`（`REL_WHEEL_HI_RES=120`），`wheel=120` 得到
`REL_WHEEL=120`。

因此 `GamepadStateMapper` 与 `MainActivityControls` 在蓝牙下统一使用 1f 传统单位（1 = 1 格），
不再按目标平台区分。WiFi/USB 仍由 GKMD 侧使用 120 计数的高精度鼠标描述符，保持 33f。
外接鼠标的 `AXIS_VSCROLL`（1 = 1 格）也直接透传，不做额外换算。

---

## 7. 被控端服务接口（被控端 / 本机模式）

`IGamepadService` 是唯一保留的 AIDL 接口：由 Shizuku 在 shell/root 进程实现，App 进程经 Binder 调用，
并定义 Shizuku 约定的退出事务 `exitService() = 16777114`（实际事务号 16777115）。高清震动
`RemoteHapticService` 已改为 App 进程内的普通 Kotlin 类，不再有 AIDL 接口。

### 7.1 `IGamepadService`（`aidl/.../IGamepadService.aidl`）

```aidl
int  createGamepad(int backend, int profile, boolean rumbleEnabled); // 返回句柄（>=0），负数为 -errno
void updateGamepad(int handle, int buttons, int leftTrigger, int rightTrigger,
            int leftX, int leftY, int rightX, int rightY,
            float gyroX, float gyroY, float gyroZ,
            float accelX, float accelY, float accelZ,
            in int[] touches);
long pumpRumbleGamepad(int handle);   // 高 16 位左、低 16 位右（注释 0..32767）
void releaseGamepad(int handle);
void releaseAllGamepads();            // 释放全部手柄，保留共享键鼠/触摸板
int  createKeyboard(boolean uhid);    // 0 成功，负数为 -errno
void updateKeyboard(int modifiers, in int[] usages);
int  createMouse(boolean uhid);
void updateMouse(int dx, int dy, int wheel, int pan, int buttons);
void releaseKeyboardMouse();
int  createPrecisionTouchpad();       // 0 成功，负数为 -errno（uhid，045E:0B0D）
void updatePrecisionTouchpad(int buttons, in int[] contacts); // [id,x,y] 三元组
void releasePrecisionTouchpad();
void releaseAll();                    // 手柄 + 键鼠 + 触摸板全部销毁
String readSystemSetting(String key);  // 以 shell 身份读取 Settings.System，null = 不存在/失败
int  grantOverlayPermission(String packageName);      // appops SYSTEM_ALERT_WINDOW allow，0 成功
int  whitelistBatteryOptimization(String packageName); // deviceidle whitelist +pkg，0 成功
void exitService();
```

- `backend`：0 = uinput（伪装 Xbox One S），1 = uhid（真实 HID 身份）。
- `profile`：uhid 时 1 = DualShock 4，2 = DualSense，3 = Switch Pro。
- **每个虚拟手柄一个句柄**：被控端每一路控制端各自创建/更新/销毁自己的手柄，
  共享键鼠与精确触摸板全进程只有一套（被控端由 `RemoteHidHub` 合并多路输入后提交）。
- `buttons` 使用 **XInput wButtons 掩码**，bit17 = 触摸板点击。
- `touches`：最多 2 点，每点 4 个 int `[id, x, y, active]`，x∈0..1919、y∈0..942。

### 7.2 高清震动 `RemoteHapticService`（`controlled/RemoteHapticService.kt`）

已不再是 AIDL 接口 / Shizuku 用户服务，而是 App 进程内的普通 Kotlin 类，直接反射调用 RichTap hidden API：

```kotlin
val  available: Boolean                    // 是否支持 RichTap hidden API
val  version: String                       // RichTap core 版本
fun  startPattern(heJson, loop, interval, amplitude, freq): Boolean
fun  stop()
fun  startEffect(heJson): Boolean          // 无参 start()，事件自带参数
val  playerType: Int                       // 0 Google / 1 Tencent / 2 RichTap / 4 PWLE
fun  supportsRealtimeAdjustment(): Boolean
fun  updateParameter(intensity, frequency): Boolean
```

详见 [haptic.md](haptic.md)。

---

## 8. 载荷语义参考

### 8.1 `GamepadInput.buttons`（`model/GamepadState.kt`，GKME 自定义掩码）

| 位 | 值 | 含义 |
|----|----|------|
| 0 | `0x1` | A |
| 1 | `0x2` | B |
| 2 | `0x4` | X |
| 3 | `0x8` | Y |
| 4 | `0x10` | LB |
| 5 | `0x20` | RB |
| 6 | `0x40` | LT（数字） |
| 7 | `0x80` | RT（数字） |
| 8/9 | `0x100/0x200` | SELECT / START |
| 10/11 | `0x400/0x800` | L3 / R3 |
| 12..15 | `0x1000..0x8000` | 十字键上/下/左/右 |
| 16 | `0x10000` | HOME |
| 17 | `0x20000` | 触摸板点击 |

`GamepadState` 内部另有鼠标键位（bit19-21 = `0x80000/0x100000/0x200000`）与
`MIC_MUTE`（bit18 = `0x40000`）；物理手柄背键位在 bit22-25（`PhysicalInputs.PADDLE_*`），
不属于基础 18 键位布局，仅用于映射输出。

> 该位布局由 GKME 自定义，**并非 XInput**。仅在被控端经 `GamepadInjector.toXInputButtons`
> 翻译成 XInput wButtons 后才写入 `IGamepadService.update`（见 §7.1）。

### 8.2 dpad

同时存在两套表示：`buttons` 中的十字键位（`0x1000..0x8000`）与独立的 `dpad` hat 字段
（1 上 / 2 下 / 4 左 / 8 右）。汇总时由 `GkViewModel.syncDpadFromButtons` 折叠。

### 8.3 鼠标

`mouse_dx/dy/wheel/pan` 为 `sint32`（协议支持高精度，WIFI/USB 下不再截断 ±127）。
屏幕鼠标按钮与鼠标板手势分别写入 `mouseButtons` 与 `mouseGestureButtons`，序列化时取并集。

### 8.4 键盘

`pressed_scan_codes` 为 HID Keyboard/Keypad 用法 ID（Usage，字母 0x04..、数字 0x1E..；
与 `MainActivityControls.Kb` 一致）；`keyboard_modifiers` 为 HID 修饰位掩码
（bit0=LCtrl … bit7=RGui）。键盘报告在 WiFi/USB 下复用 `GamepadInput`（type `0x02`），
在蓝牙下走 Report ID 17。

### 8.5 精确触摸板

`GamepadInput.precision_touchpad` 是 **proto3 message 字段**，因此有明确的存在性：

- 字段不存在 = 本帧没有精确触摸板更新，接收方保持现状。
- 字段存在 = 全量状态；`contacts` 只列当前按下的触点，空列表表示全部抬起。
- 坐标 `x/y` 为 Windows Precision Touchpad 描述符的逻辑范围 **0..4095**（左上为 0,0），
  最多 5 点；`id` 在同一触点按下到抬起的生命周期内保持稳定。
- `buttons` 为触点板按键位掩码（bit0 左键 … bit4 前进）。内置描述符只声明 Button 1，
  因此当前只有左键会写入 HID 报告；轻点、双指滚动等手势由 Windows 根据原始触点识别。

来源：布局中的“触摸板（鼠标）”控件开启 `precisionTouchpad` 后，直接把
`MotionEvent` 的多指绝对坐标（按控件旋转映射）写入 `GamepadState.precisionTouchpad`，
由周期发送循环整帧下发。**蓝牙模式不支持**该字段，控件会回退到原有鼠标手势路径。

接收端：

- PC（GKME-Windows）：用 GKMD 的 `precision-touchpad` persona（Microsoft `045E:0B0D`，
  5 触点，110×70 mm）创建虚拟 USB/IP 设备，`GKController.SubmitTouch` 负责按描述符打包。
- 被控端/本机（GKME）：懒创建同样的 uhid 设备（profile 12），由
  `IGamepadService.createPrecisionTouchpad/updatePrecisionTouchpad` 注入。

---

## 9. 已知问题 / 注意事项

| 问题 | 证据 |
|------|------|
| UDP `pcAddress` 端口硬编码为 `PORT`，忽略实际源端口 | `UdpService.kt:255` |
| [已修复] DSU CRC 按头部声明长度计算，导致 Emotion 的非标准 rumble 报文（声明 12、实际 30 字节）被误判为校验失败而丢弃，震动不播放；现按实际整包长度校验。Home 受被控端限制无法映射 | `DsuCodec.kt:105-114` |
| [已修复] `Hello.mac_address` 名为 MAC 实为 `ANDROID_ID`（本地方法已改名为 `getDeviceId`，协议字段名保留） | `ConnectionManager.kt:884-892` |
| 蓝牙主机到设备输出报告（振动）未处理 | `ConnectionManager.handleBtOutputReport` 空实现 |
| `GamepadState.buttons` 为 `UInt`，部分常量声明为 `Int`，比较需 `toUInt()` | `GamepadState.kt:44-65` |
| AIDL `pumpRumble` 注释写 0..32767，被控端按 65535 归一 | `IGamepadService.aidl:27`；`ControlledHostManager.kt:483-484` |

---

## 10. 相关文档

- 传输层实现与状态机：[service-transport.md](service-transport.md)
- 输入如何组装成 `GamepadInput`：[input.md](input.md)、[view-ui.md](view-ui.md)
- 被控端 AIDL 实现与虚拟 HID：[controlled-native.md](controlled-native.md)
- HD 震动 HE 格式：[haptic.md](haptic.md)、[richtap-hd-vibration.md](richtap-hd-vibration.md)
