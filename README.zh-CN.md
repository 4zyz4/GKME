<p align="center">
  <img src="android/src/main/res/mipmap/icon.png" alt="GKME" width="128"/>
</p>

<h1 align="center">GKME</h1>

<p align="center">
  <strong>G</strong>amepad <strong>K</strong>eyboard <strong>M</strong>ouse <strong>E</strong>mulator<br/>
  also. <strong>G</strong>eneral <strong>K</strong>ey <strong>M</strong>apping <strong>E</strong>ngine
</p>

<p align="center">
  <a href="https://github.com/4zyz4/GKME/stargazers"><img src="https://img.shields.io/github/stars/4zyz4/GKME?logo=github&label=星标&color=yellow" alt="GitHub 星标数"/></a>
  <a href="https://github.com/4zyz4/GKME/releases"><img src="https://img.shields.io/github/downloads/4zyz4/GKME/total?logo=github&label=下载量&color=brightgreen" alt="总下载量"/></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-blue.svg" alt="License: GPL v3"/></a>
  <a href="https://gkme.databk.top"><img src="https://img.shields.io/badge/website-gkme.databk.top-blue?logo=googlechrome&logoColor=white" alt="官方网站"/></a>
</p>

<p align="center">
  <a href="README.md">English</a> | <strong>简体中文</strong>
</p>

把你的 Android 手机变成一台虚拟游戏手柄！也可以是虚拟键盘、鼠标！支持 WiFi 局域网、USB 直连与蓝牙直连。

