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

- 软件 QQ 群：**639317971**
- 官方网站：[gkme.databk.top](https://gkme.databk.top)
- 电脑端仓库：[4zyz4/GKME-Windows](https://github.com/4zyz4/GKME-Windows)
- 网页手柄仓库：[4zyz4/GKME-Web](https://github.com/4zyz4/GKME-Web)
- 开发者内部架构文档见 [`docs/`](docs/README.md)（协议、传输、输入、UI、震动、被控端与原生等）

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
| **USB (AOA)** | 默认且推荐的 USB 传输方式。无需 adb、无需 USB 调试：电脑把手机切换为 Android Open Accessory，通过配件端点传输同样的 protobuf 帧。在 USB 模式下选择 **AOA** chip | 手机 USB 模式为「文件传输（MTP）」；首次使用可能需要在电脑端安装 WinUSB 驱动 |
| **USB (ADB)** | 当 AOA 不可用或被系统限制时使用的备用方式。数据线直连，电脑端经 `adb forward` 与手机通信，无需局域网、延迟更低；USB 发现与 WiFi 广播对齐。在 USB 模式下选择 **ADB** chip | 手机端开启 USB 调试；电脑端具备 adb |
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

GKME 的两大核心特色是**高度可定制的布局系统**与**完整的宏工作流**；在此基础上，还提供全面的设备模拟、外设透传、体感、触觉、音频与连接能力。

### 自定义布局：每个控件都可细致调校

布局编辑器就是一套装在手机上的控制面板设计器。既可以从内置预设出发，也可以从零开始搭建；每个控件都能独立设置位置、大小、旋转、样式和行为参数，布局以预设形式保存并可随时切换。

#### 构建与编辑布局

| 功能 | 说明 |
|------|------|
| **内置与用户预设** | 内置完整控制器、标准 75% 键盘与鼠标预设。支持新建、复制、重命名、删除、长按拖动排序与恢复内置预设默认值，切换前可查看图形化预览。 |
| **网格与自由摆放** | 网格吸附密度可调（30–240 列，默认 120），也可完全关闭网格进行像素级自由摆放；网格只在编辑时显示。高精度坐标会持久化，调整网格密度不会改变屏幕位置，并保持与网页编辑器兼容。 |
| **直接操控** | 拖动移动控件、拖拽手柄缩放、拖动跟随区域，并以 90° 为步进旋转；浮动参数面板可拖动、可折叠。 |
| **多选编辑** | 空白处拖动框选；整组拖动并保持相对位置；双指捏合缩放单个控件或整个选区（矩形控件分别调整宽高，锁定比例的控件等比缩放）；支持批量删除。点击重叠控件会弹出选择器，用来精确选择要编辑的控件。 |
| **重叠处理** | 每个控件可设置与其他控件重叠时是否在重叠区域触发；选择器也能选中被上层控件压住的控件。 |
| **宏感知 JSON** | 布局可导入导出为 JSON。导出时会内嵌布局中宏按键所引用的宏；导入时询问是否一并导入，并自动重映射宏 ID。 |

#### 控件库

| 分类 | 控件 |
|------|------|
| **手柄** | A/B/X/Y、独立十字键方向键、一体十字键、左右摇杆、LT/RT 扳机、LB/RB、Select/Home/Menu、Share/触摸板按下、L3/R3、麦克风静音以及手柄触摸板。 |
| **键盘** | 内置 75% 键盘的完整屏幕按键：字母、数字、修饰键、F1–F12、导航键与方向键；Shift 按下时按键标签显示上档字符。 |
| **鼠标** | 鼠标触摸板与左键/右键/中键/后退/前进按键。 |
| **自定义** | 圆形与矩形自定义按键、4 向或 8 向自定义按键盘，以及圆形或矩形宏按键。 |

#### 单个控件的设定

位置与大小、90° 旋转、空闲/操作时不透明度（0–100%）、重叠触发与「用于激活陀螺仪」适用于绝大多数控件；按键类控件还支持滑动触发与自动保持。不同类型的控件还有各自的专属选项：

| 控件 | 主要设定 |
|------|----------|
| **左右摇杆** | 矩形区域内跟随：在配置的矩形区域内任意位置按下，摇杆中心立即移动到手指；区域大小、不透明度与重叠触发均可调。摇杆灵敏度 10–300%。死区与反死区。灵敏度曲线支持「即时 / 延时 / 动态」预设、多点编辑与全屏放大编辑。触摸板模式按手指速度而非位置输出（滑动即动、停下即回中）。快速响应模式利用触摸历史预测下一帧位置以降低延迟。双击执行 L3/R3。 |
| **线性扳机** | 模拟线性扳机：把点击改为滑动，支持上/下/左/右滑动方向、行程 1–40 与快速响应模式；也可以改用滑动触发。 |
| **手柄触摸板** | 扩展触摸范围：在可配置矩形区域内的触摸会按比例映射为触摸板坐标，而触摸板可见尺寸保持不变；区域大小与不透明度可调。双击执行触摸板按下。 |
| **鼠标触摸板** | 7 种可独立映射的手势：单击、双指点击、三指点击、双击后滑动、单指滑动、双指滑动、三指滑动；手势可映射为无、移动光标、左/右/中键点击或拖拽、滚动（按手势类型提供合适选项）。鼠标灵敏度 0.1–3.0 倍、滑动判定距离 0–20、滚动灵敏度 0.01–1.00、指针加速度 0–0.5，并可反转横向/纵向滚动。精确触摸板模式会把多指原始触点交给电脑的 Windows 精确触摸板栈处理，开启后本机手势映射不再生效。 |
| **一体十字键 / 自定义按键盘** | 中心形状可选方形或圆形，中心区域大小 0–70%（0 为隐藏中心），支持矩形区域内跟随（区域大小、不透明度与重叠触发可调）。自定义按键盘另有 4 向 / 8 向（含斜向）模式，每个区域的显示文本、映射键值组合与组合键时序均可独立设置，中心区域支持双击输出。 |
| **自定义按键** | 自定义显示文本；可把任意手柄、鼠标、键盘输出组合映射到同一个按键；组合键时序支持同时按下、分帧按下或 1–100 ms 自定义间隔。按下时阻止其他按键：按住期间列表中的输出被锁定且无法按下，已经按下的会先松开；松开时可选择是否恢复那些仍被按住、但被打断的按键。还支持自动保持、滑动触发、重叠触发与陀螺仪激活。 |
| **宏按键** | 绑定全局宏库中的任意宏；支持点击播放一次、长按播放（松开立即中止）、长按循环与独占模式；沿用自定义按键的外观与几何选项。 |

#### 布局全局设置

在布局编辑中打开的全屏「全局设置」页面控制整套布局预设，所有配置都随预设一起保存。

| 设置 | 说明 |
|------|------|
| **网格** | 开关网格吸附，并以实时预览调整 30–240 列的网格密度。 |
| **陀螺仪映射** | 体感握持方向（横屏、竖屏、倒置竖屏或不指定）；激活方式（始终开启，或仅在按住标记为「用于激活陀螺仪」的控件时开启）；行为（手柄陀螺仪、陀螺仪转鼠标、陀螺仪转左/右摇杆视角、加速度计模拟左/右摇杆方向盘）；陀螺仪转鼠标/摇杆模式下的坐标系（偏航、滚转、偏航+滚转、世界空间）；方向盘基准方向（竖放/平放）；灵敏度 1–100；陀螺仪死区与反死区；共用的灵敏度曲线（预设、多点编辑与全屏放大编辑）。 |
| **实体手柄映射** | 分组按键与四个背键可重映射为手柄、鼠标或键盘输出，并设置组合键时序与陀螺仪激活标记。左右摇杆可保持原生，也可映射为 4 向按钮、8 向按钮、左/右摇杆轴或鼠标，并分别设置死区、反死区、曲线、各方向的输出组合/时序与鼠标灵敏度 10–300%。实体触摸板可原生透传，也可作为鼠标使用：单击、双指点击、双击后拖动、单指/双指滑动手势、灵敏度与滚动反转均可配置。 |
| **音量键映射** | 音量加/减键各自可输出一组手柄、鼠标与键盘组合，并拥有独立的组合键时序。 |

### 宏：录制、查看、裁切、回放

宏是 GKME 的核心功能之一，也是所有布局共享的全局资源。在主界面录制真实输出，用时间轴查看细节，精确裁切，再绑定到可复用的屏幕宏按键上。

| 能力 | 说明 |
|------|------|
| **录制** | 设置 → 宏 → 录制宏，回到手柄主界面后点按可拖动的录制按钮（设置按钮会变成录制按钮）开始/停止录制；结束后可命名、重新录制或放弃。按键、摇杆、扳机、键盘与触摸板按 12 ms 周期采样，鼠标移动与滚轮按 8 ms 合并。 |
| **录制内容** | 录制映射后的最终输出：手柄按键、摇杆位置、扳机力度、键盘扫描码、鼠标按键/移动/滚轮、普通与精确触摸板触点、音量键组合、实体手柄重映射输出以及外接键盘/鼠标输出；不录制陀螺仪。 |
| **预览** | 模拟量（左/右摇杆双轴、LT/RT）绘制为曲线；数字量每通道独占一行，亮线表示按下、暗线表示松开。时间轴支持单指左右拖动平移、双指在 1×–8× 间缩放、双击复位，进入页面时内容从左向右揭示；下方按通道汇总帧数/次数。 |
| **裁切** | 拖动预览两侧把手选择保留区间，可平移与缩放以便对齐，并实时显示起止时间与时长。最短可裁至 80 ms，重置可恢复整条宏；裁切点之前已激活的输入会在 0 ms 补一帧，保证裁切后的宏从正确状态开始；关闭详情页时保存，引用该宏的宏按键会立即使用新版本。 |
| **宏库与分享** | 宏库由所有布局共享；支持重命名、删除，以及单宏 JSON 导入导出。重复导入时自动分配新 ID，重名自动追加 `(2)`、`(3)`。 |
| **随布局导出** | 导出布局时自动内嵌其宏按键用到的宏；导入时询问是否一并导入，并将 ID 重映射到新宏；已存在同 ID 的宏会复用，名称冲突自动处理。 |

宏按键支持以下几种播放方式：

| 模式 | 行为 |
|------|------|
| **点击一次** | 点按按钮播放完整宏。 |
| **长按触发** | 按住播放，松开立即中止。 |
| **长按 + 循环** | 按住期间循环播放，松开停止。 |
| **独占模式** | 播放期间屏蔽所有其他输入（触屏、实体手柄、外接键盘/鼠标与鼠标板），清空已经保持的输出，播放结束或松手时释放全部宏输出。 |
| **普通混合（默认）** | 宏输出与实时输入按来源合并：按键取并集，摇杆相加后钳制，扳机取最大值，键盘状态独立持有，鼠标按键取并集，鼠标位移累加。 |

同一时刻只播放一个宏；启动新宏会先停止并释放上一个宏。

### 设备模拟与输入

| 功能 | 说明 |
|------|------|
| **触屏手柄** | 完整模拟 A/B/X/Y、摇杆、十字键、线性扳机、肩键、触摸板按下、麦克风静音等，并支持 Xbox / PlayStation / Switch 按键样式。 |
| **屏幕键盘与鼠标** | 完整的屏幕键盘映射（含 75% 键盘预设与 Shift 上档标签）、鼠标触摸板、鼠标按键，以及支持 4 向 / 8 向模式的自定义按键盘。 |
| **外接键盘直通** | 把 USB 或蓝牙键盘接到手机。在 WiFi 或 USB 控制端模式下，GKME 会把按键转发为 HID 键盘报告：字母、数字、标点、F1–F12、导航/方向键以及左右修饰键。每帧最多同时保持 6 个普通键，多出的按键按顺序排队；实体按键按来源独立记录，松开一个来源不会误松开触屏按住的同名键。蓝牙 HID、本机、被控端与 DSU 模式不启用。 |
| **外接鼠标直通** | 在 WiFi 或 USB 控制端模式下连接 USB、蓝牙或 2.4G 接收器鼠标：GKME 捕获指针、隐藏手机光标，并转发相对移动、左/右/中键、前进/后退侧键、垂直/水平滚轮与按住拖拽。多个鼠标按键合并，拔出其中一个不会释放另一个仍按住的键。打开设置或编辑布局时暂停捕获，返回后自动恢复。蓝牙 HID、本机、被控端与 DSU 模式不启用。 |
| **外接手柄转发** | 通过 OTG 或蓝牙接入实体手柄，可同时接入多台。自动选驱依次尝试 GKME-USB、DualSense 蓝牙、SDL3 与 InputManager；手动驱动还包括 Joy-Con 双手柄（实验）。GKME-USB 支持 Xbox 360/One、DualShock 4、DualSense/Edge、Switch Pro、Switch 2 Pro、Flydigi APEX 6/6 Pro、SInput 与 Steam Controller 2026，SDL3 提供广泛的 HID 兼容性。可查看驱动、马达、体感、触摸板与扳机能力；所有按键与背键均可重映射；输入、体感、震动、音频、音圈与自适应扳机可分别选择设备；悬浮/后台时仍可继续接收实体手柄输入，事件型驱动在需要时经 Shizuku 用 evdev 兜底。 |
| **体感操控** | 使用手机陀螺仪/加速度计或已连接手柄的陀螺仪。模式包括：手柄陀螺仪、陀螺仪转鼠标、陀螺仪转左/右摇杆视角，以及加速度计模拟左/右摇杆方向盘。可配置握持方向、坐标系、基准方向、灵敏度、死区、反死区，以及带预设、多点编辑和全屏放大编辑的共用灵敏度曲线；陀螺仪可始终开启，或仅按住标记为「用于激活陀螺仪」的控件时开启。 |
| **音量键与硬件手势** | 每个布局可把音量加/减键映射为带组合键时序的组合输出。使用屏幕 Home/Select 按钮或实体手柄时：服务未启动时长按 Home 1 秒启动服务；服务运行时长按 Home 5 秒停止服务；服务未启动时长按 Home + Select 3 秒切换到蓝牙模式、清除已保存的配对并重新进入配对流程。 |
| **息屏模式** | 用纯黑遮罩覆盖屏幕，服务继续运行；点按屏幕或按返回键退出。它只是让屏幕变暗，并不会真正关闭显示屏电源。 |

### 外观与个性化

| 功能 | 说明 |
|------|------|
| **按键显示样式** | Xbox、PlayStation 与 Nintendo Switch 三种按键样式；Shift 按下时键盘标签切换为上档字符。 |
| **完整外观编辑器** | 背景、按钮、摇杆底座与摇杆帽、手柄触摸板、鼠标触摸板，以及一体十字键/自定义按键盘的触发区域，均支持纯色或自定义图片、轮廓颜色与粗细、图标/文字颜色。全局最大图标大小可在 0–99 sp 间调节或设为无限；支持实时预览与全屏放大预览。 |
| **外观配置导入导出** | 外观可导出为包含 JSON 配置与全部图片资源的 ZIP，并可再次导入。 |
| **LED 同步与拟真** | 外观颜色字段可实时绑定手柄 LED 颜色，手柄 LED 颜色与玩家指示灯也会从主机转发。主机未下发 LED 数据时，GKME 会拟真显示 LED 状态（例如等待时蓝色呼吸、蓝牙未配对时三连闪、已连接时恒亮、低电量时橙色呼吸）。 |

### 触觉与音频

| 功能 | 说明 |
|------|------|
| **按键触觉** | 按下与松开反馈可分别设为无、系统效果或自定义震动效果。系统效果提供 12 种预设；自定义效果可调节时长（1–500 ms）、强度（1–255）与频率（0–100），并支持测试播放。 |
| **游戏震动路由** | 游戏震动可路由到手机马达或任意已连接手柄；可交换左右马达，并分别为已连接手柄与未连接状态选择目标设备。 |
| **手机高清震动** | 在支持的机型上提供 RichTap 高清震动（预置效果与自定义频率/时长）以及 Android 16+ 的 PWLE 包络震动（由 PCM2PWLE 从 PCM 生成）；高清震动不可用时回退普通振动器。 |
| **Switch HD 震动** | 手机本地合成 Switch Pro/Joy-Con HD 震动，并把电脑端 PCM 转为 Switch HD 震动；支持蓝牙 Joy-Con 双手柄。 |
| **手柄音频与音圈** | PC 音频可输出到手机扬声器、选定的 Android 音频设备或手柄扬声器，优先使用 AAudio 低延迟直连（失败回退 AudioTrack）。支持 DualSense USB 扬声器与等时 PCM 音圈震动，也支持通过 GKME-USB 驱动 Flydigi APEX 6 Pro、SInput 与 Steam Controller 2026 的音圈/马达；可交换音圈左右马达。 |
| **自适应扳机** | 接收 PC 下发的 DualSense 自适应扳机效果，转发到实体 DualSense 扳机，或渲染到手机马达/手柄马达；可交换左右扳机。在支持的设备上，效果频率会以 Switch HD 震动或 DualSense 音圈音调呈现。 |
| **麦克风转发** | 可选择采集手机麦克风并作为虚拟手柄的麦克风输入转发（单声道 PCM；BLE GKME 下为低码率尽力而为）。 |

### 连接、模式与电脑端能力

| 功能 | 说明 |
|------|------|
| **连接方式** | WiFi 局域网、USB（AOA 或 ADB）、蓝牙 HID、蓝牙 BLE GKME、Emotion/DSU 以及本机 Shizuku，详见[核心概念](#核心概念)。 |
| **被控端** | 可同时接收多台控制端；每台控制端各自创建一个虚拟手柄（Xbox One S 走 uinput，DS4/DualSense/Switch Pro 走 uhid），并可按控制端选择手柄类型。共享的一套虚拟键盘/鼠标与精确触摸板会合并所有控制端的输入（修饰键与鼠标按键按位或、按键取并集、触摸板触点按控制端分配 ID）。以前台服务常驻并带后台保活。 |
| **本机模式** | 经 Shizuku + uinput/uhid 在本地创建虚拟手柄（可选 Xbox One S、DS4、DualSense 或 Switch Pro）、虚拟键盘/鼠标与精确触摸板。实体手柄映射到鼠标时可通过虚拟鼠标正常使用；可自动进入悬浮模式并转发震动，无需电脑。 |
| **网页手柄** | 被控端内置 HTTP + WebSocket 服务器（端口 37285）；局域网内任意浏览器通过地址或二维码即可成为控制端，震动会回传给浏览器，并支持选择网卡。可选 HTTPS 使用自签名证书，为体感陀螺仪提供安全上下文。 |
| **悬浮模式** | 把游戏手柄移入悬浮窗，浮在其他应用之上；支持隐藏/显示切换按钮与不透明度设置，本机模式可自动进入。 |
| **后台保活** | 会话运行期间使用前台服务加上 1×1 透明悬浮窗保持进程存活；有 Shizuku 时可自动授予悬浮窗权限与电池白名单，否则提供手动设置卡片。 |
| **电脑端与协议能力** | 电脑端可经 USB 模拟 Switch Pro 与双 Joy-Con（HD 震动参数由手机本地合成）；Windows / Android / Linux HID 报告映射；30–1000 Hz 可选轮询率；WiFi DS4/DS5 模式下手机电量与充电状态可被 Steam 识别；输入、体感、音频、震动与自适应扳机可分别选择设备；多控制端通过设备标识区分，同一设备的多个 IP 合并为一张卡片。 |

### 系统与细节

| 功能 | 说明 |
|------|------|
| **设置按钮轮盘** | 从屏幕上的设置按钮向外滑动可呼出 4 向或 8 向轮盘；方向可绑定为上一个/下一个布局、打开布局选择器、打开设置、打开宏界面、启动/停止服务或编辑当前布局；普通点按仍然打开设置。 |
| **更新检查** | 每 3 天通过 GitHub Releases 静默检查一次新版本；发现更新时提示可前往官网下载，也可关闭该版本的提示。关于页可随时手动检查。 |
| **日志查看** | 设置 → 日志显示最近 1000 条应用运行日志，支持一键复制与清空，便于排查问题。 |
| **界面细节** | 设置页圆形揭示、分类与内容切换动画、编辑浮层、对话框、预览放大与曲线放大均带过渡动画。 |
| **隐私与语言** | 无账号、无广告、无遥测。支持 English、简体中文、繁體中文、Русский 与 Français。 |

---

## 快速上手

### WiFi 连接

手机和电脑连上同一个 WiFi，打开 App，点击启动服务即可被发现，电脑端点击连接即可。也可以手动输入 IP 连接。

### 蓝牙连接

打开 App 的蓝牙模式，可选择三种蓝牙传输方式：

- **直接模拟 Xbox**（默认；支持 Windows，Android，iOS，以及 Xbox 主机）：选择「蓝牙 → 直接模拟 Xbox」，启动服务，在 Windows 蓝牙设置或 Xbox 主机的配件配对中添加这部手机，核对两端的配对码后确认。如手机未弹出提示，请停留在手机系统蓝牙设置页重试。切换 HID 配置时，请先删除旧配对。此模式要求手机支持 BLE 外设模式，仅支持手柄输入和游戏振动。手机通过 HID over GATT 上报 Xbox 无线控制器的 PnP ID（`045E:0B13`），供 Windows / Xbox 加载内置 XInput 驱动，被控端无需安装 GKME。蓝牙实现参考 [Zephyr Pad](https://github.com/josiasmartins/zephyr-pad)（[MIT 许可](android/src/main/resources/META-INF/zephyr-pad/LICENSE.txt)）。

  启动直接模拟 Xbox 前，请先关闭 Zephyr Pad 等其他蓝牙手柄应用及其后台服务。否则，Windows 或 Xbox 可能将同一部手机识别为两个 XInput 手柄，游戏可能只读取另一个手柄的输入。

- **HID 手柄**：在电脑或另一台 Android 手机的蓝牙设置中搜索并配对，手机就会变成一个真正的无线手柄（被控端无需 GKME，但不支持震动和陀螺仪）。
- **连接 GKME**：在被控端打开 GKME（Windows 或带 BlueZ 的 Linux），在手机端选择「连接 GKME」并启动服务；手机会广播可连接的 BLE GKME GATT 服务，被控端无需配对或经典蓝牙可被发现即可自动发现这台手机并出现蓝牙卡片，点击连接即可，支持手柄、键鼠、精确触摸板、震动与 LED。BLE 下输入轮询上限 60 Hz 并对小帧合包发送；音频下行采用 40 ms 紧凑 IMA-ADPCM 帧（8 kHz 单声道扬声器 + 2 kHz 立体声音圈，约 6.5 KB/s），麦克风上行 4 kHz 8-bit（40 ms 帧，约 4.5 KB/s），在可辨认音质与 BLE 带宽之间取得平衡，不会拖慢操控延迟。

### USB 连接

用数据线把手机连到电脑，在 App 中选择 **USB** 模式。USB 共有两种传输方式：**AOA（默认，推荐）** 与 **ADB**。AOA 不需要 adb，也不需要 USB 调试，除有特殊需要外，直接用 AOA 即可。

#### AOA（推荐）

1. 把手机 USB 模式保持为 **文件传输（MTP）**。
2. 如果开启了 **USB 调试**，建议关闭（保持开启时手机会以「配件 + ADB」枚举，可能需要多安装一次 WinUSB 驱动）。
3. 在 GKME 中选择 USB，保持选中 **AOA** chip，点击 **启动服务**。
4. 用数据线连接手机和电脑。电脑端出现 **AOA** 卡片，点击「连接」即可；首次连接时电脑端可能提示为该手机安装 WinUSB 驱动。
5. 即使 GKME 不在前台，Android 也会通过清单中的配件过滤器拉起应用；电脑端发送标准 AOA 握手，并通过配件的批量端点传输同样的 protobuf 帧。
6. 使用 AOA 后，拔插一次数据线即可回到 MTP/ADB。

#### ADB（备用）

当 AOA 不可用或被系统限制时，可以使用 ADB。首次使用需在手机上开启 USB 调试：

1. 打开「设置 → 关于手机」，连续点击「版本号」7 次，开启开发者选项；
2. 返回「设置 → 系统 → 开发者选项」，打开「USB 调试」；
3. 用数据线连接电脑，在手机上允许该电脑进行 USB 调试。

在 GKME 中选择 USB，选中 **ADB** chip 并启动服务。电脑端会优先使用正在运行的 adb，其次使用 PATH / Android SDK 中的 adb，最后使用程序目录 `platform-tools` 下的内置 adb（内置 `platform-tools` 已精简为仅含 adb）。电脑端 USB 发现与 WiFi 广播对齐，检测到 USB 设备后点击「连接」即可；ADB 通过 `adb forward` 接入手机。

请先在 GKME 中启动 USB 服务，再从电脑端连接（AOA 在系统允许后台拉起的机型上也可通过配件接入直接拉起 GKME）。MIUI / HyperOS 等后台限制较强的系统还需要允许 GKME 自启动和后台运行，否则配件接入时服务无法拉起，电脑端会提示没有收到数据。

### 本机模式 (Shizuku)

连接方式选择「本机」，点击「启动服务」后，App 会经 Shizuku 授权在当前设备创建虚拟手柄并进入悬浮模式，无需任何电脑或其他设备。

- 首次使用需安装并启动 [Shizuku](https://shizuku.rikka.app/)，连接页会引导完成授权；未就绪时会持续轮询并在授权后自动继续启动。
- 服务运行期间开启「自动进入悬浮模式」（默认开启）时，每次最小化应用都会自动进入悬浮模式；关闭后只能手动进入。
- 本机模式会创建虚拟鼠标，实体手柄映射到鼠标（或摇杆/陀螺仪转鼠标）后可正常使用；屏幕触摸板产生的移动仍不注入，避免与屏幕触摸冲突。
- 本机模式会把虚拟手柄的震动转发给所选的振动设备（手机/实体手柄）：系统设置 `vibrate_input_devices` 关闭或不存在时由 App 转发；开启时系统会把手机振动器的输出重定向到输入设备（虚拟手柄），因此不再用系统振动器转发，但手机实际走 RichTap HD 时仍由 App 转发（RichTap 不经系统振动器）。

### 被控端模式

在 WiFi「控制类型」中选择「作为被控端」，点击「启动服务」进入被控连接页面（布局与操作对标电脑端主机）。被控端扫描并可同时连接多台远端控制端：每台控制端经 Shizuku + uinput/uhid 各自创建一个虚拟手柄，虚拟键盘/鼠标与精确触摸板只创建一套并在主机侧合并所有控制端的输入（键盘修饰键按位或、按键取并集，鼠标按键按位或、相对位移逐源透传，触摸板触点按控制端分配 ID 区段）。运行期间以前台服务常驻，返回时会弹出确认框提示将停止服务。

### 网页手柄 (被控端)

被控端启动服务后会内置一个 HTTP + WebSocket 服务器（端口 37285）并托管网页手柄。同一局域网内的任意设备用浏览器打开被控端页面「网页手柄」卡片中显示的地址，或直接扫描卡片上的二维码即可把浏览器变成控制端：网页经 `/ws` 发送 `Hello` / `GamepadInput`，被控端将其桥接到本地虚拟手柄并回传震动，逻辑与电脑端网页手柄一致。卡片支持选择网卡，并显示当前 `IP:端口` 与链接二维码。

卡片上的 **HTTPS** 开关会让同一端口改用 TLS 提供页面。App 会为当前全部局域网地址生成自签名证书；手机首次打开时需要通过一次证书警告，之后页面即为安全上下文，可使用体感陀螺仪（`wss://`）。关闭开关时继续使用 HTTP。

### 悬浮模式

进入悬浮模式后 App 会最小化，游戏手柄以悬浮窗形式浮在其他应用之上，可边看攻略/视频边操控；显示按钮会继承所设透明度。首次使用需授予「显示在其他应用上层」权限。

### 外接手柄转发

把支持 Android 的手柄通过 OTG 线或蓝牙连到手机上，可用于拉伸式手柄的无线连接和体感支持：

- 支持 Xbox 360 / Xbox One / PlayStation (DS4/DS5) / Nintendo Switch Pro 等主流手柄
- 基于 SDL3 + HIDAPI，支持多手柄同时接入，可查看驱动、震动、体感、触摸板、扳机能力并重新检测
- GKME-USB 驱动可在 OTG 下接管 Flydigi APEX 6 Pro（音圈马达 + 自适应扳机渲染）、SInput（双频段震动与触摸板）与 Steam Controller 2026（Triton 8 kHz mu-law PCM 音圈）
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
| USB 模式 | USB (AOA) 模式为默认方式，无需 USB 调试（详见 [快速上手](#usb-连接)）；USB (ADB) 备用方式需在手机端开启「USB 调试」 |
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
| [**Zephyr Pad**](https://github.com/josiasmartins/zephyr-pad) | Xbox 蓝牙（HID over GATT）模拟参考（MIT） |

### 使用的开源库

| 库 | 用途 |
|----|------|
| [SDL3 / HIDAPI](https://libsdl.org/) | 实体手柄输入与 HID 访问；Steam Controller（Triton）与 SInput 的 HID 协议参考 |
| [Dagger Hilt](https://dagger.dev/hilt/) | 依赖注入框架 |
| [Shizuku](https://shizuku.rikka.app/) | 本机模式 / 被控端模式的虚拟手柄创建授权 |
| [BouncyCastle](https://www.bouncycastle.org/) | 网页手柄 HTTPS 的运行时自签名证书 |
