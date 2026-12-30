package com.zyz4.gkme.haptic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the chunked PCM -> HE 1.0 multi-event encoder. */
class PcmHeEncoderTest {

    private fun countOccurrences(hay: String, needle: String): Int {
        var i = 0
        var n = 0
        while (true) {
            val j = hay.indexOf(needle, i)
            if (j < 0) break
            n++
            i = j + needle.length
        }
        return n
    }

    @Test
    fun emitsOneChunkWith16EventsAnd4PointsEach() {
        val enc = PcmHeEncoder(eventsPerChunk = 16, eventMs = 200)
        var json: String? = null
        // 10ms 帧，3200ms = 320 帧后凑满分块
        for (i in 0 until 400) {
            json = enc.addSample(10, 0.8f, 56) ?: json
        }
        assertNotNull("应产出一个完整分块", json)
        val s = json!!
        assertEquals("16 个事件", 16, countOccurrences(s, "\"Event\":"))
        assertEquals("每事件 4 个控制点", 64, countOccurrences(s, "\"Time\":"))
        assertTrue("基础频率应反映输入", s.contains("\"Frequency\":56"))
        // 事件相对时间覆盖整个分块
        assertTrue(s.contains("\"RelativeTime\":0"))
        assertTrue(s.contains("\"RelativeTime\":3000"))
    }

    @Test
    fun resetsAfterChunk() {
        val enc = PcmHeEncoder(eventsPerChunk = 16, eventMs = 200)
        var emitted = 0
        for (i in 0 until 800) {
            if (enc.addSample(10, 0.5f, 56) != null) emitted++
        }
        assertEquals("两个分块", 2, emitted)
    }

    @Test
    fun alwaysFourPointsEvenWhenSparse() {
        val enc = PcmHeEncoder(eventsPerChunk = 16, eventMs = 200)
        // 只在事件 0 的 0-50ms 桶里放两帧；其余 3 个桶为空也必须补成 4 点。
        enc.addSample(10, 0.6f, 70)
        enc.addSample(10, 0.6f, 70)
        val json = enc.flush()!!
        assertEquals(1, countOccurrences(json, "\"Event\":"))
        assertEquals(4, countOccurrences(json, "\"Time\":"))
    }

    @Test
    fun flushReturnsNullWhenNoSamples() {
        val enc = PcmHeEncoder()
        assertNull(enc.flush())
    }

    @Test
    fun frequencyValuesStayBounded() {
        val enc = PcmHeEncoder(eventsPerChunk = 16, eventMs = 200)
        var json: String? = null
        for (i in 0 until 400) {
            val he = if (i % 2 == 0) 10 else 100
            json = enc.addSample(10, 1f, he) ?: json
        }
        val values = Regex("\"Frequency\":(-?\\d+(?:\\.\\d+)?)").findAll(json!!)
            .map { it.groupValues[1].toDouble() }
            .toList()
        assertTrue("应有频率值", values.isNotEmpty())
        // 基础频率被限制在 20..80，曲线偏移被限制在 ±60。
        for (v in values) assertTrue("频率值应受限: $v", v >= -60.0 - 1e-6 && v <= 80.0 + 1e-6)
    }

