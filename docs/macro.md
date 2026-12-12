# 宏（Macro）

> 覆盖 `model/Macro.kt`、`data/MacroRepository.kt`、`input/MacroCapture.kt`、`MainActivityMacros.kt`、
> `view/MacroPreviewView.kt` 以及 `GkViewModel` 中的宏播放/独占层。
>
> 宏是全局资源：所有布局共享同一个宏库；布局里的宏按键只保存宏 id。

---

## 1. 总览

```mermaid
flowchart TB
    subgraph UI["UI"]
        MP["宏设置页<br/>录制 / 预览 / 命名 / 导入导出"]
        RE["设置按钮录制入口"]
        ED["宏详情页<br/>预览 / 裁切"]
        MB["布局中的宏按键"]
    end
    subgraph DATA["持久化"]
        MR["MacroRepository<br/>filesDir/macros/*.json"]
        LP["LayoutPreset<br/>ButtonPosition.isMacro/macroId"]
    end
    subgraph VM["GkViewModel"]
        CAP["MacroCapture<br/>采样最终输出"]
        PL["宏播放协程"]
        OUT["宏输出层<br/>macroButtons/sticks/triggers/keys/mouse"]
    end
    RE --> CAP
    MP --> CAP
    MP --> MR
    ED --> MR
    MB --> PL
    PL --> OUT
    CAP -->|命名后保存| MR
    MB -->|引用| LP
```

---

## 2. 数据模型

`model/Macro.kt`：

- `Macro(id, name, durationMs, events, createdAt)`
- `MacroEvent(timeMs, type, code, pressed, x, y, value, dx, dy, wheel, pan, touch, click, contacts, precision, precisionButtons)`
- `MacroEventType`：
  - `BUTTON`：手柄输出位（含方向键位）按下/松开，`code` 为位掩码；
  - `KEY`：键盘 HID scan code；
  - `STICK`：摇杆绝对位置，`code` 0=左 / 1=右；
  - `TRIGGER`：扳机力度 0..255，`code` 0=LT / 1=RT；
  - `MOUSE_BUTTON`：鼠标键位，`code` 为 1/2/4/8/16；
  - `MOUSE_MOVE`：鼠标相对位移与滚轮；
  - `TOUCHPAD`：触摸板绝对状态；`precision=true` 时使用 `contacts` + `precisionButtons`。

事件按 `timeMs` 排序；`Macro.normalized()` 会限制时间范围并重新排序。JSON 采用手写 `JsonObject`，
缺失字段使用安全默认值，便于导入外部编辑过的文件。

`Macro.trimmed(startMs, endMs)` 用于裁切：只保留区间内事件并把时间平移到 0；裁切起点前已激活的
按键/摇杆/扳机会在 0ms 补一帧，保证裁切后的宏仍从正确状态开始。

---

## 3. 录制

入口：设置 → 宏 → 录制宏。

1. 关闭设置页回到主界面；
2. 游戏界面的设置按钮变成录制按钮：显示红色圆点，可按住拖动调整位置；
3. 点按设置按钮开始采集，录制期间按钮底色变为淡红色；再次点按（或返回键）停止；
4. 回到设置页并弹出命名对话框，可保存 / 重新录制 / 放弃。

采集由 `MacroCapture` 完成：

- 每 12ms 读取一次 `GkViewModel.currentMacroSample()`，比较前后帧，生成按键/摇杆/扳机/键盘/鼠标键位/触摸板事件；
- 摇杆、扳机等连续量在非中位/按下期间按固定 12ms 周期逐帧采样，不因手指变慢而降低采样率；回到 0 时记录一帧释放；
- 鼠标移动与滚轮通过 `ConnectionManager.onMouseOutputObserved` 观察实际发出的鼠标报文，并按 8ms 合并；
- 录制的是**映射后的最终输出**：虚拟按键、实体手柄重映射、音量键组合键、外接键鼠最终都落到同一输出层；
- 不录制陀螺仪；触摸板触点会录制（普通触摸板与精确触摸板均支持）。

---

## 4. 单宏 JSON

每个宏单独导入/导出：

```json
{
  "version": 1,
  "id": "…",
  "name": "Combo",
  "durationMs": 1200,
  "createdAt": 0,
  "events": [
    { "time": 0, "type": "BUTTON", "code": 1, "pressed": true },
    { "time": 120, "type": "STICK", "code": 0, "x": 12000, "y": -8000 },
    { "time": 400, "type": "TRIGGER", "code": 1, "value": 200 }
  ]
}
```

导入时总是分配新 id，并在名称重复时自动追加 `(2)`、`(3)`。文件保存在
`filesDir/macros/<id>.json`，与布局预设完全独立。

### 4.1 布局导出时内嵌宏

导出布局时，导出文件会在根级额外写入 `macros` 数组，包含该布局所有宏按键实际引用到的宏
（按宏 id 去重）：

