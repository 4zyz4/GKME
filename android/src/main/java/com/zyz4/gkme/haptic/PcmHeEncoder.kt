package com.zyz4.gkme.haptic

import kotlin.math.roundToInt

/**
 * 把逐帧 PCM 的（归一化幅度, HE 频率）编码成 **HE1.0 或 HE2.0 多事件效果**。
 *
 * - 默认 `he2=false, pointsPerEvent=4`：产 HE1.0，兼容 type 1 / core ≤ 23；
 * - `he2=true, pointsPerEvent=16`：产 HE2.0，供 type 2 / core ≥ 24 保留事件内包络。
 *
 * 真机实测的硬约束（见 docs/richtap-hd-vibration.md）：
 * - 单条效果最多 [eventsPerChunk] 个事件（本机 16；超出会被 HAL 整条丢弃）；
 * - 每个事件的 `Curve` **必须恰好 4 个控制点**（非 4 点会让 HAL 报 `Invalid time param`
 *   并使整条效果无输出）；
 * - 单个事件时长 ≤ 5000ms。
 *
 * 因此这里把时间轴切成 [eventsPerChunk] 个 [eventMs] 长的事件；HE1.0 每事件压成 4 个
 * 控制点，HE2.0 可用 4–16 点（默认 16）保留事件内包络。
 *
 * **控制点时间必须聚到事件两端**（`0, ε, eventMs-ε, eventMs`）而不是均匀分布
 * （`0, eventMs/3, 2eventMs/3, eventMs`）。真机加速度计实测：均匀分布时厂商引擎会给
 * 每个事件叠加一段**与其时长成比例的平滑起振/衰减**（约 25–30% 时长），于是每个事件边界
 * 都出现明显掉幅（200ms 事件约 45ms 下陷、500ms 约 140ms、4000ms 约 1.2s 缓慢升降）；
 * 而把控制点聚到两端后，事件内部保持平直、相邻事件无缝衔接（16×100ms 单条效果经加速度计
 * 测得包络 0.97–1.01，完全连续）。见 `docs/richtap-hd-vibration.md` §13。
 *
 * 每个事件用**两个电平**（事件起点沿用上一事件收尾电平、终点为本事件聚合电平）线性过渡，
 * 因此整条效果是一条连续的分段线性包络，事件间无跳变。纯 JVM 代码，便于单测。
 */
