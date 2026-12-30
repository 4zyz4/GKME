# 震动子系统（haptic）

> 覆盖 `android/src/main/java/com/zyz4/gkme/haptic/`、`controlled/HapticInjector.kt`、
> `controlled/RemoteHapticService.kt`、`service/PcmHdRumbleAnalyzer.kt`、`cpp/haptic_native.c`、
> `input/usb/HapticNative.java`、`input/usb/HdRumbleCodec.java`。
>
> 本文是**架构总览**。RichTap 的逆向细节、真机标定、实验记录见
> [richtap-hd-vibration.md](richtap-hd-vibration.md)（实验档案，长期保留）。

---

## 0. 三条互不相同的震动通路

震动子系统实际服务**三个不同的执行器**，容易混淆，先厘清：

| 通路 | 执行器 | 载体 | 相关代码 |
|------|--------|------|----------|
| **RichTap 手机 HD 震动** | 手机 LRA | HE 1.0 JSON → 反射 hidden API（**app 进程内**） | `haptic/*`、`HapticInjector`、`RemoteHapticService` |
| **Android 16+ PWLE 包络震动（type 4）** | 手机 LRA | PCM2PWLE → `(amplitude, frequencyHz, duration)` → `WaveformEnvelopeBuilder` | `PwleNative`、`cpp/pwle/*`、`RemoteHapticService` |
| **DualSense USB 音频触觉** | DS5 语音线圈 | isochronous PCM（4ch/48k）→ native | `cpp/haptic_native.c`、`HapticNative.java`、`DualSenseHapticSender` |
| **Switch HD rumble** | Joy-Con / Pro 手柄 | Nintendo 专有线格式 | `HdRumbleCodec.java`、`PcmHdRumbleAnalyzer.kt`、`input/usb/*Controller` |

```mermaid
flowchart TB
    subgraph 来源
        RUM["游戏 rumble<br/>(CompactFrame.Vibration)"]
        AUD["PC 音频 PCM<br/>(AudioFrame)"]
        TRG["自适应扳机"]
        BTN["屏幕按钮触觉"]
        TONE["DualSense 测试音"]
    end

    RUM --> ARB["HapticArbiter<br/>优先级"]
    AUD --> PST["PcmPitchTracker"]
    TRG --> ARB
    BTN --> ARB

    ARB --> PHH["PhoneHdHaptics"]
    PHH --> HE["RichTapHe / RichTapLowFreq / RichTapEngine"]
    HE --> HDS["HdPcmStreamer / PcmHeEncoder"]
    HDS --> INJ["HapticInjector (Arbiter)"]
    INJ --> RHS["RemoteHapticService<br/>app 进程(优先) / shell 进程(回退)"]
    RHS --> HW["android.os.HapticPlayer<br/>hidden API"]
    INJ -->|type4| PWLE["PwleNative<br/>PCM2PWLE"]
    PWLE --> VB["Vibrator<br/>WaveformEnvelopeBuilder"]

    AUD --> ANA["PcmHdRumbleAnalyzer"]
    ANA --> HDR["onHdRumble → Switch 手柄"]
    AUD --> VCM["voice-coil PCM"]
    VCM --> NAT["haptic_native.c → DS5 音圈"]
```

---

## 1. RichTap 引擎与 HE 编解码（纯 JVM）

这些文件均可 JVM 单测（`android/src/test/java/com/zyz4/gkme/haptic/`）。

### 1.1 RichTapEngine

`haptic/RichTapEngine.kt`。逆向自 RichTap 的映射核心。

- **强度律（次方律）**：`curveToAmplitude(c) = c · 1.14^(10(c-1))`，`c∈[0,1]`；
  逆变换 `amplitudeToCurve(a)` 用 40 次二分求根。`LAW_BASE=1.14`。
- **频率律**：`HE_HZ`（101 项）直接给出 HE 0..100 的**实测**机械频率（Hz）；`hzToHe` 求反，
  相邻重复值取最靠近谐振 HE 56 者。
  - 真机加速度计逐点标定（`manet`，LRA 与加速度计刚性耦合，fs≈486Hz 单条稳态效果）；
    HE>~82 处基频超过 Nyquist（≈243Hz），按 `f_true = fs − f_peak` 还原混叠，并与麦克风
    标定交叉验证。**取代**早期逆向自 `libaachaptics.so` 的线性表 `170·word/word(56)`——
    后者两端偏差大（HE0 实测 107Hz 而非 87Hz、HE100 实测 280Hz 而非饱和 225Hz）。
- **谐振与范围**：`HE_AT_RESONANCE=56`、`RESONANCE_HZ=169.1`（= `heToHz(56)`，使补偿在谐振处恰为 1）；
  有效范围 `MIN_HZ=107.2`、`MAX_HZ=280.3`。
- **幅度-频率补偿**：LRA 欠阻尼受迫振动位移响应归一化 `X(r)=2ζ/√((1-r²)²+(2ζr)²)`，
  补偿增益 `1/X` 封顶 `MAX_FREQ_COMPENSATION=2.0`，`MECHANICAL_Q=10.0`。
  `compensateNormalized` / `compensate255` 供各通路口径统一。

### 1.2 RichTapHe

`haptic/RichTapHe.kt`。HE 1.0 JSON 构造。

- 顶层 `Pattern`，每条曲线 `POINT_COUNT=4`。
- 约定：事件 `Parameters.Intensity∈0-100`、`Curve[].Intensity∈0-1`、`Frequency` 为偏移。
- `continuous(freq, dur)`、`click(strength, freq)`（用 40ms 短 continuous 模拟，真机 transient 得到空效果）、
  `curve(...)`、`pattern(events)`。
- 约束：单事件 `Duration≤5000ms`，最多 16 事件。

### 1.3 RichTapFrequency

`haptic/RichTapFrequency.kt`。

- `hzToHe` / `heToHz` 委托引擎；`hzToHeLog` 为对数刻度平滑外推。
- `shiftIntoRange(hz)`：**过低**（< `MIN_HZ`）的频率按 `×2` 八度上移到有效范围、保留音高轮廓；
  **过高**（> `MAX_HZ`）的频率**直接钳到 `MAX_HZ`**（不做 `÷2` 下移），即高频素材保持最大震动频率。

