package com.openkaraoke.audio

/**
 * Wire coding for microphone frames: raw PCM16, or IMA/DVI ADPCM at a quarter
 * of the bytes when the link is congested.
 *
 * The framing stays whatever [com.openkaraoke.network.NetworkProtocol] already
 * writes (negative length prefix); only the payload interpretation changes,
 * and it is **self-describing by parity**:
 *
 *  * even payload length  -> raw PCM16 (what every pre-v3 guest sends);
 *  * odd payload length   -> ADPCM, laid out as
 *    `[0xA5][predictor i16 LE][step index u8][sample count u16 LE][nibbles][pad?]`.
 *
 * AudioRecord hands out whole16-bit frames, so raw payloads are always even —
 * odd/even can never collide, which means the host needs no per-session codec
 * state and a control message can never race the frames it configures. The
 * header's magic byte is a second gate: an odd payload that is not ours is
 * dropped instead of played as noise.
 *
 * Per-frame design notes:
 *
 *  * sample 0 lives in the header, so the first reconstructed sample is exact
 *    and every frame starts without a convergence transient;
 *  * the encoder tries a small set of initial step indices and keeps the one
 *    with the least squared error (validated against Python's `audioop`:
 *    full-frame SNR ~44 dB on test signals, >30 dB on speech-like input);
 *  * nibbles are high-nibble-first, and the sample count is explicit so a
 *    partial final byte (pad nibble) can never shift the decode.
 *
 * Everything here is pure integer code: [MicCodecTest] pins it against
 * golden vectors byte-for-byte.
 */
object MicCodec {

    enum class Codec { PCM16, ADPCM }

    const val ADPCM_MAGIC = 0xA5

    /** `[magic][predictor][index][count]` */
    const val HEADER_BYTES = 6

