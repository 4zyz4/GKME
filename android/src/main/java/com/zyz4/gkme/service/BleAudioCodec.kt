package com.zyz4.gkme.service

/**
 * Decoder for the BLE compact AudioFrame profile (`AudioFrame.codec = 1`).
 *
 * Payload layout for one 40 ms frame (speakerSamples = 320 at 8 kHz):
 *  - channel 1 (controller/speaker): IMA-ADPCM block, 1 channel @ 8 kHz
 *  - channel 2 (left voice coil):    IMA-ADPCM block, 1 channel @ 2 kHz
 *  - channel 3 (right voice coil):   IMA-ADPCM block, 1 channel @ 2 kHz
 *
 * Each block starts with [int16 LE predictor][uint8 step index], followed by
 * 4-bit IMA-ADPCM nibbles (low nibble first). The decoder expands the coils
 * 4x with linear interpolation so the existing 4-channel 8 kHz audio pipeline
 * can consume the result unchanged.
 */
object BleAudioCodec {
    const val CODEC_BLE_ADPCM = 1

    private val STEP_TABLE = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31,
        34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143,
        157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544,
        598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707,
        1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871,
        5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635,
        13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
    )

    private val INDEX_TABLE = intArrayOf(
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8,
    )

    /**
     * Decodes one compact BLE AudioFrame into interleaved 4-channel S16LE PCM
     * at [speakerSamples] frames / 8 kHz. Returns null when the payload is
     * malformed.
     */
    fun decodeFrame(payload: ByteArray, speakerSamples: Int): ByteArray? {
        if (speakerSamples <= 0 || speakerSamples % 4 != 0) return null
        val coilSamples = speakerSamples / 4
        val speaker = ShortArray(speakerSamples)
        val left = ShortArray(coilSamples)
        val right = ShortArray(coilSamples)
        var pos = decodeBlock(payload, 0, speaker)
        if (pos < 0) return null
        pos = decodeBlock(payload, pos, left)
        if (pos < 0) return null
        pos = decodeBlock(payload, pos, right)
        if (pos < 0 || pos != payload.size) return null

        val out = ByteArray(speakerSamples * 8)
        for (s in 0 until speakerSamples) {
            val j = s / 4
            val off = s and 3
            val l0 = left[j].toInt()
            val l1 = if (j + 1 < coilSamples) left[j + 1].toInt() else l0
            val r0 = right[j].toInt()
            val r1 = if (j + 1 < coilSamples) right[j + 1].toInt() else r0
            val lv = l0 + (l1 - l0) * off / 4
            val rv = r0 + (r1 - r0) * off / 4
            val sp = speaker[s].toInt()
            val base = s * 8
            // ch0 stays zero (unused); ch1 speaker, ch2 left coil, ch3 right coil.
            out[base + 2] = (sp and 0xFF).toByte()
            out[base + 3] = ((sp shr 8) and 0xFF).toByte()
            out[base + 4] = (lv and 0xFF).toByte()
            out[base + 5] = ((lv shr 8) and 0xFF).toByte()
            out[base + 6] = (rv and 0xFF).toByte()
            out[base + 7] = ((rv shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun decodeBlock(payload: ByteArray, start: Int, out: ShortArray): Int {
        if (start < 0 || start + 3 > payload.size) return -1
        var predictor = ((payload[start].toInt() and 0xFF) or
            (payload[start + 1].toInt() shl 8)).toShort().toInt()
        var index = payload[start + 2].toInt() and 0xFF
        if (index > 88) index = 88
        val dataBytes = (out.size + 1) / 2
        val dataStart = start + 3
        if (dataStart + dataBytes > payload.size) return -1
        for (i in out.indices) {
            val b = payload[dataStart + i / 2].toInt() and 0xFF
            val code = if ((i and 1) == 0) b and 0x0F else (b ushr 4) and 0x0F
            val step = STEP_TABLE[index]
            var diff = step shr 3
            if ((code and 1) != 0) diff += step shr 2
            if ((code and 2) != 0) diff += step shr 1
            if ((code and 4) != 0) diff += step
            if ((code and 8) != 0) predictor -= diff else predictor += diff
            if (predictor > 32767) predictor = 32767
            else if (predictor < -32768) predictor = -32768
            index += INDEX_TABLE[code]
            if (index < 0) index = 0
            else if (index > 88) index = 88
            out[i] = predictor.toShort()
        }
        return dataStart + dataBytes
    }
}