### 1.4 RichTapLowFreq

`haptic/RichTapLowFreq.kt`。目标频率低于下限时用**脉冲串**模拟低频。

- `MAX_PULSES=16`、`PULSE_RATIO=0.35`、`MIN_PULSE_MS=3`、`MIN_PERIOD_MS=4`。
- `supports(hz)` / `periodMs` / `pulseMs` / `pulseCount` / `coverageMs` / `pattern(...)`。
- 每个脉冲 4 点 `0 → 峰 → 0.35·峰 → 0`，峰值先补偿再 `amplitudeToCurve`。

### 1.5 RichTapPrebaked

`haptic/RichTapPrebaked.kt`。读取 asset `richtap_prebaked.json`，ID `10001..10050`。
数据源自 RichTap ASDK 2.2.0，已离线转为 HE 1.0。`load()` 幂等、线程安全；`he(id)` 未加载返回 null。

### 1.6 HE2.0：He2Json / He2Converter / RichTapHe2

**这是完整的 HE2.0 数据通路。** 与 HE1.0 只作为“降级格式”不同，HE2.0 在
type 2 + core ≥ 24 上会保留全部特性：

- `haptic/He2.kt`
  - `HeDocument` / `HeMetadata`：统一文档模型，`patterns` 对应 `PatternList`。
  - `He2Json.parse()`：自动识别 HE1.0（`Pattern`）和 HE2.0（`PatternList`），解析
    `AbsoluteTime`、`Index`、`transient`、4–16 点曲线；HE2.0 的 transient 缺省
    `Duration=48ms`（SDK 语义）。
  - `He2Json.writeHe20()`：原生 HE2.0 序列化，保留多 pattern、`Index`、16 点曲线、
    `AbsoluteTime`；transient 的 `Duration` 像 SDK 一样省略。
  - `He2Json.writeHe10()`：降级为设备可解析的 HE1.0。
  - `He2Converter`
    - `toHe10Sdk()`：逐行复刻 SDK `base.b.a(String, true)`：`trim16pTo4p`、
      `trimOverlapEvent`、**只保留 `PatternList[0]`**。
    - `toHe10BestEffort()`：type 1 的最优降级：拍平所有 pattern、加 `AbsoluteTime`、
      按 SDK 规则裁剪重叠、补 4 点曲线、限制 16 事件。HE1.0 输入保持原有重叠关系，
      避免改变预置效果等已验证行为。
    - `normalizeForHe20()`：type 2 raw 前归一化：transient 补 48ms、曲线 4–16 点、
      每 pattern ≤16 事件；保留 `Frequency=-1` 哨兵供旧/新 core 分支处理。
- `haptic/RichTapHe2.kt`：HE2.0 构造器。支持 `PatternSpec`/`EventSpec`、多段
  `AbsoluteTime`、每事件 `Index`、`transient`、4–16 点曲线。
- `haptic/RichTapRawCodec.kt`
  - `encode(document, core, minor, pid, sid, swap)`：**按 core 选择** HE1.0（≤23）或
    HE2.0（≥24），与 SDK `RichTapPerformer.start()` 一致。
  - HE2.0 头部 `[2,2,pid,sid,patternCount]`；每段 `index, absoluteTime, eventCount`；
    continuous/transient 事件布局、4–16 点、`Index` 交换、扩展频率字段（core>32 或
    minor>16）均按反编译 bytecode 复刻。
  - HE1.0 分支修正了 core≥24 时的头部值（3）与 transient 时长/频率语义。
- `haptic/HeJson.kt` 仅保留为 HE1.0 兼容入口，内部委托 `He2Json`。

### 1.7 HapticArbiter / HapticSource

- `HapticSource`：`BUTTON(0) < GAME_RUMBLE(1) < AUDIO(2) < ADAPTIVE_TRIGGER(3)`。
- `HapticArbiter`：`canPlay`（空闲或优先级≥当前）、`acquire`（可抢占/同级刷新）、`release`（仅当前来源）、
  `clear`。单 `lock` 保护。测试：`HapticArbiterTest`。

---

## 2. PCM → HE 流式管线

### 2.1 HdPcmStreamer

`haptic/HdPcmStreamer.kt`。把逐帧 PCM 驱动为 RichTap 效果，并管理**音频优先级租约**。

- `EVENT_MS=100`、`EVENTS_PER_CHUNK=2` → 单块 `chunkMs=200ms`。真机（加速度计）实测：50ms 事件
  LRA 来不及起振、主频被拉向共振（HE56 实测 ~179Hz 而非 170Hz）；≥100ms 才准确，故取 100ms。
- `MAX_DT_MS=40` 必须小于 `EVENT_MS`，否则一帧迟到会跳过事件。
- `submit(left,right,pitchHz)`：前置检查 `PhoneHdHaptics.enabled` 与 `HapticInjector.isHapticReady()`；
  被更高优先级占用时 `resetBuffer()` 静默返回。
- **type4 PWLE 模式**：`submit(..., pcm, channels, sampleRate)` 额外接收原始 PCM；从 ch2/ch3
  取较强一路，按采样数累积 200ms，调用 `PwleNative.convert()`（PCM2PWLE）后经
  `HapticInjector.startEnvelope()` 下发。失败时退化为分块峰值 + `lastPitchHz` 的简单包络。
  该模式不使用 HE 编码器，静音/停流时冲刷不足 20ms 的尾块直接丢弃。
- 静音判定 `amp < AUDIO_ACTIVE_AMP=4`：不刷新租约，`flush()` 投递已累积的分块。
- 有效输出：刷新 `lastActiveNs`、`acquire(AUDIO)`、`shiftIntoRange` → `hzToHe`、`addSample`，
  满块后 `startEffect(json, AUDIO)`。
- **看门狗**（`GkmeAudioHdWatchdog`，50ms）：距上次有效输出 ≥`AUDIO_RELEASE_MS=120ms` 且 owner 是 AUDIO 时，
  先冲刷未投递块；若无冲刷则释放优先级并停止。优先级非粘性。