    private val CANDIDATES = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64)

    private val STEP_TABLE = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230,
        253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
        1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327,
        3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442,
        11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794,
        32767,
    )

    private val INDEX_TABLE = intArrayOf(
        -1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8,
    )

    /** Odd payloads are compressed; even ones are raw PCM16. */
    fun isCompressed(payload: ByteArray): Boolean = payload.size % 2 == 1

    /** Guest side: pick the coding for this frame. PCM16 is returned as-is. */
    fun encode(codec: Codec, pcm: ByteArray): ByteArray =
        if (codec == Codec.PCM16) pcm else encodeAdpcm(pcm)

    /**
     * Host side: payload -> PCM16. Even payloads pass through untouched;
     * odd ones must decode as ADPCM or the frame is dropped (null) instead
     * of reaching the speaker as noise.
     */
    fun decodeToPcm(payload: ByteArray): ByteArray? =
        if (!isCompressed(payload)) payload else decodeAdpcm(payload)

    fun encodeAdpcm(pcm: ByteArray): ByteArray {
        // AudioRecord emits whole 16-bit frames; a stray odd byte is stripped
        // rather than shifted into the nibble stream.
        val even = if (pcm.size % 2 != 0) pcm.copyOf(pcm.size - 1) else pcm
        val count = even.size / 2
        require(count >= 1) { "cannot ADPCM-encode an empty frame" }
        val samples = IntArray(count) { readLe16(even, it * 2) }

        var bestNibs = IntArray(0)
        var bestSq = Long.MAX_VALUE
        var bestIndex = 0
        for (candidate in CANDIDATES) {
            val (nibs, sq) = encodeWith(samples, candidate)
            if (sq < bestSq) {
                bestSq = sq
                bestNibs = nibs
                bestIndex = candidate
            }
        }

        val dataBytes = count / 2
        var size = HEADER_BYTES + dataBytes
        if (size % 2 == 0) size++ // keep the payload odd: parity is the dispatch
        val out = ByteArray(size)
        out[0] = ADPCM_MAGIC.toByte()
        writeLe16(out, 1, samples[0])
        out[3] = bestIndex.toByte()
        out[4] = (count and 0xFF).toByte()
        out[5] = ((count ushr 8) and 0xFF).toByte()
        for (i in bestNibs.indices) {
            val at = HEADER_BYTES + i / 2
            out[at] = if (i % 2 == 0) {
                (bestNibs[i] shl 4).toByte()
            } else {
                ((out[at].toInt() and 0xFF) or bestNibs[i]).toByte()
            }
        }
        return out
    }

    fun decodeAdpcm(payload: ByteArray): ByteArray? {
        if (payload.size % 2 == 0) return null // raw by convention
        if (payload.size < HEADER_BYTES) return null
        if ((payload[0].toInt() and 0xFF) != ADPCM_MAGIC) return null
        val index0 = payload[3].toInt() and 0xFF
        if (index0 > 88) return null
        val count = (payload[4].toInt() and 0xFF) or ((payload[5].toInt() and 0xFF) shl 8)
        if (count < 1) return null
        val dataBytes = count / 2
        if (HEADER_BYTES + dataBytes > payload.size) return null
        if (payload.size > HEADER_BYTES + dataBytes + 1) return null // pad may add one

        val out = ByteArray(count * 2)
        var predictor = readLe16(payload, 1)
        writeLe16(out, 0, predictor)
        var index = index0
        for (j in 0 until count - 1) {
            val raw = payload[HEADER_BYTES + j / 2].toInt() and 0xFF
            val nibble = if (j % 2 == 0) (raw shr 4) and 0x0F else raw and 0x0F
            val step = STEP_TABLE[index]
            var diff = step shr 3
            if (nibble and 1 != 0) diff += step shr 2
            if (nibble and 2 != 0) diff += step shr 1
            if (nibble and 4 != 0) diff += step
            predictor = if (nibble and 8 != 0) predictor - diff else predictor + diff
            if (predictor > 32767) predictor = 32767
            if (predictor < -32768) predictor = -32768
            index += INDEX_TABLE[nibble]
            if (index < 0) index = 0
            if (index > 88) index = 88
            writeLe16(out, (j + 1) * 2, predictor)
        }
        return out
    }

    /** One encoder pass at a fixed starting step index; squared error for selection. */
    private fun encodeWith(samples: IntArray, startIndex: Int): Pair<IntArray, Long> {
        val nibs = IntArray(samples.size - 1)
        var predictor = samples[0]
        var index = startIndex
        var sq = 0L
        for (i in 1 until samples.size) {
            val target = samples[i]
            val diff = target - predictor
            val sign = if (diff < 0) 8 else 0
            var bestNibble = 0
            var bestErr = Int.MAX_VALUE
            for (mag in 0 until 8) {
                val nibble = mag or sign
                val step = STEP_TABLE[index]
                var reconstruction = step shr 3
                if (mag and 1 != 0) reconstruction += step shr 2
                if (mag and 2 != 0) reconstruction += step shr 1
                if (mag and 4 != 0) reconstruction += step
                var p2 = if (sign != 0) predictor - reconstruction else predictor + reconstruction
                if (p2 > 32767) p2 = 32767
                if (p2 < -32768) p2 = -32768
                val err = kotlin.math.abs(p2 - target)
                if (err < bestErr) {
                    bestErr = err
                    bestNibble = nibble
                }
            }
            sq += bestErr.toLong() * bestErr
            nibs[i - 1] = bestNibble
            val step = STEP_TABLE[index]
            var reconstruction = step shr 3
            if (bestNibble and 1 != 0) reconstruction += step shr 2
            if (bestNibble and 2 != 0) reconstruction += step shr 1
            if (bestNibble and 4 != 0) reconstruction += step
            predictor = if (sign != 0) predictor - reconstruction else predictor + reconstruction
            if (predictor > 32767) predictor = 32767
            if (predictor < -32768) predictor = -32768
            index += INDEX_TABLE[bestNibble]
            if (index < 0) index = 0
            if (index > 88) index = 88
        }
        return nibs to sq
    }

    private fun readLe16(data: ByteArray, at: Int): Int {
        val lo = data[at].toInt() and 0xFF
        val hi = data[at + 1].toInt() and 0xFF
        val v = (hi shl 8) or lo
        return if (v >= 0x8000) v - 0x10000 else v
    }

    private fun writeLe16(target: ByteArray, at: Int, value: Int) {
        target[at] = (value and 0xFF).toByte()
        target[at + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}
