package com.openkaraoke.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class MicGainTest {

    private fun le(vararg samples: Int): ByteArray = ByteArray(samples.size * 2) { i ->
        val s = samples[i / 2]
        if (i % 2 == 0) (s and 0xFF).toByte() else ((s shr 8) and 0xFF).toByte()
    }

    private fun readLe(bytes: ByteArray, index: Int): Int {
        val at = index * 2
        return ((bytes[at + 1].toInt() shl 8) or (bytes[at].toInt() and 0xFF)).toShort().toInt()
    }

    @Test
    fun `unity gain returns the input untouched`() {
        val frame = le(1000, -1000, 32767, -32768)
        assertSame(frame, MicGain.boost(frame, MicGain.DEFAULT_GAIN))
    }

    @Test
    fun `boost scales every sample`() {
        val out = MicGain.boost(le(1000, -1000, 0), 2f)
        assertEquals(2000, readLe(out, 0))
        assertEquals(-2000, readLe(out, 1))
        assertEquals(0, readLe(out, 2))
    }

    @Test
    fun `boost clamps to the pcm range instead of wrapping`() {
        val out = MicGain.boost(le(20000, -20000), MicGain.MAX_GAIN)
        assertEquals(32767, readLe(out, 0))
        assertEquals(-32768, readLe(out, 1))
    }

    @Test
    fun `out-of-range gains are coerced into the supported band`() {
        val src = le(1000, -2000)
        // The result buffer is reused between calls, so snapshot before comparing.
        val expectedMax = MicGain.boost(src, MicGain.MAX_GAIN).copyOf()
        assertArrayEquals(expectedMax, MicGain.boost(src, 99f))
        val expectedMin = MicGain.boost(src, MicGain.MIN_GAIN).copyOf()
        assertArrayEquals(expectedMin, MicGain.boost(src, 0f))
    }

    @Test
    fun `an odd trailing byte survives unchanged`() {
        val src = le(500) + byteArrayOf(0x7F.toByte())
        val out = MicGain.boost(src, 2f)
        assertEquals(src.size, out.size)
        assertEquals(0x7F, out[2].toInt() and 0xFF)
        assertEquals(1000, readLe(out, 0))
    }
}