- **分块换块不再 `stop()`**：`RemoteHapticService.startTencentEffect` 直接 `start()` 新效果接管当前
  track。真机实测 `stop()` 是**全局取消**（start 新效果后 stop 旧效果会连新的一起停），故只在整条流
  真正结束时停一次。见 [richtap-hd-vibration.md §13](richtap-hd-vibration.md)。
- 常量：`ONSET_ACCENT_MS=5`、`START_OVERSHOOT=5.0`。

### 2.2 PcmHeEncoder

`haptic/PcmHeEncoder.kt`。把逐帧 `(amp01, HE)` 切成多事件 HE。

- 默认 `eventsPerChunk=16, eventMs=200`，被 HdPcmStreamer 用 2/100 构造。
- 默认每事件 `POINTS=4`；type 2 + core ≥ 24 时 `HdPcmStreamer` 会切换为
  `pointsPerEvent=16, he2=true`，输出原生 HE2.0（事件内 16 点包络），非 type 2 仍保持 4 点 HE1.0。
- 每事件 4 点时，**控制点时间必须聚到事件两端**（`0, 2, eventMs-2, eventMs`，`EDGE_POINT_MS=2`）：
  真机实测均匀分布（`0, eventMs/3, 2eventMs/3, eventMs`）会让引擎给每个事件叠加约 25–30% 时长的
  起振/衰减，造成事件边界掉幅；聚到两端则事件内部平直、相邻事件无缝。见
  [richtap-hd-vibration.md §13](richtap-hd-vibration.md)。
- 每个事件用**两个电平**（起点沿用上一事件收尾 = 跨分块连续，终点为本事件聚合电平），引擎在
  控制点间线性过渡 → 事件内平滑、事件间无跳变。事件级幅度取 `max(均值, 峰值×PEAK_MIX)`（`PEAK_MIX=0.85`），
  保留攻击/峰值瞬态、避免被邻近平稳样本拉低（纯均值会使包络发闷）。
- **真机硬约束**：单效果 ≤16 事件；每事件 Curve 必须恰好 4 点（否则 HAL `Invalid time param` 整条无输出）；
  单事件 ≤5000ms。见 [richtap-hd-vibration.md §9.2](richtap-hd-vibration.md)。
- 基频钳制 `BASE_MIN=20..BASE_MAX=80`；曲线偏移钳制 `MAX_OFFSET=60`。
- 每个控制点先按实际驱动 HE 做补偿，再 `amplitudeToCurve`（`edgePoint`）。
- **额外脉冲**（`Pulse` 列表，经 `appendPulses` 追加，受 `MAX_EVENTS=16` 约束）：
  - 音频起点过冲 `detectStart`：每次静音→有声必发；强度 = `amplitudeToCurve(min(1, 起始音量 × 5.0))`，
    时长 5ms，用于补偿 LRA 从静止起振时的幅度不足。
- `flush()` / `noteSilence()` 会把下一次有声帧标记为音频起点；`reset()` 保留 `seamAmp/seamHe`。
- `setSeam(amp01, he)`：把下一段跨接起点设到指定电平/频率，供“先投即时效果、再无缝切入流式分块”使用。
- `compensateFrequency`（默认 true）：音频/自适应扳机做幅度-频率补偿；游戏大小马达启发式通路传 false，
  直接透传强度（真机谐振点与 169Hz 假设不符）。
- `addSample()` 在收走已满分块后仍把当前帧计入新分块，分块提交节拍与效果时长严格对齐，
  不会在每块末尾丢掉一个帧间隔。

> 设计细节与真机复核见 [richtap-hd-vibration.md §9](richtap-hd-vibration.md)。

---

## 3. PhoneHdHaptics 与下发（app 进程内）

### 3.1 PhoneHdHaptics

`haptic/PhoneHdHaptics.kt`。手机 LRA HD 门面 + 节流重投递。

- `enabled`（设置同步）；`playMotors(left,right,frequencyHz,source)`：
  - `amp=max(l,r)`，**不再做 16 级幅度 / 4 级 HE 量化**（量化台阶本身会引入失真；重启频率由节流/流式控制）。
  - `frequencyHz>0` 且低于下限 → 低频（逐周期单独投递脉冲）；否则 `hzToHe` 直出 HE 频率；`frequencyHz<=0` 用
    `frequencyForMotors` 启发式（`r>l→≈210Hz`，否则（含相等）→谐振点）。
  - **幅度-频率补偿**：`frequencyHz>0`（真实音高）走补偿；`frequencyHz<=0`（大小马达启发式）**不补偿、直接透传强度**（`startContinuous(..., compensate=false)`）。真机谐振点与 169Hz 假设不符，补偿会把 ≈210Hz 反抬到强于谐振点。
  - `acquire(source)` 失败静默返回 true。
- 调度线程 `GkmeHdUpdate`，tick 间隔按模式：低频按目标周期；type2 实时调参 16ms；流式分块采样 25ms；
  PWLE/legacy 连续 100ms。
  - 低频：每个周期单独投递**单个**脉冲效果（`RichTapLowFreq.pulse`），不在一条效果里塞多个脉冲。
  - 普通连续按 backend 分流：
    - **type2 core≥32**（`realtimeAdjust`）：`updateParameter` 实时调参（16ms 采样、无量化）；
    - **type1 / 旧 type2**（非 PWLE）：默认用单条 5s 长效果保持（稳定态每 4s 才刷新一次，避免周期重投递
      重启 LRA）；参数变化时进入 `PcmHeEncoder` 流式分块（100ms×2 事件、200ms/块、无 stop 链接），
      稳定约 300ms 后切回长效果，不再无谓每 200ms 重启；
    - **PWLE**：保留单效果 + `MIN_RESUBMIT_NS=500ms` 节流与 `REFRESH_NS=4s` 刷新。
- 其他入口：`playClick`（BUTTON）、`playEffect`、`playPrebaked`、`playLowFrequency`、`stop(source)`。
- **游戏 rumble 不做低频脉冲分段**（会一顿一顿）：低频（强）马达用谐振点、高频（弱）马达用 ≈210Hz 的连续效果，且该通路**不做幅度-频率补偿**（直接透传强度）。

