package com.openkaraoke.audio

import kotlin.math.roundToInt

/**
 * Guest-side microphone volume — the boost slider on the singing phone.
 *
 * AudioRecord exposes no gain control on any Android version, so the boost is
 * applied here: PCM16 little-endian frames are scaled and clamped to the signed
 * 16-bit range before [MicCodec.encode] sees them. The echo/noise gate runs on
 * the raw frame upstream, so gating behaviour is identical at every setting —
 * only the volume that reaches the room changes.
 */
object MicGain {
    /** Quietest setting: half volume (tames a mic that overloads the room). */
    const val MIN_GAIN = 0.5f

    /** Loudest setting: 4× (+12 dB) — beyond this, clipping outweighs clarity. */
    const val MAX_GAIN = 4.0f

    /** Unity: the frame passes through untouched (the default path allocates nothing). */
    const val DEFAULT_GAIN = 1f

    /** Reused between frames so the audio path allocates nothing per frame. */
    private var scratch = ByteArray(0)

    /**
     * Returns [src] scaled by [gain], coerced into [MIN_GAIN]..[MAX_GAIN].
     *
     * At unity the input array itself is returned — no copy, no allocation.
     * Otherwise the result lands in the reused scratch buffer: safe because the
     * audio path consumes it synchronously ([NetworkProtocol.encodeAudioFrame]
     * copies into a fresh frame before anything is queued for the wire).
     */
    fun boost(src: ByteArray, gain: Float): ByteArray {
        val g = gain.coerceIn(MIN_GAIN, MAX_GAIN)
        if (g == DEFAULT_GAIN) return src
        if (scratch.size != src.size) scratch = ByteArray(src.size)
        val out = scratch
        val frames = src.size / 2
        var i = 0
        while (i < frames) {
            val raw = (src[i * 2].toInt() and 0xFF) or (src[i * 2 + 1].toInt() shl 8)
            val scaled = (raw.toShort().toInt() * g).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = (scaled and 0xFF).toByte()
            out[i * 2 + 1] = ((scaled shr 8) and 0xFF).toByte()
            i++
        }
        // AudioRecord emits whole 16-bit frames; a stray odd byte passes as-is.
        if (frames * 2 < src.size) out[frames * 2] = src[frames * 2]
        return out
    }
}