    @Test
    fun firstEventPointsClusterAtEdges() {
        val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50)
        enc.addSample(10, 0.6f, 70)
        val json = enc.flush()!!
        val times = Regex("\"Time\":(\\d+)").findAll(json).map { it.groupValues[1].toInt() }.toList()
        // 控制点必须聚到两端：0, ε, eventMs-ε, eventMs（ε=2, eventMs=50）。
        assertEquals(listOf(0, 2, 48, 50), times)
    }

    @Test
    fun chunkSeamStartsFromPreviousChunkTail() {
        // 第一块稳定 0.8，第二块稳定 0.2；第二块首个事件的起点电平应沿用上一块收尾 0.8，
        // 末点回落到当前 0.2，事件间连续、无边界跳变。
        fun secondChunkIntensities(): List<Double> {
            val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50)
            for (i in 0 until 20) enc.addSample(10, 0.8f, 56)
            enc.flush()
            for (i in 0 until 20) enc.addSample(10, 0.2f, 56)
            // values[0]=Parameters.Intensity(100)，values[1..4]=各控制点曲线强度。
            return Regex("\"Intensity\":([0-9.]+)").findAll(enc.flush()!!)
                .map { it.groupValues[1].toDouble() }.toList()
        }
        val vals = secondChunkIntensities()
        val tail08 = RichTapEngine.amplitudeToCurve(0.8)
        val target02 = RichTapEngine.amplitudeToCurve(0.2)
        assertEquals("首点应从上一分块收尾 0.8 起", tail08, vals[1], 0.02)
        assertEquals("第二点应与首点一致（两端聚集）", tail08, vals[2], 0.02)
        assertEquals("末点应回落到当前 0.2", target02, vals[4], 0.02)
        assertTrue("首点应明显高于末点", vals[1] > vals[4] + 0.05)
    }

    @Test
    fun resetStreamClearsSeam() {
        val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50)
        for (i in 0 until 20) enc.addSample(10, 0.8f, 56)
        enc.flush()
        enc.resetStream() // 整条流停止后，跨接状态清零
        for (i in 0 until 20) enc.addSample(10, 0.2f, 56)
        val intensities = Regex("\"Intensity\":([0-9.]+)").findAll(enc.flush()!!)
            .map { it.groupValues[1].toDouble() }.toList()
        // 流复位后起点电平从 0（静音）起（而非陈旧的 0.8），末点回到当前值 0.2。
        assertEquals("流复位后起点应为 0", 0.0, intensities[1], 0.02)
        assertEquals(
            "末点应回到当前值",
            RichTapEngine.amplitudeToCurve(0.2), intensities[4], 0.02,
        )
    }

    /** 取出所有 5ms 起点脉冲事件的曲线强度（跳过 Parameters.Intensity）。 */
    private fun pulseIntensities(json: String): List<Double> =
        json.split("\"Event\":")
            .drop(1)
            .filter { it.contains("\"Duration\":5,") }
            .map { event ->
                Regex("\"Intensity\":([0-9.]+)").findAll(event)
                    .map { it.groupValues[1].toDouble() }
                    .toList()[1]
            }

    @Test
    fun audioStartAddsScaledOvershootPulse() {
        val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50, accentMs = 5)
        enc.addSample(10, 0.1f, 56)
        enc.addSample(10, 0.1f, 56)
        val pulses = pulseIntensities(enc.flush()!!)
        assertEquals("音频起点应插入一条 5ms 脉冲", 1, pulses.size)
        // 强度 = amplitudeToCurve(min(1, 0.1 × 5.0))，随起始音量缩放后再过冲。
        assertEquals(RichTapEngine.amplitudeToCurve(0.5), pulses[0], 1e-6)
        assertTrue(
            "起点脉冲应高于原音量",
            pulses[0] > RichTapEngine.amplitudeToCurve(0.1),
        )
    }

    @Test
    fun overshootPulseCapsAtFullIntensity() {
        val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50, accentMs = 5)
        enc.addSample(10, 0.9f, 56)
        val pulses = pulseIntensities(enc.flush()!!)
        assertEquals("高音量起点仍只插一条", 1, pulses.size)
        assertEquals("过冲后应封顶到满强度", 1.0, pulses[0], 1e-6)
    }

    @Test
    fun midStreamRiseDoesNotAddPulse() {
        val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50, accentMs = 5)
        enc.addSample(10, 0.2f, 56) // 起点：一条脉冲
        enc.addSample(10, 0.9f, 56) // 中途突增：不应再插脉冲
        enc.addSample(10, 0.9f, 56)
        val pulses = pulseIntensities(enc.flush()!!)
        assertEquals("只有音频起点插入脉冲", 1, pulses.size)
    }

    @Test
    fun audioRestartAfterSilenceAddsPulseAgain() {
        val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50, accentMs = 5)
        enc.addSample(10, 0.3f, 56)
        enc.flush()
        enc.noteSilence()
        enc.addSample(10, 0.3f, 56)
        val pulses = pulseIntensities(enc.flush()!!)
        assertEquals("静音后重新开始应再次插入起点脉冲", 1, pulses.size)
    }

    @Test
    fun accentDisabledByDefault() {
        val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50)
        enc.addSample(10, 0.05f, 56)
        enc.addSample(10, 0.9f, 56)
        val json = enc.flush()!!
        assertFalse("默认不插入起点脉冲", json.contains("\"Duration\":5,"))
    }

    @Test
    fun frequencyCompensationRaisesOffResonanceIntensity() {
        fun firstPointIntensity(he: Int): Double {
            val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50)
            for (i in 0 until 30) enc.addSample(10, 0.4f, he)
            // values[0] 是 Parameters.Intensity(=100)；values[1] 是首控制点的曲线强度。
            return Regex("\"Intensity\":([0-9.]+)").findAll(enc.flush()!!)
                .map { it.groupValues[1].toDouble() }.toList()[1]
        }
        val atResonance = firstPointIntensity(RichTapEngine.HE_AT_RESONANCE)
        val offResonance = firstPointIntensity(30)
        assertTrue(
            "偏离谐振应抬升曲线强度: $offResonance > $atResonance",
            offResonance > atResonance,
        )
    }

    @Test
    fun peakWithinBucketIsPreservedAboveMean() {
        val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50)
        // 同一事件、同一控制点桶内先低后高：均值会被拉低，峰值保持应保留攻击瞬态。
        enc.addSample(1, 0.1f, 56)
        enc.addSample(1, 0.9f, 56)
        val intensities = Regex("\"Intensity\":([0-9.]+)").findAll(enc.flush()!!)
            .map { it.groupValues[1].toDouble() }.toList()
        // values[0]=Parameters.Intensity(=100)，values[1..4]=4 个控制点；事件起点电平为首点
        // （此处从静音 0 起），事件聚合电平在末点 values[3]/values[4]。
        val meanCurve = RichTapEngine.amplitudeToCurve(0.5)
        assertTrue(
            "峰值保持应高于桶内均值: ${intensities[4]} > $meanCurve",
            intensities[4] > meanCurve,
        )
    }

    @Test
    fun emitsChunksEveryExactChunkDurationWithoutDroppingBoundaryFrame() {
        val enc = PcmHeEncoder(eventsPerChunk = 2, eventMs = 100)
        val emittedAt = ArrayList<Int>()
        for (i in 1..60) {
            if (enc.addSample(10, 0.5f, 56) != null) emittedAt.add(i)
        }
        // 每块 200ms=20 帧；跨块那一帧必须计入下一块，所以应在第 21、41 帧返回分块。
        assertEquals(listOf(21, 41), emittedAt)
    }

    @Test
    fun compensationCanBeDisabledForGameRumble() {
        val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50, compensateFrequency = false)
        for (i in 0 until 30) enc.addSample(10, 0.4f, 30)
        val intensities = Regex("\"Intensity\":([0-9.]+)").findAll(enc.flush()!!)
            .map { it.groupValues[1].toDouble() }.toList()
        // 不补偿时曲线强度只由目标幅度决定，与偏离谐振的补偿抬升无关。
        assertEquals(RichTapEngine.amplitudeToCurve(0.4), intensities[1], 1e-6)
    }

    @Test
    fun setSeamStartsNextChunkAtGivenLevel() {
        val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50)
        enc.setSeam(0.7f, 56)
        enc.addSample(10, 0.2f, 56)
        val intensities = Regex("\"Intensity\":([0-9.]+)").findAll(enc.flush()!!)
            .map { it.groupValues[1].toDouble() }.toList()
        assertEquals(RichTapEngine.amplitudeToCurve(0.7), intensities[1], 0.02)
        assertEquals(RichTapEngine.amplitudeToCurve(0.2), intensities[4], 0.02)
    }

    @Test
    fun resonancePointIntensityUnchangedByCompensation() {
        // he=56 时补偿增益为 1，曲线强度只由 amplitudeToCurve 决定。
        val enc = PcmHeEncoder(eventsPerChunk = 4, eventMs = 50)
        for (i in 0 until 30) enc.addSample(10, 0.4f, RichTapEngine.HE_AT_RESONANCE)
        val intensities = Regex("\"Intensity\":([0-9.]+)").findAll(enc.flush()!!)
            .map { it.groupValues[1].toDouble() }.toList()
        assertEquals(RichTapEngine.amplitudeToCurve(0.4), intensities[1], 1e-6)
    }
}