### 3.2 HapticInjector

`controlled/HapticInjector.kt`。HD 下发门面、所有权/下发；**在 app 进程内运行**：

- `init` 直接 `RemoteHapticService(context.applicationContext)` 实例化，成功即用
  （`service` 指向该本地实例），不涉及 Shizuku 授权/绑定。这样震动调用方是
  **前台 app 的 uid**，不会被系统的"后台震动"策略丢弃（见 §9）。依赖 manifest 显式声明的
  `<uses-library android:name="richtap-api" android:required="false" />`（无需再依赖 AAR）。
- 本机不支持时（`available=false`，例如非小米 ROM / 无 `richtap-api`）`isHapticReady()` 为 false，
  调用方回退普通 `Vibrator`。
- 本地实例经 `refreshCapabilities`（`available/version/playerType/realtimeAdjust`），每个能力查询都 try/catch。
- 内嵌 `HapticArbiter`；`startPattern` / `startEffect` 先 `acquire(source)`。
- `startEffect` 在实现无该通路时回退 `startPattern`。
- `updateParameter` 仅当 `realtimeAdjust`，amplitude 0-255 换算成 0-100。
- `startContinuous`：`CONTINUOUS_DURATION_MS=1000`，禁止 `loop=-1`（HAL 循环衔接有约 200ms 断点）。
- `isHapticReady()` 不满足时，调用方回退系统 `Vibrator`。

### 3.3 RemoteHapticService

`controlled/RemoteHapticService.kt`。反射调用 hidden API；由 app 进程内直接实例化
（调用方 uid = app）。

- `init`：优先 `tryInitType2()`，失败回退 `tryInitType1()`，再失败且系统 ≥ Android 16
  时回退 `tryInitType4()`（PWLE）。
- **type2 RichTapPerformer**：`richtap.os.PhonyVibrationEffect` / `android.os.RichTapVibrationEffect`；
  `checkIfRichTapSupport` 解版本；反射 `createPatternHeWithParam/createHapticParameter/createPatternHeParameter`。
  - `startPattern/startEffect` 统一走 `He2Json.parse`：core ≥ 24 用 `RichTapRawCodec.encode(document)`
    原生 HE2.0 raw（多 pattern、`Index`、16 点）；core ≤ 23 用 `He2Converter.toHe10BestEffort`
    降级后走 HE1 raw。
  - `supportsNativeHe20()` = type 2 && core ≥ 24，供 PCM 编码器选择 16 点/HE2.0。
  - 第五个 `freq` 参数恒传 0（与 SDK `RichTapPerformer.start()` 一致），频率由事件
    `Parameters.Frequency` 决定。
- **type1 TencentPerformer**：`android.os.HapticPlayer` + `DynamicEffect.create(String)`；
  `startTencent` 必须先 `stop` 再 `start`。
  - `mPackageName` 反射补值：`app_process` 下为 null 必须补，否则 `start()` NPE；**app 进程内该字段是
    hidden API `blocked`（`getDeclaredField` 直接抛异常）**，因此读取失败时置 `packageField=null` 跳过，
    厂商构造函数会用当前包名自动填好。
- **type4 PWLE**：Android 16+ 公共 API，不依赖 RichTap/厂商 hidden API；见 §3.4。
- `updateParameter`：`PARAM_TAG=256/513/514`，senderId 组 1。
- `swapVibrationIndex` 暂未接入设置，保留与 SDK 对齐。

> HE 格式逆向、HE 2.0→1.0 转换、`encapsulate()` 等细节见
> [richtap-hd-vibration.md §3、§4](richtap-hd-vibration.md)。

### 3.4 type4 PWLE（Android 16+ 包络震动）

`RemoteHapticService.PLAYER_PWLE = 4`。归属“高清震动（HD）”设置，无需独立开关。

- **探测**：`Vibrator.areEnvelopeEffectsSupported()` 为 true，且
  `Vibrator.getFrequencyProfile()` 给出有效的 `min/max` 频率（NaN 视为不支持）；
  `Vibrator.getEnvelopeEffectInfo()` 提供控制点数/最短/最长控制点/总时长上限。
- **优先级**：type2 RichTap → type1 Tencent → type4 PWLE。前两者不可用时才启用，
  因此已有 RichTap 机型不会改变现有手感；无 `richtap-api` 的 Android 16 设备
  也能获得带频率的 HD 震动。
- **非 PCM 路径**（游戏 rumble、按键、预置效果）：HE JSON 经
  `haptic/PwleEncoder.kt` 转成 advanced PWLE 控制点。频率按设备
  `min/resonant/max` 重新映射（HE 56 = 谐振点），振幅按引擎强度律反变换；
  事件间空隙插 0 幅度点，收尾淡出。
- **PCM 路径**（电脑音频 → 手机马达）：`HdPcmStreamer` 在 PWLE 模式下从交错
  PCM 的 ch2/ch3 取较强一路，累积 200ms 后调用 **Google PCM2PWLE**
  （`cpp/pwle/`，Apache-2.0，JNI 见 `PwleNative`）生成 advanced PWLE 控制点，
  再通过 `HapticInjector.startEnvelope()` 下发。转换失败时退化为
  “分块峰值 + 主导音高”的简单包络。
- **为什么用 PCM2PWLE**：它包含滤波 → 希尔伯特幅度/频率包络 → RDP 控制点
  提取 → JND/最短时长约束，比逐帧幅度+单一音高更接近原始 PCM 的包络与音高。
  上游默认会把瞬态替换成 preset primitive 并在 PCM 中静音；本集成只消费 PWLE，
  因此在 JNI 中关闭 preset 检测（`ampRatioThreshold=2.0`），保留瞬态在包络里。
- **限制**：
  - 上游按分块归一化；JNI 用分块峰值还原绝对幅度，跨分块仍可能有轻微电平起伏。
  - `WaveformEnvelopeBuilder` 每次播放新效果会替换旧效果，没有 RichTap 的“无 stop
    链接”；分块之间可能有极短切换间隙。
  - 需要真机（支持 PWLE 的 Android 16 设备）验证频率映射与包络手感。