```json
{
  "version": 1,
  "buttons": [ { "id": "btnMacroCircle_0", "isMacro": true, "macroId": "…" } ],
  "macros": [ { "version": 1, "id": "…", "name": "Combo", "events": [] } ]
}
```

- 本地保存的布局文件不会写入 `macros`，宏库仍与布局预设相互独立；
- 导入布局时，若文件包含宏，会先询问是否一并导入；
- 一并导入时宏库分配新 id，布局里对应的 `macroId` 自动改到新 id；
- 宏名称冲突自动追加 `(2)`、`(3)`，同 id 的宏已存在时直接复用，避免重复导入自己的导出文件；
- 选择「跳过」则只导入布局，宏按键保留原 id（可能暂时找不到宏）。

---

## 5. 预览与裁切

设置 → 宏 → 预览打开只读详情页，左侧仍是「返回」+ 页面切换：

- 打开/关闭详情页时背景淡入淡出，侧栏 + 内容整体轻微上滑进入、上滑退出；
- 「预览」页展示整条宏：
  - 模拟量（摇杆 X/Y、扳机力度）按通道绘制为曲线；
  - 数字量（按键、键盘、鼠标、触摸板）每个通道独占一行，左侧显示通道名：
    按下绘制为亮色短横线，松开绘制为暗色细横线，鼠标移动为合并后的短刻度；
  - 时间轴支持单指左右拖动平移、双指缩放（1x–8x）查看细节，双击复位；
    图表高度随通道数量自动增长，行高在有限空间内自动分配；
  - 进入页面时曲线和事件会沿时间轴从左向右揭示，时长与缓动复用设置面板动画
    （`SETTINGS_OPEN_DURATION` + `easeOutQuint`）；
  - 下方按「模拟量 / 数字量」汇总通道与帧数/次数，不再逐行列出可编辑事件。
- 「裁切」页：
  - 预览两侧有把手，拖动选择要保留的起止时间，区间外变暗；
  - 同样支持拖动平移与双指缩放，便于在放大后对齐裁切点；
  - 实时显示保留区间的起止时间与时长；
  - 切换「预览 / 裁切」时内容与设置页分类切换一致：旧内容上移淡出、新内容从下方淡入，
    侧栏选中项从左侧刷出填充；
  - 点「应用裁切」后，只保留区间内的事件并把时间平移到 0；
  - 若按键/摇杆/扳机在裁切起点之前已经处于激活状态，会在 0ms 补一帧，
    保证裁切后仍从正确的初始状态开始；
  - 裁切不能短于 80ms；重置可恢复到整条宏；
  - 关闭详情页时保存，布局里引用该 id 的宏按键立即使用新版本。
- 宏不再支持逐事件修改时间或编辑曲线数值。

---

## 6. 在游戏中使用

布局 → 编辑 → 添加 → 自定义，新增：

- 宏按键（圆形）
- 宏按键（矩形）

`ButtonPosition` 新增字段：

| 字段 | 含义 |
|------|------|
| `isMacro` | 是否为宏按键 |
| `macroId` | 绑定的宏 id |
| `macroLongPress` | 按住播放、松开中止；关闭时点击播放一次 |
| `macroLoop` | 长按期间循环（必须开启长按触发） |
| `macroExclusive` | 播放期间屏蔽其他输入 |

宏按键复用自定义按钮的外观、文字、尺寸、旋转、透明度、重叠触发、陀螺激活等选项，
但不会输出 `customBits`。

播放由 `GkViewModel.playMacro` 的协程按事件时间执行。新增的宏输出层与用户/实体手柄输入
按来源合并：

- 按键：`phoneButtons or physicalMappedButtonBits or macroButtons`；
- 摇杆：用户 + 实体手柄 + 宏（相加后钳制）；
- 扳机：取最大值；
- 键盘：`KeyboardSource.MACRO` 独立持有；
- 鼠标键位：按来源取并集；
- 鼠标移动：累加到 `mouseDx/Dy/Wheel/Pan`。

独占模式开始时清空用户/实体手柄已产生的输出，并在播放期间拦截屏幕、实体手柄、外接键盘、
外接鼠标与鼠标板输入；宏自身的输出不受影响。播放结束或松手时释放全部宏输出。

---

## 7. 已知限制

- 同一时刻只播放一个宏；启动新宏会先停止并释放上一个宏。
- 宏摇杆与用户摇杆为非独占时相加，双方同时操作同一根摇杆可能饱和；需要严格隔离时开启独占模式。
- 屏幕鼠标板与实体手柄的鼠标输出按发送路径录制；WiFi/USB 下仅存在于 `GamepadState` 内、
  不经过 `sendMouseReport` 的“摇杆映射鼠标”位移不会被录制。
- 陀螺仪不参与录制。
