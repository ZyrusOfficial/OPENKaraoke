package com.openkaraoke.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

/**
 * Pins the ADPCM wire coding against golden vectors produced by a reference
 * implementation that was itself validated sample-for-sample against Python's
 * `audioop` IMA codec. The tables, the nibble order, the header layout and
 * the start-index search all change these bytes — any drift fails here long
 * before two phones disagree at a party.
 */
class MicCodecTest {

    // 64 samples of a two-tone test signal; the golden payload below is what
    // the reference encoder produced for it (start index 48, SNR 53 dB).
    private val goldenInput = intArrayOf(
        0, 431, 862, 1292, 1719, 2143, 2563, 2979, 3389, 3792, 4190, 4579, 4960, 5333,
        5696, 6049, 6391, 6722, 7041, 7348, 7642, 7923, 8190, 8444, 8683, 8908, 9118,
        9313, 9493, 9657, 9806, 9940, 10058, 10160, 10247, 10319, 10375, 10416, 10442,
        10454, 10451, 10434, 10402, 10358, 10300, 10229, 10146, 10051, 9944, 9827, 9699,
        9561, 9414, 9257, 9093, 8920, 8741, 8554, 8362, 8164, 7962, 7755, 7544, 7330,
    )

    private val goldenPayloadHex =
        "a5000030400022233343334333433343234223323323222211088abcccccbcbccbbccbbcbbc000"

    private fun toPcm(samples: IntArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i]
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun fromPcm(bytes: ByteArray): IntArray {
        val out = IntArray(bytes.size / 2)
        for (i in out.indices) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt() and 0xFF
            val v = (hi shl 8) or lo
            out[i] = if (v >= 0x8000) v - 0x10000 else v
        }
        return out
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun sineFrame(samples: Int, amplitude: Int): IntArray =
        IntArray(samples) { i ->
            (amplitude * sin(2.0 * Math.PI * 440 * i / 48_000)).toInt()
        }

    private fun snrDb(original: IntArray, decoded: IntArray): Double {
        var signal = 0.0
        var noise = 0.0
        for (i in original.indices) {
            signal += original[i].toDouble() * original[i]
            val e = (decoded[i] - original[i]).toDouble()
            noise += e * e
        }
        if (noise == 0.0) return 99.0
        return 10 * kotlin.math.log10(signal / noise)
    }

    @Test
    fun goldenFrameEncodesByteForByte() {
        val encoded = MicCodec.encodeAdpcm(toPcm(goldenInput))
        val expected = hexToBytes(goldenPayloadHex)
        assertArrayEquals(
            "encoder drifted from the reference implementation",
            expected,
            encoded,
        )
        assertTrue("payload must be odd (parity is the wire dispatch)", encoded.size % 2 == 1)
        assertEquals(MicCodec.ADPCM_MAGIC, encoded[0].toInt() and 0xFF)
    }

    @Test
    fun goldenFrameDecodesToTheOriginalSamples() {
        val decoded = MicCodec.decodeAdpcm(hexToBytes(goldenPayloadHex))
        assertNotNull("golden payload must decode", decoded)
        val samples = fromPcm(decoded!!)
        assertEquals(goldenInput.size, samples.size)
        assertEquals("sample 0 lives in the header and must be exact", goldenInput[0], samples[0])
        for (i in goldenInput.indices) {
            assertTrue(
                "sample $i drifted: ${samples[i]} vs ${goldenInput[i]}",
                abs(samples[i] - goldenInput[i]) <= 64,
            )
        }
    }

    @Test
    fun fullFrameIsOddQuarterSizedAndHighSnr() {
        val input = sineFrame(1024, 12_000)
        val encoded = MicCodec.encodeAdpcm(toPcm(input))
        assertEquals("1024 samples -> 7-byte header + 512 data bytes", 519, encoded.size)
        assertTrue(encoded.size % 2 == 1)
        assertTrue(
            "ADPCM must be at least 3.5x smaller than PCM16 " +
                "(${encoded.size} vs ${input.size * 2})",
            input.size * 2 >= encoded.size * 7 / 2,
        )
        val decoded = fromPcm(MicCodec.decodeAdpcm(encoded)!!)
        assertEquals(input.size, decoded.size)
        val snr = snrDb(input, decoded)
        assertTrue("SNR too low: $snr dB", snr >= 30.0)
    }

    @Test
    fun silenceRoundTripsExactly() {
        val input = IntArray(1024)
        val decoded = MicCodec.decodeAdpcm(MicCodec.encodeAdpcm(toPcm(input)))!!
        assertArrayEquals(toPcm(input), decoded)
    }

    @Test
    fun dispatchIsParityBased() {
        val raw = ByteArray(2048) { it.toByte() }
        val routed = MicCodec.decodeToPcm(raw)
        assertTrue("even payloads are raw PCM16", routed === raw)

        val compressed = MicCodec.encodeAdpcm(toPcm(goldenInput))
        val decoded = MicCodec.decodeToPcm(compressed)
        assertNotNull("odd payloads decode as ADPCM", decoded)
        assertEquals(goldenInput.size * 2, decoded!!.size)

        // An odd payload that is not ours must be dropped, not played.
        val impostor = ByteArray(39) { 0x11 }
        assertNull(MicCodec.decodeToPcm(impostor))
    }

    @Test
    fun oddCaptureByteIsSanitizedOnEncode() {
        // Defensive: AudioRecord should never emit an odd byte count, but if
        // it does, the encoder trims it instead of shifting the nibble stream.
        val pcm = ByteArray(101) { 0x34 }
        val encoded = MicCodec.encodeAdpcm(pcm)
        assertTrue(encoded.size % 2 == 1)
        val decoded = MicCodec.decodeAdpcm(encoded)
        assertNotNull(decoded)
        assertEquals(100, decoded!!.size)
    }

    @Test
    fun malformedCompressedFramesAreDropped() {
        // Correct magic but a sample count larger than the payload carries.
        val truncated = hexToBytes(goldenPayloadHex).copyOf(9)
        assertNull(MicCodec.decodeAdpcm(truncated))

        // Odd length, wrong magic.
        val wrongMagic = hexToBytes(goldenPayloadHex).clone()
        wrongMagic[0] = 0x00
        assertNull(MicCodec.decodeAdpcm(wrongMagic))

        // Even length is not compressed at all.
        assertNull(MicCodec.decodeAdpcm(ByteArray(64)))

        // Below the header.
        assertNull(MicCodec.decodeAdpcm(byteArrayOf(MicCodec.ADPCM_MAGIC.toByte(), 0, 0)))
    }

    @Test
    fun pcm16EncodeIsAPassthrough() {
        val pcm = ByteArray(2048) { it.toByte() }
        assertTrue(MicCodec.encode(MicCodec.Codec.PCM16, pcm) === pcm)
        val adpcm = MicCodec.encode(MicCodec.Codec.ADPCM, pcm)
        assertFalse(adpcm === pcm)
        assertEquals(519, adpcm.size)
    }

    @Test
    fun partialFramesEncodeAndDecodeAtExactLength() {
        for (count in intArrayOf(66, 65, 63, 2)) {
            val input = IntArray(count) { i -> (i * 137 - 4000) }
            val encoded = MicCodec.encodeAdpcm(toPcm(input))
            assertTrue("count=$count payload must be odd", encoded.size % 2 == 1)
            val decoded = MicCodec.decodeAdpcm(encoded)
            assertNotNull("count=$count must decode", decoded)
            assertEquals("count=$count length", count * 2, decoded!!.size)
            assertEquals(input[0], fromPcm(decoded)[0])
        }
    }
}