---

## 4. DualSense USB 音频触觉（native）

> 此通路与手机 LRA RichTap **完全无关**。它被编进 `libgkme_sdl`（与 `sdl_bridge.cpp` 同库）。

`input/usb/HapticNative.java` 声明 5 个 native 方法，实现见 `cpp/haptic_native.c`：

- `nativeConnectHaptics(fd, ifaceId, altSetting, epAddr)`：`USBDEVFS_SETINTERFACE` 选 alternate setting。
- `nativeEnableHaptics()`：清空 URB 槽、分配上采样缓冲、置能。
- `nativeSendHapticFeedback(buffer, len, gain)`：stereo→quad 展开（ch0=0，ch1/2=left，ch3=right），
  带权 gain（权重 1.35/1.65/1.55，gain 钳 0..2.75），3kHz→48kHz 线性上采样 16 倍，提交 ISO URB。
- `nativeSendNativeHapticPcm(buffer, len)`：直通已上采样的 48k/4ch PCM，`%8==0` 且 ≤3920。
- `nativeCleanupHaptics()`：停能、flush 在飞 URB、释放缓冲、复位状态。

常量：`INPUT_CHANNELS=2`、`OUTPUT_CHANNELS=4`、`UPSAMPLE_FACTOR=16`、`ISO_PACKET_COUNT=10`、
`ISO_PACKET_SIZE=392`、`MAX_OUTPUT_BYTES=3920`、`PIPELINE_DEPTH=3`。全局 `pthread_mutex_t g_haptic_mutex`
串行化所有 JNI 入口。