class PcmHeEncoder(
    private val eventsPerChunk: Int = 16,
    private val eventMs: Int = 200,
    /**
     * 音频起点过冲：每次从静音进入有声时，在起点额外插入一条 [accentMs] 时长的
     * `continuous` 事件（引擎内部调度，与常规事件可重叠），让 LRA 更快起振、起步音量
     * 与后续段对齐。事件强度 = `min(1, 起始音量 × [START_OVERSHOOT])`，即按起始音量缩放
     * 后再过冲，而不是固定满强度。
     * 0 = 关闭。
     */
    private val accentMs: Int = 0,
    /**
     * 每个事件的控制点数：type 1 必须恰好 4；type 2 / core ≥ 24 可用 4–16。
     * 默认 4，保持既有行为。
     */
    val pointsPerEvent: Int = 4,
    /** true 时输出 HE2.0 JSON（原生多 pattern/16 点通道）；false 输出 HE1.0。 */
    val he2: Boolean = false,
    /**
     * 是否做幅度-频率补偿。音频/自适应扳机通路需要（同一强度在不同 HE 下听感一致）；
     * 游戏大小马达启发式通路按真机标定**不做补偿、直接透传强度**，故传 false。
     */
    private val compensateFrequency: Boolean = true,
) {

    init {
        require(pointsPerEvent in 4..16) { "pointsPerEvent must be 4..16: $pointsPerEvent" }
        require(he2 || pointsPerEvent == 4) { "HE1.0 requires exactly 4 points per event" }
    }

    private val points = pointsPerEvent

    private companion object {
        const val MAX_OFFSET = 60.0

        /**
         * 事件两端控制点的内缩量（ms）：4 个控制点的时间放在 `0, ε, eventMs-ε, eventMs`。
         * 真机实测 ε=1–2ms 时事件起振/衰减基本消失；取 1–4ms 内、且不超过事件时长的 1/4。
         */
        const val EDGE_POINT_MS = 2
        const val BASE_MIN = 20
        const val BASE_MAX = 80

        /** 真机单条效果的事件数上限。 */
        const val MAX_EVENTS = 16

        /**
         * 音频起点过冲系数：起点短事件的目标幅度 = 起始音量 × 本值（上限 1.0）。
         * 用于补偿 LRA 从静止起振时前几十毫秒的幅度不足，让起步音量与后续段对齐。
         */
        const val START_OVERSHOOT = 5.0

        /**
         * 桶内幅度的**峰值保持**混合系数（0..1）。
         *
         * 一个事件的 4 个控制点各覆盖 [eventMs]/3 的时间；若只取桶内均值，落在桶内的
         * 攻击/峰值会被邻近平稳样本拉低，包络发闷。这里取 `max(均值, 峰值×本系数)`，
         * 在保留峰值的同时避免单点噪声把整段抬高。1.0 = 纯峰值，0 = 纯均值。
         */
        const val PEAK_MIX = 0.85f
    }

    private val ampSum = Array(eventsPerChunk) { FloatArray(points) }
    private val ampMax = Array(eventsPerChunk) { FloatArray(points) }
    private val heSum = Array(eventsPerChunk) { DoubleArray(points) }
    private val count = Array(eventsPerChunk) { IntArray(points) }
    private var tMs = 0

    // 音频起点检测：静音（[noteSilence]/[flush]/[resetStream]）后置位，首个有声帧消费。
    private var startPending = true

    // 分块边界跨接状态：上一分块收尾的（幅度, HE）。跨 [reset] 保留，供下一分块的首事件
    // 从该电平淡入，消除 stop()+start() 边界的跳变。仅在整条流真正停止/复位时清除。
    private var seamAmp = 0.0
    private var seamHe = RichTapFrequency.HE_AT_RESONANCE.toDouble()

    // 额外插入的短事件（音频起点过冲）。
    private val pulses = ArrayList<Pulse>()

    /** 一条额外插入的短事件。[timeMs] 为分块内起点，[durationMs] 为时长，[intensity] 为曲线强度。 */
    private class Pulse(val timeMs: Int, val durationMs: Int, val intensity: Double)

    /** 一个完整分块的时长（毫秒）。 */
    val chunkMs: Int get() = eventsPerChunk * eventMs

    /** 效果时长（含首尾），供调用方安排重投递节奏。 */
    val effectMs: Int get() = chunkMs

    fun reset() {
        for (e in 0 until eventsPerChunk) {
            java.util.Arrays.fill(ampSum[e], 0f)
            java.util.Arrays.fill(ampMax[e], 0f)
            java.util.Arrays.fill(heSum[e], 0.0)
            java.util.Arrays.fill(count[e], 0)
        }
        tMs = 0
        pulses.clear()
        // 注意：seamAmp / seamHe 故意保留，让跨接淡入在分块边界连续。
    }

    /**
     * 整条流复位：清空分块缓冲并**重置跨接状态**。[reset] 会保留上一分块的收尾电平供
     * 跨接使用，只有在流真正停止/重连（不再是连续播放）时才应调用本方法，避免下一段音频
     * 从陈旧电平淡入。
     */
    fun resetStream() {
        reset()
        seamAmp = 0.0
        seamHe = RichTapFrequency.HE_AT_RESONANCE.toDouble()
        startPending = true
    }

    /**
     * 通知编码器“音频已回到静音”。下一次有声帧会被当作音频起点，触发过冲短事件。
     * 静音帧不会进入 [addSample]，因此需要由 [HdPcmStreamer] 显式调用。
     */
    fun noteSilence() {
        startPending = true
    }

    /**
     * 指定下一段编码的跨接起点电平（不重置分块缓冲）。用于“已经有一条即时效果在播”
     * 后无缝切到流式分块：首事件从当前正在播放的电平/频率接入，避免从 0 重新爬升。
     */
    fun setSeam(amp01: Float, he: Int) {
        seamAmp = amp01.coerceIn(0f, 1f).toDouble()
        seamHe = he.coerceIn(0, 100).toDouble()
    }

    /**
     * 追加一帧。
     *
     * @param dtMs   距上一帧的毫秒数（≥1）。
     * @param amp01  归一化幅度 0..1。
     * @param he     HE 频率 0..100。
     * @return 当凑满一个完整分块时返回 HE JSON 并自动复位；否则返回 null。
     */
    fun addSample(dtMs: Int, amp01: Float, he: Int): String? {
        val amp = amp01.coerceIn(0f, 1f)
        // 先收走已经写满的上一个分块，再把当前帧计入新分块。这样构建分块不会丢掉
        // 跨边界那一帧的 dt，分块提交节拍与效果时长严格对齐（否则每块末尾会多出一个
        // 帧间隔的空档）。
        var completed: String? = null
        if (tMs >= eventsPerChunk * eventMs) {
            completed = build()
            reset()
        }
        val e = (tMs / eventMs).coerceIn(0, eventsPerChunk - 1)
        if (accentMs > 0) detectStart(amp, tMs)

        val local = tMs - e * eventMs
        val p = (local * points / eventMs).coerceIn(0, points - 1)
        ampSum[e][p] += amp
        if (amp > ampMax[e][p]) ampMax[e][p] = amp
        heSum[e][p] += he.coerceIn(0, 100).toDouble()
        count[e][p]++
        tMs += dtMs.coerceAtLeast(1)
        return completed
    }

    /**
     * 音频起点过冲：每个静音→有声的起点登记一条短事件，强度按起始音量缩放后再乘
     * [START_OVERSHOOT]（上限 1.0）。仅消费一次，后续帧不再重复触发。
     */
    private fun detectStart(amp: Float, timeInChunkMs: Int) {
        if (!startPending || amp <= 0f) return
        startPending = false
        val target = (amp * START_OVERSHOOT).coerceIn(0.0, 1.0)
        pulses.add(Pulse(timeInChunkMs, accentMs, RichTapEngine.amplitudeToCurve(target)))
    }

    /** 立即取出当前（可能不完整）的分块；尾部全空的事件会被裁掉，无任何采样返回 null 并复位。 */
    fun flush(): String? {
        // 冲刷通常发生在静音/停流：下一次有声帧重新算作音频起点。
        startPending = true
        var lastNonEmpty = -1
        for (e in 0 until eventsPerChunk) {
            for (p in 0 until points) {
                if (count[e][p] > 0) { lastNonEmpty = e; break }
            }
        }
        val json = if (lastNonEmpty >= 0) build(lastNonEmpty + 1) else null
        reset()
        return json
    }

    private fun build(eventCount: Int = eventsPerChunk): String {
        val events = ArrayList<RichTapHe.Event>(eventCount)
        // 首事件从上一分块的收尾电平起（[seamAmp]/[seamHe]，[reset] 会保留），跨界连续。
        var lastAmp = seamAmp
        var lastHe = seamHe
        for (e in 0 until eventCount) {
            // 事件级聚合：均值与峰值保持的较大者（[PEAK_MIX]）。
            var ampMeanSum = 0.0
            var ampPeak = 0.0
            var heAll = 0.0
            var cAll = 0
            // 每个桶自己的电平；桶为空时沿用前一个桶，保证曲线连续。
            val bucketAmp = DoubleArray(points)
            val bucketHe = DoubleArray(points)
            var prevBucketAmp = lastAmp
            var prevBucketHe = lastHe
            for (p in 0 until points) {
                val c = count[e][p]
                if (c > 0) {
                    val amp = maxOf(ampSum[e][p].toDouble() / c, ampMax[e][p].toDouble() * PEAK_MIX)
                    val he = heSum[e][p] / c
                    bucketAmp[p] = amp
                    bucketHe[p] = he
                    prevBucketAmp = amp
                    prevBucketHe = he
                    ampMeanSum += ampSum[e][p]
                    ampPeak = maxOf(ampPeak, ampMax[e][p].toDouble() * PEAK_MIX)
                    heAll += heSum[e][p]
                    cAll += c
                } else {
                    bucketAmp[p] = prevBucketAmp
                    bucketHe[p] = prevBucketHe
                }
            }
            val ampE: Double
            val heE: Double
            if (cAll > 0) {
                ampE = maxOf(ampMeanSum / cAll, ampPeak)
                heE = heAll / cAll
            } else {
                // 空事件：沿用上一事件电平，保证曲线连续。
                ampE = lastAmp
                heE = lastHe
            }
            val base = heE.roundToInt().coerceIn(BASE_MIN, BASE_MAX)
            val edge = EDGE_POINT_MS.coerceIn(1, (eventMs / 4).coerceAtLeast(1))

            val times = IntArray(points)
            val pointAmp = DoubleArray(points)
            val pointHe = DoubleArray(points)
            if (points == 4) {
                // type 1 的已验证布局：0, ε, eventMs-ε, eventMs。
                times[0] = 0
                times[1] = edge.coerceAtMost(eventMs / 2)
                times[2] = (eventMs - edge).coerceAtLeast(times[1])
                times[3] = eventMs
                pointAmp[0] = lastAmp
                pointAmp[1] = lastAmp
                pointAmp[2] = ampE
                pointAmp[3] = ampE
                pointHe[0] = lastHe
                pointHe[1] = lastHe
                pointHe[2] = heE
                pointHe[3] = heE
            } else {
                // HE2.0：首尾仍聚到两端，中间按桶均匀铺开，保留事件内包络细节。
                times[0] = 0
                times[1] = edge.coerceAtMost(eventMs / 3)
                times[points - 2] = (eventMs - edge).coerceAtLeast(times[1])
                times[points - 1] = eventMs
                val denom = (points - 3).coerceAtLeast(1)
                for (p in 2 until points - 2) {
                    times[p] = times[1] +
                        ((times[points - 2] - times[1]).toLong() * (p - 1) / denom).toInt()
                }
                for (p in 1 until points) {
                    val minT = (times[p - 1] + 1).coerceAtMost(eventMs)
                    times[p] = times[p].coerceIn(minT, eventMs)
                }
                for (p in 0 until points) {
                    when {
                        p <= 1 -> {
                            pointAmp[p] = lastAmp
                            pointHe[p] = lastHe
                        }
                        p >= points - 2 -> {
                            pointAmp[p] = ampE
                            pointHe[p] = heE
                        }
                        else -> {
                            pointAmp[p] = bucketAmp[p]
                            pointHe[p] = bucketHe[p]
                        }
                    }
                }
            }

            val pts = ArrayList<RichTapHe.CurvePoint>(points)
            for (p in 0 until points) {
                pts.add(edgePoint(times[p], pointAmp[p], pointHe[p], base, eventMs))
            }
            events.add(RichTapHe.Event(e * eventMs, eventMs, base, pts))
            lastAmp = ampE
            lastHe = heE
        }
        // 保存本分块收尾电平，供下一分块跨接（[reset] 会保留）。
        seamAmp = lastAmp
        seamHe = lastHe
        appendPulses(events, eventCount)
        return if (he2) RichTapHe2.patternFromEvents(events) else RichTapHe.pattern(events)
    }

    /** 生成一个控制点：频率偏移相对事件基频 [base]，幅度-频率补偿后再走引擎的次方律逆变换。 */
    private fun edgePoint(
        time: Int,
        amp: Double,
        he: Double,
        base: Int,
        eventMs: Int,
    ): RichTapHe.CurvePoint {
        val offset = (he - base).coerceIn(-MAX_OFFSET, MAX_OFFSET)
        // 幅度-频率补偿：实际驱动频率 = 事件基频 + 曲线偏移，偏离谐振（HE 56）时抬升驱动幅度。
        val effHe = (base + offset).roundToInt().coerceIn(0, 100)
        val target = if (compensateFrequency) {
            RichTapEngine.compensateNormalized(amp, effHe)
        } else {
            amp.coerceIn(0.0, 1.0)
        }
        // 引擎把曲线强度按次方律 (a = c·1.14^(10(c-1))) 转成驱动幅度，这里做逆变换，
        // 使 LRA 的实际位移幅度线性跟随原 PCM 的包络。
        val intensity = RichTapEngine.amplitudeToCurve(target)
        return RichTapHe.CurvePoint(time.coerceIn(0, eventMs), intensity, offset)
    }

    /**
     * 把额外插入的起点过冲短事件追加进效果（受真机事件数上限约束）。
     * 曲线 4 点全为 [Pulse.intensity]（已按 `amplitudeToCurve` 变换）。
     */
    private fun appendPulses(events: ArrayList<RichTapHe.Event>, eventCount: Int) {
        if (pulses.isEmpty()) return
        val maxTime = eventCount * eventMs
        for (pulse in pulses) {
            if (pulse.timeMs < 0 || pulse.timeMs >= maxTime) continue
            if (events.size >= MAX_EVENTS) break
            val dur = pulse.durationMs.coerceAtLeast(1)
            // 控制点同样聚到两端，避免短脉冲被引擎加上成比例的起振/衰减。
            val edge = EDGE_POINT_MS.coerceIn(1, (dur / 4).coerceAtLeast(1))
            val pts = listOf(
                RichTapHe.CurvePoint(0, pulse.intensity, 0.0),
                RichTapHe.CurvePoint(edge, pulse.intensity, 0.0),
                RichTapHe.CurvePoint(dur - edge, pulse.intensity, 0.0),
                RichTapHe.CurvePoint(dur, pulse.intensity, 0.0),
            )
            events.add(RichTapHe.Event(pulse.timeMs, dur, RichTapFrequency.HE_AT_RESONANCE, pts))
        }
        events.sortBy { it.relativeTimeMs }
    }
}