- 💬 软件 QQ 群：**639317971**
- 🌐 官方网站：[gkme.databk.top](https://gkme.databk.top)
- 💻 电脑端仓库：[4zyz4/GKME-Windows](https://github.com/4zyz4/GKME-Windows)
- 🕸️ 网页手柄仓库：[4zyz4/GKME-Web](https://github.com/4zyz4/GKME-Web)
- 📖 开发者内部架构文档见 [`docs/`](docs/README.md)（协议、传输、输入、UI、震动、被控端与原生等）

## 目录

- [应用截图](#应用截图)
- [核心概念](#核心概念)
- [功能特性](#功能特性)
- [快速上手](#快速上手)
- [下载与构建](#下载与构建)
- [系统要求](#系统要求)
- [同类项目对比](#同类项目对比)
- [开源协议](#开源协议)
- [赞助](#赞助)
- [鸣谢](#鸣谢)

---

## 应用截图

<p align="center">
  <img src="screenshots/gamepad-zh.png" alt="完整控制器布局的屏幕手柄" width="100%"/>
</p>

<p align="center">
  <img src="screenshots/connection-zh.png" alt="连接方式与工作模式" width="49%"/>
  <img src="screenshots/layouts-zh.png" alt="带图形预览的布局预设" width="49%"/>
</p>

<p align="center">
  <img src="screenshots/appearance-zh.png" alt="实时预览的外观自定义" width="49%"/>
  <img src="screenshots/vibration-zh.png" alt="高清震动与按钮触感" width="49%"/>
</p>

---

## 核心概念

GKME 围绕两个维度组织功能：**连接方式**决定输入如何送达目标设备，**工作模式**决定手机在链路中扮演的角色。

### 连接方式

| 连接方式 | 说明 | 依赖条件 |
|----------|------|----------|
| **WiFi 局域网** | 自动发现或手动输入 IP 连接，UDP + protobuf 通信，支持自动重连；可切换「作为控制端」（默认）或「作为被控端」 | 手机与电脑在同一局域网 |
| **USB (ADB)** | 数据线直连，电脑端经 `adb forward` 与手机通信，无需局域网、延迟更低；USB 发现与 WiFi 广播对齐。在 USB 模式下选择 **ADB** chip | 手机端开启 USB 调试；电脑端具备 adb |
| **USB (AOA)** | 同一根数据线，无需 adb、无需 USB 调试：电脑把手机切换为 Android Open Accessory，通过配件端点传输。在 USB 模式下选择 **AOA** chip（默认） | 手机 USB 模式为「文件传输（MTP）」；首次使用可能需要在电脑端安装 WinUSB 驱动 |
| **蓝牙 HID** | 手机模拟为蓝牙 HID 手柄，直接连接电脑或另一台手机；支持 Windows / Android / Linux，可选「仅手柄」或「通用键鼠」模式 | Android 9+ |
| **蓝牙（连接 GKME）** | 手机与被控端 GKME 通过 BLE GATT 直连（手柄、键鼠、精确触摸板、震动、LED 支持；音频与麦克风在 BLE 下大幅降采样且为尽力而为）。在蓝牙模式的「蓝牙传输方式」中选择 **连接 GKME**，启动服务后手机广播可连接的 BLE GKME 服务，被控端出现蓝牙卡片即可连接 | 被控端需 GKME（Windows 或带 BlueZ 的 Linux 支持 BLE GATT 传输）；无需配对 |
| **Emotion (DSU)** | 兼容 [EMotion](https://github.com/DecidedX/EMotion-Desktop) 软件的 DSU UDP 协议 | — |
| **本机 (Shizuku)** | 无需任何电脑或其他设备，经 Shizuku + uinput 在当前设备创建虚拟手柄 | 安装并启动 Shizuku |

### 工作模式

| 模式 | 手机角色 | 说明 |
|------|----------|------|
| **控制端** | 输入源 | 把触摸、体感、实体手柄等输入发送到电脑（WiFi / USB / 蓝牙 / DSU） |
| **被控端** | 接收方 | 可同时接收多台控制端的输入——每台控制端各自创建一个虚拟手柄，虚拟键盘/鼠标与精确触摸板则由所有控制端共享并合并输入；支持注入模拟键盘与鼠标，以前台服务常驻 |
| **本机模式** | 输入源 + 接收方 | 自己既当控制端又当被控端，创建本地虚拟手柄并进入悬浮模式 |
| **悬浮模式** | 覆盖层 | 应用最小化，手柄以悬浮窗浮在其他应用之上，边玩边操控 |
| **网页手柄** | 浏览器作控制端 | 被控端内置 HTTP + WebSocket 服务器（端口 37285），局域网内浏览器打开地址或扫码即可控制，无需安装电脑端（可开启 HTTPS 使用体感） |

> 多设备场景：广播与握手携带设备标识 (ANDROID_ID)，便于区分与连接；被控端扫描到同一设备的多个 IP 时使用合并卡片。

---

## 功能特性

### 🎮 设备模拟与输入

| 功能 | 说明 |
|------|------|
| **触屏手柄** | 完整模拟：ABXY 按键、摇杆、十字键、线性扳机、肩键、DS4 触摸板 |
| **键盘和鼠标** | 完整键盘映射和鼠标控制；触摸板支持多点触控、滚轮与 7 种可自定义手势，滑动判定距离可配置；自定义按键盘支持四向 / 八向模式 |
| **音量键映射** | 支持为手机音量键设置组合键 |
| **组合键时序** | 映射组合键支持同时按下（默认）、分帧按下或 1–100 ms 自定义按下间隔，让 Ctrl+C 等组合键更稳定 |
| **体感操控** | 支持手机/外接手柄的陀螺仪与加速度计，可映射为鼠标/摇杆/手柄输入，支持死区/反死区与加速度计转向 |
| **灵敏度曲线** | 陀螺仪/加速度计转摇杆与陀螺仪转鼠标共用灵敏度曲线，支持多点编辑与全屏放大编辑 |
| **外接手柄转发** | OTG 或蓝牙接入实体手柄（SDL3 + HIDAPI，另有自研 GKME-USB 驱动），支持多手柄同时接入，全部按键均可自定义映射，与触屏操作一起转发 |
| **息屏模式** | 进入息屏模式后屏幕关闭，服务继续运行以省电 |

### 🎨 自定义与外观

| 功能 | 说明 |
|------|------|
| **按键布局自定义** | 布局完全可自定义，支持拖拽调整位置和大小，可导入导出 JSON 布局 |
| **宏** | 在主界面录制手柄、键盘、鼠标输出，用曲线/点预览并裁切首尾，单宏导入导出；可映射到圆形/矩形宏按键，支持独占、长按触发与循环模式 |
| **布局预设系统** | 新建、复制、重命名、删除预设，图形化预览 |
| **按键显示样式** | Xbox / PlayStation / Nintendo Switch 三种按键样式，Shift 按下时显示上档字符 |
| **外观定制** | 背景、按钮、摇杆、触摸板等均支持纯色或图片自定义，控件不透明度可调（默认 100%），可导出为 ZIP 配置，颜色可绑定手柄 LED |
| **布局全局设置** | 陀螺仪设置升级为全屏全局设置页，实体手柄与音量键映射迁入其中，配置随布局预设保存 |
| **过渡动画** | 设置页切换、编辑布局浮窗与参数切换均带过渡动画 |
| **更新检查** | 每 3 天通过 GitHub Releases API 静默检查一次新版本；发现更新时提示可前往官网下载，也可关闭该版本的提示（关于页可随时手动检查） |

### ⚡ 震动与反馈

| 功能 | 说明 |
|------|------|
| **振动反馈** | 按键按下/释放振动；游戏震动可映射到手机/手柄马达，强/弱震动可自由分配并可交换左右马达 |
| **Android 16+ 包络震动 (PWLE)** | 手机马达在 Android 16+ 上用原生 PWLE 播放 PCM2PWLE 生成的振幅/频率包络，归属高清震动（type 4） |
| **Switch Pro HD 震动** | 手机本地合成 Switch Pro HD 震动，并将电脑端 PCM 转为 Switch HD 震动 |
| **手柄音频/音圈马达** | 手机扬声器与控制器音频优先走 AAudio 低延迟直连（失败回退 AudioTrack）；实体 DualSense 扬声器播放 PC 音频，支持音圈马达震动 |
| **自适应扳机** | 接收 PC 下发的 DualSense 自适应扳机效果，经 USB 转发到实体手柄 |
| **LED 同步** | 转发手柄 LED 颜色与玩家指示灯，外观颜色可绑定 LED 实时跟随 |

### 🖥️ 电脑端与协议能力

| 功能 | 说明 |
|------|------|
| **Switch Pro / Joy-Con 模拟** | 电脑端可经 USB 模拟 Switch Pro 手柄与双 Joy-Con，双 Joy-Con 支持 HD 震动，震动参数由手机端本地合成 |
| **多平台兼容** | Windows / Android / Linux HID 报告映射 |
| **可变轮询率** | 支持 30-1000 Hz 可选轮询率 |
| **电量同步** | 手机电量和充电状态可被 Steam 识别（仅限 WiFi DS4 和 DS5 模式） |
| **多手柄支持** | 输入、体感、音频、震动与自适应扳机均可分别选择设备 |

---

## 快速上手

### WiFi 连接

手机和电脑连上同一个 WiFi，打开 App，点击启动服务即可被发现，电脑端点击连接即可。也可以手动输入 IP 连接。

### 蓝牙连接

打开 App 的蓝牙模式，可选择两种蓝牙传输方式：

- **HID 手柄**：在电脑或另一台 Android 手机的蓝牙设置中搜索并配对，手机就会变成一个真正的无线手柄（被控端无需 GKME，但不支持震动和陀螺仪）。
- **连接 GKME**：在被控端打开 GKME（Windows 或带 BlueZ 的 Linux），在手机端选择「连接 GKME」并启动服务；手机会广播可连接的 BLE GKME GATT 服务，被控端无需配对或经典蓝牙可被发现即可自动发现这台手机并出现蓝牙卡片，点击连接即可，支持手柄、键鼠、精确触摸板、震动与 LED。BLE 下输入轮询上限 60 Hz 并对小帧合包发送；音频下行采用 40 ms 紧凑 IMA-ADPCM 帧（8 kHz 单声道扬声器 + 2 kHz 立体声音圈，约 6.5 KB/s），麦克风上行 4 kHz 8-bit（40 ms 帧，约 4.5 KB/s），在可辨认音质与 BLE 带宽之间取得平衡，不会拖慢操控延迟。

### USB 连接 (ADB)

用数据线把手机连到电脑，在 App 中选择 USB 模式。首次使用需在手机上开启 USB 调试：

1. 打开「设置 → 关于手机」，连续点击「版本号」7 次，开启开发者选项；
2. 返回「设置 → 系统 → 开发者选项」，打开「USB 调试」；
3. 用数据线连接电脑，在手机上允许该电脑进行 USB 调试。

电脑端会优先使用正在运行的 adb，其次使用 PATH / Android SDK 中的 adb，最后使用程序目录 `platform-tools` 下的内置 adb（内置 `platform-tools` 已精简为仅含 adb）。电脑端 USB 发现与 WiFi 广播对齐，检测到 USB 设备后点击「连接」即可。

USB 模式下有两个 chip 选择传输：**AOA**（默认）或 **ADB**。ADB 需要 USB 调试，电脑端通过 `adb forward` 接入。**AOA（Android Open Accessory）** 不需要 adb，也不需要 USB 调试：关闭 USB 调试是最简单的用法（保持开启时手机会以「配件 + ADB」枚举，可能需要多安装一次 WinUSB 驱动），把手机 USB 模式保持为「文件传输（MTP）」、选择 AOA 并启动服务后，电脑端会出现 AOA 卡片。电脑发送标准 AOA 握手，并通过配件的批量端点传输同样的 protobuf 帧；即使 GKME 不在前台，Android 也会通过清单里的配件过滤器拉起应用。首次连接时电脑端可能提示为该手机安装 WinUSB 驱动。使用 AOA 后拔插一次数据线即可回到 MTP/ADB。

请先在 GKME 中启动 USB 服务，再从电脑端连接。MIUI / HyperOS 等后台限制较强的系统还需要允许 GKME 自启动和后台运行，否则配件接入时服务无法拉起，电脑端会提示没有收到数据。

### 本机模式 (Shizuku)

连接方式选择「本机」，点击「启动服务」后，App 会经 Shizuku 授权在当前设备创建虚拟手柄并进入悬浮模式，无需任何电脑或其他设备。

- 首次使用需安装并启动 [Shizuku](https://shizuku.rikka.app/)，连接页会引导完成授权；未就绪时会持续轮询并在授权后自动继续启动。
- 服务运行期间每次最小化应用都会自动回到悬浮模式。
- 本机模式会创建虚拟鼠标，实体手柄映射到鼠标（或摇杆/陀螺仪转鼠标）后可正常使用；屏幕触摸板产生的移动仍不注入，避免与屏幕触摸冲突。
- 本机模式会把虚拟手柄的震动转发给所选的振动设备（手机/实体手柄）：系统设置 `vibrate_input_devices` 关闭或不存在时由 App 转发；开启时系统会把手机振动器的输出重定向到输入设备（虚拟手柄），因此不再用系统振动器转发，但手机实际走 RichTap HD 时仍由 App 转发（RichTap 不经系统振动器）。

### 被控端模式

在 WiFi「控制类型」中选择「作为被控端」，点击「启动服务」进入被控连接页面（布局与操作对标电脑端主机）。被控端扫描并可同时连接多台远端控制端：每台控制端经 Shizuku + uinput 各自创建一个虚拟手柄，虚拟键盘/鼠标与精确触摸板只创建一套并在主机侧合并所有控制端的输入（键盘修饰键按位或、按键取并集，鼠标按键按位或、相对位移逐源透传，触摸板触点按控制端分配 ID 区段）。运行期间以前台服务常驻，返回时会弹出确认框提示将停止服务。

### 网页手柄 (被控端)

被控端启动服务后会内置一个 HTTP + WebSocket 服务器（端口 37285）并托管网页手柄。同一局域网内的任意设备用浏览器打开被控端页面「网页手柄」卡片中显示的地址，或直接扫描卡片上的二维码即可把浏览器变成控制端：网页经 `/ws` 发送 `Hello` / `GamepadInput`，被控端将其桥接到本地虚拟手柄并回传震动，逻辑与电脑端网页手柄一致。卡片支持选择网卡，并显示当前 `IP:端口` 与链接二维码。

卡片上的 **HTTPS** 开关会让同一端口改用 TLS 提供页面。App 会为当前全部局域网地址生成自签名证书；手机首次打开时需要通过一次证书警告，之后页面即为安全上下文，可使用体感陀螺仪（`wss://`）。关闭开关时继续使用 HTTP。

### 悬浮模式

进入悬浮模式后 App 会最小化，游戏手柄以悬浮窗形式浮在其他应用之上，可边看攻略/视频边操控；显示按钮会继承所设透明度。首次使用需授予「显示在其他应用上层」权限。

### 外接手柄转发

把支持 Android 的手柄通过 OTG 线或蓝牙连到手机上，可用于拉伸式手柄的无线连接和体感支持：

- 支持 Xbox 360 / Xbox One / PlayStation (DS4/DS5) / Nintendo Switch Pro 等主流手柄
- 基于 SDL3 + HIDAPI，支持多手柄同时接入，可查看驱动、震动、体感、触摸板、扳机能力并重新检测
- 自研 GKME-USB 驱动可在 OTG 下接管 Flydigi APEX 6 Pro（音圈马达 + 自适应扳机渲染）、SInput（双频段震动与触摸板）与 Steam Controller 2026（Triton 8 kHz mu-law PCM 音圈）
- 支持 DualSense 自适应扳机透传、手柄 LED/玩家灯透传，以及手柄扬声器音频与音圈马达震动
- 实体手柄全部按键均可自定义映射
- 支持自定义振动反馈：强震动和弱震动可自由映射到手机马达或手柄马达，并可交换左右马达

---

## 下载与构建

### 相关仓库

GKME 由三个仓库组成：

| 组件 | 仓库 | 说明 |
|------|------|------|
| **Android 应用**（本仓库） | [4zyz4/GKME](https://github.com/4zyz4/GKME) | 手机端应用：屏幕手柄、键盘鼠标、被控端、本机模式 |
| **电脑端** | [4zyz4/GKME-Windows](https://github.com/4zyz4/GKME-Windows) | Windows / Linux 桌面接收端：虚拟手柄模拟、USB/IP、WiFi 发现、内置网页手柄服务 |
| **网页手柄** | [4zyz4/GKME-Web](https://github.com/4zyz4/GKME-Web) | 浏览器虚拟手柄，由电脑端或处于被控端模式的手机提供 |

> Android 应用通过 Git 子模块引入网页手柄，检出在 `android/src/main/assets/web`。

### 下载发行版

前往 [GitHub Releases](https://github.com/4zyz4/GKME/releases) 下载最新版本，也可以访问[官方网站](https://gkme.databk.top)了解更多信息。

### 夜间构建

夜间构建由 `master` 最新提交自动生成，发布在 [`nightly` 预发布](https://github.com/4zyz4/GKME/releases/tag/nightly)。它是**测试版本，可能包含 bug 或未完成的功能**，请不要当作日常主力版本，升级前请先备份数据。

### 自行构建

```bash
git clone --recursive https://github.com/4zyz4/GKME.git
cd GKME
./gradlew assembleDebug
```

若克隆时未加 `--recursive`，在仓库根目录执行 `git submodule update --init` 检出网页手柄子模块。

---

## 系统要求

### 运行环境

| 项目 | 要求 |
|------|------|
| 基础 | Android **8.0 (API 26)** 及以上，推荐分辨率 1080p+ |
| 蓝牙模式 | Android **9+ (API 28)** |
| 多马达支持 | Android S+ (API 31) |
| 电脑端 | Windows / Android / Linux HID 报告映射；USB (AOA) 无需 adb（首次使用可能需在电脑端安装 WinUSB 驱动）；USB (ADB) 需具备 adb（Android SDK platform-tools），也可把 `platform-tools` 放到电脑端程序目录作为内置 adb（内置版仅保留 adb） |

### 按需权限与服务

以下功能需要额外的权限或第三方服务支持：

| 功能 | 所需条件 |
|------|----------|
| 悬浮模式 | 「显示在其他应用上层」（悬浮窗）权限 |
| USB (ADB) 模式 | 手机端开启「USB 调试」（详见 [快速上手](#usb-连接-adb)）；USB (AOA) 模式无需 USB 调试 |
| 本机模式 / 被控端模式 | 安装并启动 [Shizuku](https://shizuku.rikka.app/)（通过 Shizuku + uinput 创建虚拟手柄） |
| 网页手柄 | 浏览器与被控端处于同一局域网（端口 37285） |

---

## 同类项目对比

GKME 处在“手机当手柄、Android 本机虚拟输入、DSU 体感、网页手柄”几个方向的交叉点。下表对比了有代表性的开源/免费项目，信息基于 2026 年 12 月 26 日的公开文档与仓库实现，项目功能与状态可能随版本变化。

图例：✅ 支持 · ⚠️ 部分/有限 · — 未提供或文档未提及。

### 基础能力

| 项目 | WiFi | USB | 蓝牙 | DSU | 本机 uinput | 被控接收 | 网页手柄 | 键鼠 | 体感 | 高级触觉/AT | 布局/宏 | 多手柄 | iOS | 开源 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| **GKME** | ✅ | ✅ AOA / ADB | ✅ HID / BLE | ✅ | ✅ Shizuku | ✅ | ✅ | ✅ | ✅ | ✅ PWLE / HD rumble / 音圈 / AT | ✅ | ✅ | ✅ Web | ✅ GPL-3.0 |
| [OmniPad](https://github.com/WizardOfXerox/OmniPad) | ✅ | ✅ ADB | ✅ HID | ✅ | — | — | ✅ | ✅ | ✅ | ⚠️ 基础震动 | ✅ | ✅ 16 台 | ✅ 原生 / Web | ✅ MIT |
| [NEXPAD](https://github.com/parmarsanket/NEXPAD) | ✅ | ✅ AOA / ADB | ⚠️ RFCOMM | ✅ | — | — | — | — | ✅ | ⚠️ 基础震动 | ✅ | ⚠️ | — | ✅ Apache-2.0 |
| [TouchPlay](https://github.com/shantoshdurai/touchplay-releases) | ✅ | ✅ 网络共享 | ✅ HID | — | — | — | — | ✅ | ✅ 陀螺仪瞄准 | ⚠️ 震动 | ✅ | ✅ 8 台 | — | ⚠️ 服务端 |
| [PadForge](https://github.com/hifihedgehog/PadForge) | ✅ Web / Remote Play | — | — | ✅ | — | — | ✅ | ✅ | ✅ | ✅ AT / 灯效 / 音频 | ✅ | ✅ 16 台 | ✅ Web | ⚠️ CC BY-NC-SA |
| [Monect PC Remote](https://www.monect.com/) | ✅ | ✅ | ✅ 应用内 | — | — | — | ✅ | ✅ | ✅ | ⚠️ | ✅ | ⚠️ | ✅ | — |
| [PulsePad](https://github.com/princewithwifi/PlusePad) | ✅ | ✅ ADB | — | — | — | — | — | ✅ | — | ⚠️ 基础震动 | ✅ | — | — | ✅ MIT |
| [AndroidDSU](https://github.com/PlayXboxtion963/AndroidDSU) | ✅ DSU | — | — | ✅ | — | — | — | — | ✅ | ⚠️ 震动 | ⚠️ | — | — | ✅ MIT |
| [Steam Controller for Android](https://github.com/SonicDX12/SteamController-Android) | — | ✅ OTG | ✅ BLE | — | ✅ Shizuku | — | — | ✅ Desktop | ⚠️ 已解析 | ⚠️ 基础震动 | ✅ | — | — | ✅ MIT |
| [lemoGamePad ultimate](https://github.com/Alamshowkatdar/lemoGamePad-ultimate) | ✅ | ✅ 网络共享 | ✅ HID | — | — | — | ✅ | — | ✅ | ⚠️ 基础震动 | ✅ | ✅ 8 台 | ✅ Web | ✅ MIT |
| [VGamepad](https://github.com/PJSoftCo/VGamepad) | ✅ | — | ✅ 应用内 | ✅ Cemuhook | — | — | — | ⚠️ 基础 | ✅ | ⚠️ 基础震动 | ✅ | ✅ 多台 | ✅ 原生 | — |

### 扩展对比

| 项目 | 桌面端平台 | 串流 / 预览 / 云游戏 | 触摸板 | 实体手柄接入 / 转发 | 陀螺仪瞄准 | 倾斜转向 | 宏 / 组合键 | 虚拟手柄输出 | 自适应扳机 | 音频 / 麦克风 / 灯效 | 按游戏自动切换 | 配置分享 / 导入导出 | 账号 / 广告 / 遥测 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| **GKME** | Win / Linux | — | ✅ | ✅ 多手柄 | ✅ | ✅ | ✅ 录制回放 | Xbox / DS4 / DS5 / Switch Pro / Joy-Con | ✅ | ✅ | — | ✅ JSON / ZIP | ✅ 无 |
| [OmniPad](https://github.com/WizardOfXerox/OmniPad) | Win / Linux / macOS | ✅ 画面 / 音频 | ✅ | — | ✅ | ✅ | ✅ 时序宏 | X360 / DS4 / 键鼠 | — | ⚠️ 音频 / 麦克风 | ✅ Win | ✅ 导入导出 | ✅ 无 |
| [NEXPAD](https://github.com/parmarsanket/NEXPAD) | Win | — | ✅ | — | ✅ | ✅ | — | X360 / DS4 | — | — | — | ✅ 布局导出 | ✅ 无 |
| [TouchPlay](https://github.com/shantoshdurai/touchplay-releases) | Win / Linux | ✅ 画面镜像 / 副屏 / 云游戏 | ✅ | — | ✅ | ✅ | ⚠️ 组合键 | X360 / DS4 | — | — | — | ✅ 布局代码 | ⚠️ 匿名遥测 |
| [PadForge](https://github.com/hifihedgehog/PadForge) | Win | ✅ Remote Play（画面 + 声音） | ✅ | ✅ | ✅ | ✅ | ✅ 丰富宏 | Xbox / PS / Switch / Steam / 键鼠 / VR | ✅ | ✅ | ✅ | ✅ 导入导出 | ✅ 无 |
| [Monect PC Remote](https://www.monect.com/) | Win / macOS | ✅ 画面 / 摄像头 / 虚拟副屏 | ✅ | — | ✅ 传感器 | ✅ 传感器 | ⚠️ 脚本 | X360 / DirectInput | — | — | — | ✅ 社区布局 | ❌ 广告 / 内购 / 账号 |
| [PulsePad](https://github.com/princewithwifi/PlusePad) | Win / Linux / macOS* | — | — | — | — | — | — | Xbox 360 / evdev | — | — | — | — | ✅ 无 |
| [AndroidDSU](https://github.com/PlayXboxtion963/AndroidDSU) | — | — | ✅ DSU 触摸板 | — | ✅ DSU 体感 | — | — | DSU（Cemuhook） | — | — | — | — | ✅ 无 |
| [Steam Controller for Android](https://github.com/SonicDX12/SteamController-Android) | — | — | ⚠️ 仅作鼠标 / 滚动 | ✅ Steam Controller 2026 | ⚠️ 已解析 | — | — | X360 / XOne / DS4 / DS5 / 键鼠 | — | — | ✅ | ✅ JSON 备份 | ✅ 无 |
| [lemoGamePad ultimate](https://github.com/Alamshowkatdar/lemoGamePad-ultimate) | Win / Linux | ✅ PC 画面预览 | — | — | ✅ | ✅ | — | X360 / DS4 | — | — | — | ✅ QR / 分享码 | ✅ 无 |
| [VGamepad](https://github.com/PJSoftCo/VGamepad) | Win / Linux / macOS | — | — | — | ✅ | ✅ | — | Xbox / PS / Joy-Con | — | — | — | — | ⚠️ 免费版广告 / 内购 |

说明：

- **被控接收**：Android 接收远端控制器输入，并在本机创建虚拟手柄。本表中只有 GKME 将其作为完整工作模式文档化。
- **蓝牙**：包含手机模拟蓝牙 HID、GKME 的 BLE GATT 直连，以及 Android 端经 BLE 接入手柄（Steam Controller for Android）；具体方向以单元格为准。NEXPAD 的蓝牙传输为 RFCOMM（需配合 NEXPAD Desktop，125 Hz），并非标准 HID，标为 ⚠️。
- **高级触觉/AT**：PWLE 包络、Switch Pro HD rumble、音圈音频、DualSense 自适应扳机/灯效联动；仅基础震动标为 ⚠️。
- **布局/宏**：主表为综合项；扩展表进一步拆分宏/组合键、配置分享等。仅组合键或简单脚本标为 ⚠️。
- **串流 / 预览 / 云游戏**：PC 画面或音频串流到手机/浏览器、副屏、画面预览，以及手机端云游戏叠加层；不含仅把手机画面投到 PC 的单项。
- **实体手柄接入 / 转发**：手机经 OTG/蓝牙接入实体手柄并转发，或 PC 端支持多种实体手柄作为输入并映射（PadForge、Steam Controller for Android）。
- **音频 / 麦克风 / 灯效**：手柄/手机音频回传、麦克风输入、LED/灯效同步；仅支持部分项标为 ⚠️。
- **按游戏自动切换**：根据前台游戏自动切换布局或配置；OmniPad 为 Windows 前台进程检测，Steam Controller for Android 为按应用绑定配置。
- **账号 / 广告 / 遥测**：✅ 无 = 无账号、无广告且未见遥测；TouchPlay 无账号、无广告但使用匿名 Firebase 统计；Monect 含广告、内购，部分功能需要账号。
- **OmniPad**：服务端支持最多 16 个输入槽位；串流/音频与按游戏自动切换主要由 Windows 端提供；iOS 为侧载 IPA，同时提供 Web 客户端。
- **PadForge**：v7.0.0 新增 Remote Play，可将 PC 画面与声音串流到手机、平板或另一台 PC 的浏览器，并通过触控、手柄或键鼠操作；网页手柄最多支持 16 名玩家。
- **VGamepad**：2026 年服务端新增蓝牙连接（App 与服务端配对，并非标准蓝牙 HID），支持 Windows / macOS / Linux，多台控制器可同时连接；Joy-Con/Cemuhook 数据输出到本机 `127.0.0.1:26760`，可作为 DSU 体感来源。键鼠仅支持基础 WASD/鼠标导航；免费版（Lite）含广告与内购/订阅，付费版为一次性买断；无需账号，隐私政策声明不收集数据。
- **PulsePad** 的 macOS 端目前仅启动守护进程，虚拟手柄尚未实现（表中以 `*` 标示）。
- **AndroidDSU** 无 PC 客户端，直接向支持 CemuHook 的模拟器输出 DSU；**Steam Controller for Android** 为 Android 端应用，无 PC 端平台。
- **lemoGamePad ultimate** 的 iOS 支持通过浏览器手柄（Safari iOS 13+）提供，无原生 iOS App；蓝牙 HID 模式不支持震动、画面预览与多手柄。
- **TouchPlay** 的 Android App 闭源，仅公开 PC 服务端源码；**PadForge** 为 CC BY-NC-SA 源码可见（非商业），并非 OSI 开源许可。

GKME 的差异不在任何单独一项，而在于组合：五种传输、控制端/被控端双角色、由手机自身提供网页手柄，以及深度触觉/音频整合，并共用同一套布局与映射配置。

---

## 开源协议

本项目基于 [GNU General Public License v3.0](LICENSE) 发布。

Copyright (C) 2026 4zyz4

```
This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program.  If not, see <https://www.gnu.org/licenses/>.
```

---

## 赞助

如果觉得 GKME 对你有帮助，欢迎通过微信支付或支付宝支持开发：[4zyz4/sponsor](https://github.com/4zyz4/sponsor)。

---

## 鸣谢

### 参考与衍生项目

| 项目 | 用途 |
|------|------|
| [**HIDMaestro**](https://github.com/hifihedgehog/HIDMaestro) | 虚拟手柄驱动框架 |
| [**usbip-win2**](https://github.com/vadimgrn/usbip-win2) | 电脑端虚拟 HID 设备桥接驱动 |
| [**Moonlight**](https://github.com/moonlight-stream/moonlight-android) | DualSense 触摸板识别算法参考 |
| [**Axixi2233/moonlight-android**](https://github.com/Axixi2233/moonlight-android) | GKME-USB 驱动的早期来源（已大幅改写） |
| [**ApexSenseBridge**](https://github.com/ReynArts/ApexSenseBridge) | Flydigi APEX 6 GPA6 音圈与扳机协议参考 |
| [**openflydigi**](https://github.com/mkaliaha/openflydigi) | Flydigi GPA6 协议文档参考 |
| [**qiin2333/moonlight-vplus**](https://github.com/qiin2333/moonlight-vplus) | DS 蓝牙驱动来源 |
| [**EMotion**](https://github.com/DecidedX/EMotion-Desktop) | DSU UDP 协议兼容性参考 |
| [**NEXPAD**](https://github.com/parmarsanket/NEXPAD) | AOA 2.0 配件模式与冷启动 attach 流程参考 |

### 使用的开源库

| 库 | 用途 |
|----|------|
| [SDL3 / HIDAPI](https://libsdl.org/) | 实体手柄输入与 HID 访问；Steam Controller（Triton）与 SInput 的 HID 协议参考 |
| [Dagger Hilt](https://dagger.dev/hilt/) | 依赖注入框架 |
| [Shizuku](https://shizuku.rikka.app/) | 本机模式 / 被控端模式的虚拟手柄创建授权 |
| [BouncyCastle](https://www.bouncycastle.org/) | 网页手柄 HTTPS 的运行时自签名证书 |