Java 发送线程 `DualSenseHapticSender`：线程名 `DualSense-Haptics`、`URGENT_AUDIO`、队列 64，
native 模式下空闲补 10ms 静音帧（见 [usb-drivers.md §4](usb-drivers.md#4-dualsense-自适应扳机与-hd-震动)）。

---

## 5. Switch HD rumble

`service/PcmHdRumbleAnalyzer.kt`（纯 JVM）+ `input/usb/HdRumbleCodec.java`。

- `PcmHdRumbleAnalyzer`：把语音线圈 PCM 分析成双频段参数。频段 40..1252 Hz，18 个对数间隔候选，
  噪声门 0.015，平滑 0.6，第二音需频率比 ≥1.8 且幅度 ≥第一音 0.3。块长 ≈10ms。
- `HdRumbleCodec`：Nintendo 线格式编码（`encodedFreq`/`encodedAmp`/`writeClassicSide`/`proCon2*`）。
- 应用：`AudioPlaybackService` Switch HD 分支 → `onHdRumble` → `physicalControllerHandler` → 手柄报文。

### 5.1 自适应扳机 → 手柄握把 HD

`AdaptiveTriggerHandler` 转手柄马达（`CONTROLLER_MOTOR` / `CONTROLLER_TRIGGER` 兜底）时会带上**左右各自**的原生频率
（`MotorOutput.leftFrequencyHz` / `rightFrequencyHz`）。`MainActivity.vibrateControllerForAdaptive` 按目标能力分流：

- 支持原生 HD rumble（Switch Pro / Pro 2）或语音线圈（DualSense）→ `AudioPlaybackService.setAdaptiveTriggerHaptic(index, …)`。
  - Switch：左右各用自己频率落在 high 频带（`onHdRumble`），变化才重发；仅当任一侧带原生频率（>0）时走此通路。
  - DualSense（USB 驱动）：`GkmeAdaptiveVc` 线程按 10ms/块持续合成 ch2/ch3 音圈音调（`onVoiceCoilPcm`），左右各自独立载波相位/频率，包络斜坡避免爆音。
    即使效果**不带原生频率**（Feedback/Weapon/Bow）也走此通路，用 `ADAPTIVE_DEFAULT_FREQ_HZ=255` 合成 PCM。
    **低频（≤`ADAPTIVE_PULSE_MAX_HZ=40`）改为脉冲串**：以 `ADAPTIVE_PULSE_CARRIER_HZ=170` 载波、按请求频率启停（半正弦窗，
    占空 `ADAPTIVE_PULSE_DUTY=0.5`）合成——连续低频正弦几乎推不动音圈，脉冲串才可感知。
- 其余手柄忽略频率，走幅度马达 `setControllerMotorsVibration`。

> 该通路按控制器索引寻址，与语音线圈设备选择相互独立。**优先级高于同手柄的游戏 rumble**：HD/音圈生效期间
> `PhysicalControllerHandler.setAdaptiveTriggerActive(index, true)` 会抑制该手柄的基马达 rumble（`rumble`）
> 与语音线圈马达（`setControllerMotorsVibration`），并清掉已锁存的马达输出；扳机停止后恢复。
>
> DualSense 上 compatible-vibration HID 报文与 audio-haptics PCM **互斥**：任何带马达 flag 的合并报文都会把
> 手柄切回兼容震动模式、掐断音圈音调（听感为断续）。因此激活自适应扳机时同步调
> `PhysicalControllerBackend.setAdaptiveVoiceCoilActive(index, true)`，`sendCombinedReport` 据此在音圈生效期间
> 强制省略马达 flag（只保留扳机/LED），避免游戏 rumble/LED 报文与合成 PCM 争抢而把音圈音调打断。

### 5.2 第三方音圈：Flydigi APEX 6 Pro（实验）

> 代码：`input/usb/Apex6Controller.kt`、`input/apex/Apex6Protocol.kt`、`Apex6VoiceEngine.kt`、
> `Apex6TriggerRenderer.kt`、`ButterworthDecimator.kt`；由 `UsbDriverService` 的 USB 后端驱动。

APEX 6 Pro 的四个音圈（左右握把 + 左右扳机）走厂商 HID 集合（usage page `0xFFA0`）的 GPA6
实时流。GKME 让 **USB 驱动接管整只设备**，而不是让 SDL/InputManager 读输入、另开一个 USB sink：

- `Apex6Controller` 在 `UsbDriverService` 里 claim 全部接口，解析同一接口上的 `0xEF` 输入报文
  （SDL `SDL_hidapi_flydigi.c` 的布局：摇杆、扳机、M1–M4、LM/RM、陀螺仪、加速度计），
  同时发送 `0x1C` acquire（15 s 心跳）、`0x01` info、`0x10` status。
- 因为设备先被 USB 后端拿走，SDL 的 HIDAPI 不会占用厂商集合；`AUTO` 选驱会优先命中
  `GKME_USB`（`isUsbDriverCompatible` 已加入 APEX）。
- **PC 音频**沿用 `AudioPlaybackService` 的 4ch/48k 帧：ch2/ch3 取出后经 4 阶 Butterworth 低通
  （`ButterworthDecimator`）降到 1 kHz，再按 8 样本/8 ms 打包成 `0x57` 实时报文。
- **游戏 rumble** 在无 PCM 时用 65 Hz（左）/150 Hz（右）载波补齐；有 PCM 时以 PCM 为准。
- **自适应扳机**：`setAdaptiveTriggerEffects` 把 11 字节 DualSense 效果交给 `Apex6TriggerRenderer`。
  APEX 6 Pro 的扳机只能振动，不能产生阻力，所以按“位置 → 幅度”渲染；阻力类效果只在按压加深时
  产生一个短促的棘轮，弓类效果随行程渐强。
- **生命周期**：首次写入前发 `0x53` 使能（等待 94 ms），静音 3 s 后交还固件；PCM 队列保留最新
  64 个 1 kHz 样本，避免网络抖动导致长时间断流。

**限制（必须真机复核）**：

- 只有驱动为 `AUTO` 或 `GKME_USB` 时才走这条路；强制选 SDL3 会退回 SDL 的 Flydigi 驱动，
  音圈流不工作（输入仍可用）。
- 目前只实现 1 kHz；ApexSenseBridge 的 2 kHz 模式（每 8 ms 两个 8 样本报文）尚未接入。
  设备自带的 1 kHz 测试音会被 400 Hz 低通衰减，验证请用 200–400 Hz 或直接播放游戏 PCM。
- 扳机效果是“按语义近似”的振动渲染，不是 PadForge/ApexSenseBridge 的完整波形合成；左右扳机在
  固件里共用一路信号，两个不同效果会混合。
- Steam Controller 2026（Triton）与 SInput 已由 GKME-USB 接管，见 §5.2–5.4；DualSense 与 Switch 通路不变。
- 协议事实与节奏来自 ApexSenseBridge（MIT）与 openflydigi（MIT/CC0）；未使用 PadForge
  （CC BY-NC-SA 4.0）的代码。JVM 单测里有一条按 PadForge `Apex6Command`/`Apex6Stream`
  布局生成的 golden 报文，用来交叉确认帧头、长度、采样编码与校验和。

### 5.3 SInput 手柄（USB 驱动）

> 代码：`input/usb/SInputController.kt`、`input/usb/SInputProtocol.kt`。

SInput 是 Hand Held Legend / HOJA 一系开源手柄的 HID 协议，识别 ID 与 SDL 的
`SDL_hidapi_sinput.c` 一致（`2E8A:10C6/10DF/10DD/10E0/10E5`、`38D2:1014`）。USB 驱动接管后：

- 启动时发 `0x03 0x02` features 查询，读回协议版本、轮询间隔、IMU 量程、按键/触摸板能力；
- 输入报文 `0x01`（64 字节）：按键 3–6、摇杆 7–14、扳机 15–18、IMU 23–34；
- 音圈/马达：type 1 帧（48 字节，`0x03 0x01 0x01`）带左右各两组 `(频率, 幅度)`，
  由 `setHdRumble` 从 PC 音频分析出的双频段驱动，50 ms 刷新；
- 普通 rumble 走 type 2 帧；玩家灯 / RGB 走 `0x03` 命令。

限制：

- type 1 是“单音 + 包络”，不是 PCM；复杂音效只能近似。
- 触摸板 1/2 已映射为 GKME 的触摸事件（pointer 0/1，DOWN/MOVE/UP），点击走触摸板按键位；
  双触摸板与单触摸板双指都按两个 pointer 处理。
- 只在 USB 有线模式验证；无线/蓝牙路径不在 USB 驱动范围。

### 5.4 Steam Controller 2026（Triton，实验）

> 代码：`input/usb/SteamTritonController.kt`、`input/usb/SteamTritonProtocol.kt`。

已按 USB 驱动接入，`AUTO` 会命中 `28DE:1302/1304/1305`：

- 启动时发 feature report `0x87`（`SETTING_LIZARD_MODE=9`，值 0）关掉 lizard mode，
  每 3 s 重发一次；
- 输入 `0x42`：`TritonMTUNoQuat_t` 布局（按钮 u32、扳机、摇杆、触摸板、压力、IMU），
  双触摸板映射为 pointer 0/1 的 DOWN/MOVE/UP；
- 音圈 PCM：`0x86` 配置 + `0x88` 立体声包，**mu-law 模式**每包 31 帧，
  每 31/8000 s = **3.875 ms** 一包，即 **258 包/秒**；48 kHz 输入先经 3.5 kHz Butterworth
  低通再 6 倍抽取到 8 kHz；
- 普通 rumble 用 `0x80`（PCM 运行时让位给音圈流）。

**为什么用 mu-law 而不是 16-bit**：16-bit 模式每包 15 帧，需要 1.875 ms 一包（533 包/秒），
Android 的同步 `bulkTransfer` 在这个频率上没有余量；mu-law 把周期拉到 3.875 ms，
同样的 64 字节包能稳定下来，代价是 8-bit 动态范围。后续要做 16-bit，需要先实现 URB/异步写队列。

限制：

- **没有真机验证**。协议与偏移来自 SDL 的 `SDL_hidapi_steam_triton.c` 和 Valve 的
  `controller_structs.h`；接口选择（尤其 Puck 的多控制器接口）需要实测。
- 只解析 `0x42` 有线状态；`0x47` 时间戳变体与 `0x45` BLE 状态尚未接入。
- 一个 Puck 只接管一个控制器接口；多控制器同屏需要按接口逐一枚举。
- 触摸板的压力/点击已进协议层，手势仍走 GKME 现有的触摸板手势。




---

## 6. 线程模型

| 组件 | 线程/同步 |
|------|-----------|
| `RichTapEngine/He/RawCodec/LowFreq/Frequency` | 无状态/常量表，JVM 单测友好 |
| `PcmHeEncoder` | 由调用线程串行；`HdPcmStreamer` 用 `synchronized(lock)` 保护 encoder |
| `HdPcmStreamer` | `submit/stop` 调用线程；独立 `GkmeAudioHdWatchdog`（50ms）持 `lastActiveNs` |
| `PwleNative` (PCM2PWLE) | 由 `HdPcmStreamer.submit` 在音频线程调用；每 200ms 分块一次 |
| `PhoneHdHaptics` | `want*` 用 `@Volatile`；单线程调度器 `GkmeHdUpdate`（100ms）应用参数 |
| `HapticArbiter` | 单 `lock`，短临界区 |
| `RemoteHapticService` | Binder 线程池；所有下发/停止在 `synchronized(lock)` |
| `PcmHdRumbleAnalyzer` | 有状态，**非线程安全**，由单一音频线程调用 |
| `AudioPlaybackService` 自适应扳机 HD | `@Synchronized` 状态 + 独立 `GkmeAdaptiveVc`（10ms 块，双端斜坡） |
| `haptic_native.c` | 全局 mutex + 3 个 ISO slot |

---

## 7. 关键常量速查

| 常量 | 值 |
|------|----|
| 谐振 HE / Hz | 56 / 169.1 |
| 强度律底数 | 1.14 |
| Q / 最大补偿 | 10.0 / 2.0 |
| HE 可用范围 | 107.2–280.3 Hz（实测） |
| 曲线点数 | HE1: 4；HE2: 4–16 |
| 事件上限 | 16 / pattern |
| pattern 段数 | HE2: 建议 ≤4（SDK 超过会警告） |
| 单事件时长上限 | 5000ms |
| 分块 | `EVENT_MS=100 × EVENTS_PER_CHUNK=2 = 200ms` |
| AUDIO 活跃/释放 | 4 / 120ms |
| 低频脉冲 | ratio 0.35、min 3ms、min period 4ms |
| 控制点内缩 / accent | `EDGE_POINT_MS=2` / 5ms |
| 连续调度 tick | 实时 16ms / 流式 25ms / legacy 100ms |
| legacy 重投递 | 500ms 最小 / 4s 刷新（PWLE 等） |
| 连续效果时长 | 5000ms |
| 量化 | 已移除（全精度） |
| type2 头部 tag | 256/513/514 |
| PWLE 分块 / 最短尾块 | 200ms / 20ms |
| PWLE 控制点 | 设备 `min/max` 与最短/最长时长约束；HE 56 = 谐振 |
| DS5 通道/上采样/ISO | 4ch / ×16 / 10×392B |
| DS5 管线深度 | 3 |
| Switch HD 频段 | 40–1252Hz，18 候选 |

---

## 8. 已文档化与代码新增的对应关系

### 8.1 `richtap-hd-vibration.md` 已覆盖

- 强度律/频率表/幅度-频率补偿（§11）→ `RichTapEngine`、`PcmHeEncoder`、`RichTapLowFreq`。
- 低频脉冲串（§10）→ `RichTapLowFreq`。
- 多事件分块流式（§9）→ `PcmHeEncoder`、`RichTapHe.pattern`、`shiftIntoRange`、`startEffect`。
- 设备只认 HE1.0 / 4 点曲线 / 16 事件 / ≤5000ms（§3.3、§9.2）。
- type1 与 `mPackageName` 坑（§3.2、§4）；Shizuku user service 方案（§5.1、§8，现已废弃，改为 app 进程内）。

### 8.2 代码新增、实验档未覆盖

1. type2 `RichTapPerformer` 完整实现（`RichTapRawCodec`、`He2Json`、`RemoteHapticService.tryInitType2`）。
2. **完整 HE2.0 通路**：`He2Json`（HE1/HE2 解析+序列化）、`He2Converter`（SDK 兼容 +
   best-effort 降级）、`RichTapHe2`（多 pattern/16 点/Index/transient 构造）、
   `RichTapRawCodec.encode(document)` 按 core 自动选择 HE1/HE2。
3. 实时调参 `updateParameter` / `supportsRealtimeAdjustment`；增加来源校验，避免被抢占后串扰。
4. 优先级仲裁（`HapticSource` / `HapticArbiter` / `HdPcmStreamer` 音频租约看门狗）。
5. 控制点聚两端（`EDGE_POINT_MS=2`）+ 分块无 `stop()` 链接（取代早年 `SEAM_BOOST` / `SEAM_FADE_MS`）。
6. 音频起点过冲 `ONSET_ACCENT_MS=5` / `START_OVERSHOOT=5.0`。
7. 基频钳制与曲线偏移钳制。
8. 预置效果资源加载 `RichTapPrebaked` + `richtap_prebaked.json`。
9. Switch HD rumble 与 DualSense 音频触觉两个独立子系统。
10. type2 PCM 编码：`HdPcmStreamer` 在 `nativeHe20` 时切到 16 点/HE2.0，否则保持 4 点/HE1.0。
11. **Android 16+ PWLE（type 4）**：`cpp/pwle/`（Google PCM2PWLE 核心 + JNI）、
    `haptic/PwleNative.kt`、`haptic/PwleEncoder.kt`（HE→PWLE）、`RemoteHapticService.PLAYER_PWLE`、
    `HdPcmStreamer` 的 PCM 分块模式、`HapticInjector.startEnvelope()`。PCM 路径直接使用
    PCM2PWLE；rumble/按键/预置效果走 HE→PWLE 适配。

### 8.3 文档与代码的过时差异（需注意）

- [已修复] 旧的 `RichTapEngine` 逆向线性表 HE→Hz 在两端偏差大（HE0 标 86.7Hz 实测 107Hz、
  HE100 标饱和 225Hz 实测 280Hz）。本轮加速度计逐点标定得 **107.2–280.3Hz**，`HE_HZ` 已按实测替换。
- 实验档 §8 仍留 `[ ] 尝试 transient`，但 `RichTapHe.click` 注释表明真机 transient 得到空效果，已改用
  continuous 模拟。

---

## 9. 已知问题 / 注意事项

| 问题 | 证据 |
|------|------|
| [已修复] 曲线 `Frequency` 小数偏移曾被 `optInt` 截断；现由 `He2Json` 用 `optDouble().roundToInt()` 保留 | `He2.kt` 曲线解析 |
| [已修复] type2 `startPattern` 把非 0 `freq` 传给 `createPatternHeWithParam` 第 5 参；SDK 恒传 0 | `RemoteHapticService.startRichtap` |
| [已修复] `swapVibrationIndex` 已接入 `RemoteHapticService`/`HapticInjector`（默认 false，无 UI） | `RemoteHapticService.kt`、`HapticInjector.kt` |
| [已修复] HE2.0 transient `Duration=0` 未补 48ms，预置瞬态效果在 type2 可能失效 | `RichTapRawCodec.encodeHe20`、`He2Converter.normalizeForHe20` |
| [已修复] `updateParameter` 在来源被抢占后仍可能调到新效果（跨来源串扰） | `HapticInjector.updateParameter` 增加 `source` 校验 |
| 无 type2 真机：HE2.0 raw 布局与 SDK bytecode 对齐，但没有真机 golden dump/加速度计验证 | `RichTapRawCodecHe2Test` 为 JVM 结构测试 |
| type2 core 24–31：SDK 旧路径会先 stop 再 start，当前实现不 stop；替换语义待真机验证 | `RichTapUtils.playHaptic` vs `RemoteHapticService.startRichtap` |
| type2 未传 `VibrationAttributes`（SDK API≥33 可选传入）；DND/usage 路由待验证 | `RemoteHapticService.startRichtap` |
| `HE_HZ`/Q/幅度补偿按 `manet` 标定，其他 type2 机型 LRA 可能不同 | `RichTapEngine` |
| [已修复] `RichTapHe.pattern` 只 `take(4)` 不补齐，少于 4 点会产出非法曲线（当前生产者都固定 4 点） | `RichTapHe.kt:112` |
| [已修复] 被高优先级占用时 `HdPcmStreamer.resetBuffer()` 直接丢缓冲，解禁后损失约 0.2s（改为限时保留） | `HdPcmStreamer.kt:119-124` |
| [已修复] 主线程卡顿 >40ms 时真实流逝时间被 `MAX_DT_MS` 截断，时间轴压缩/滞后（文档原表述为"跳桶"，已更正） | `HdPcmStreamer.kt:60-64,137,162` |
| [已修复] `EVENT_MS=50` 时 LRA 未起振、主频被拉向共振（真机加速度计：HE56 实测 ~179Hz）；改为 100ms 后 170Hz | `HdPcmStreamer.kt:38-52` |
| `Q`、`MAX_FREQ_COMPENSATION`、`EDGE_POINT_MS`、`START_OVERSHOOT` 建议按真机手感标定 | 各文件 |
| `HdPcmStreamer`/`PhoneHdHaptics`/`RemoteHapticService`/`haptic_native.c` 无 JVM 测试 | 依赖设备/USB |
| PWLE 无真机：本机（manet）`dumpsys` 显示 `primitives=[]`、`envelope -a` 为 `ignored_unsupported`，无法验证频率映射/包络手感；需在支持 PWLE 的 Android 16 设备上复核 | `dumpsys vibrator_manager`、`PwleEncoderTest`（JVM） |
| PCM2PWLE 逐分块归一化，JNI 用分块峰值还原绝对幅度；跨分块可能有轻微电平起伏 | `pwle_jni.cpp` |
| PWLE 效果替换没有 RichTap 的“无 stop 链接”，每 200ms 分块间可能有极短切换间隙 | `RemoteHapticService.playPwle` |
| 上游瞬态 preset（CLICK/THUD）未接入；JNI 关闭 preset 检测以保留瞬态在包络内 | `pwle_jni.cpp` |

### 9.1 HyperOS 后台震动策略与 app 进程内 RichTap（已修复）

真机（HyperOS / 本机仅 type1）实测：从 **Shizuku 用户服务（shell, uid 2000）** 下发的 RichTap
`DynamicEffect` 会被 `VibratorManagerService` 判为 `ignored_background` 直接丢弃：

```
dumpsys vibrator_manager → effect | ignored_background | usage: MEDIA | com.android.shell (uid=2000) | reason: DynamicEffect
```

判定依据是**调用方 uid**（`mPackageName` 设成 app 包名也无效，dumpsys 仍显示 uid 2000）。
`RemoteHapticService` 自身逻辑正确（`available=true`、效果 `mEffects=1 enc=34` 有效），
同一调用在纯 `app_process` 探针下同样被忽略——即"能调用、无异常、但不震"。

解决：把 RichTap 驱动搬到 **app 进程内**（前台 uid），并在 manifest 声明
`<uses-library android:name="richtap-api" android:required="false" />` 获得隐藏 API 访问权，
`ignored_background` 随即变为 `running`，马达正常震动。

- `<uses-library>` 已在 `AndroidManifest.xml` 显式声明，**不再依赖 `RichTap_ASDK_2.2.0.aar`**（代码不调用 SDK）。
- app 进程内 `mPackageName` 是 hidden API `blocked` 字段（`getDeclaredField` 抛异常），
  `RemoteHapticService` 对其读取失败时置 `packageField=null` 跳过，厂商构造函数会自动填包名。
- 无 `richtap-api` 的机型 app 进程内会得到 `available=false`，HD 不可用，回退普通 `Vibrator`。

---

## 10. 相关文档

- 实验档案与真机标定：[richtap-hd-vibration.md](richtap-hd-vibration.md)
- PCM2PWLE 来源、版本与许可：[`../android/src/main/cpp/pwle/README.md`](../android/src/main/cpp/pwle/README.md)
- 被控端 Shizuku 用户服务：[controlled-native.md](controlled-native.md)
- DualSense 输出报文与音圈端点：[usb-drivers.md](usb-drivers.md)
- 音频下行来源与路由：[service-transport.md](service-transport.md)
