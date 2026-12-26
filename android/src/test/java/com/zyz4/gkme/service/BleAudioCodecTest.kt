package com.zyz4.gkme.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class BleAudioCodecTest {
    // 440 Hz speaker + 150/250 Hz voice coils, encoded by the Windows
    // BleAudioCodec (249-byte compact frame, 320 speaker samples / 40 ms).
    private val encoded = java.util.Base64.getDecoder().decode(
        "AAAAcHd3d/SsqhBSQzMBuc27qxhTNTICqc27qxliQzMCqM27uwhSNDQCmMzLqwkyRTMTmMy8u4kyRjITmNu8u4kxNjQTkNq8rIkhUzQSkcrMupkgRDQigMnMq5ogREMjgbq+rJoQUyQjgrm+y5oYQzUyAbnNu6sYNDYjAqnNu6sZUzQ0Eanry6oIMkUjEqjMy6sJMjZDApDbvKoKMTYkEpDLvQAAAHd3d/jvGDIkgcrLijA1I5jcuglSMxK5vqsQRCSBysuKMDUjmNyrCVIAAAB3d/+fZ6C7ODWorSg0sK0oJaC8IDSwrSgloLw4NLCtKCWgvDg0sK0o"
    )

    @Test
    fun decodesCompactFrameLayout() {
        val pcm = BleAudioCodec.decodeFrame(encoded, 320)
        assertNotNull(pcm)
        pcm!!
        assertEquals(320 * 8, pcm.size)

        var speakerEnergy = 0.0
        var leftEnergy = 0.0
        var rightEnergy = 0.0
        for (s in 0 until 320) {
            val base = s * 8
            val sp = pcm.readShortLe(base + 2)
            val left = pcm.readShortLe(base + 4)
            val right = pcm.readShortLe(base + 6)
            assertEquals(0, pcm.readShortLe(base))
            speakerEnergy += sp.toDouble() * sp
            leftEnergy += left.toDouble() * left
            rightEnergy += right.toDouble() * right
        }
        val speakerRms = sqrt(speakerEnergy / 320)
        assertTrue("speaker rms=$speakerRms", abs(speakerRms - 8463.0) < 250.0)
        assertTrue(sqrt(leftEnergy / 320) > 1000.0)
        assertTrue(sqrt(rightEnergy / 320) > 1000.0)
    }

    @Test
    fun rejectsMalformedPayload() {
        assertNull(BleAudioCodec.decodeFrame(ByteArray(10), 320))
        assertNull(BleAudioCodec.decodeFrame(encoded, 0))
        assertNull(BleAudioCodec.decodeFrame(encoded, 321))
    }

    private fun ByteArray.readShortLe(offset: Int): Int =
        ((this[offset].toInt() and 0xFF) or (this[offset + 1].toInt() shl 8)).toShort().toInt()
}
