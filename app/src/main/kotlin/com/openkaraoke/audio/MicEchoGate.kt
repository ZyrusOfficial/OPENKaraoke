package com.openkaraoke.audio

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Decides whether a frame of mic audio should reach the host's speaker.
 *
 * Why this exists
 * ---------------
 * A guest phone has no idea that the host is playing a backing track into the same
 * room. Its own acoustic echo canceller only subtracts *its own* output, which is
 * silence, so hardware AEC cannot help: the echo reference lives in another device.
 * The device that *does* know what is playing is the host, and it also knows how loud
 * it is playing. So the gate lives here, on the host, and it works from the only thing
 * it can measure: how loud it is being.
 *
 * The model
 * ---------
 * With everything muted the room has a noise floor. Unmute the host speaker and the
 * guest mic picks up a roughly fixed fraction of what the host emits — "bleed". That
 * ratio is learned continuously from frames that arrive while the host is audible, but
 * only while the level is *stable* (voice is not stable; loudspeaker bleed is). Then:
 *
 *   expected = bleed * hostLevel
 *   gate opens when incoming > expected + margin, or when the host is silent
 *           (nothing to echo, so any voice is real)
 *
 * with hysteresis so a singer's sustained note does not chatter the gate, and a
 * hard mute while the host is loud and nothing is rising above the expected bleed.
 *
 * Everything here is pure arithmetic on purpose: it is the part of the audio path that
 * must be provably right, and it is covered by [MicEchoGateTest].
 */
class MicEchoGate(
    /** Additional level (linear, 0..1) a frame must exceed its expectation by. */
    private val openMargin: Float = 0.045f,
    /** Smoothed host level: slow enough to ignore the track's own transients. */
    private val hostSmoothing: Float = 0.25f,
    /** How fast the learned bleed ratio adapts. */
    private val bleedLearningRate: Float = 0.02f,
    /** Bleed above this is not "bleed", it is the singer: stop learning from it. */
    private val maxLearnableBleed: Float = 0.55f,
    /** Frames below the expectation needed to close, so a held note does not chatter. */
    private val closeAfterFrames: Int = 2,
) {

    /** Smoothed host output level, 0..1 (linear RMS domain). */
    var hostLevel: Float = 0f
        private set

    /** Learned speaker→mic bleed ratio (guest mic level per unit host level). */
    var bleedRatio: Float = DEFAULT_BLEED
        private set

    /** True while the gate is passing frames. Starts closed: prove you are a singer. */
    var isOpen: Boolean = false
        private set

    /** Consecutive frames that did not clear the expected bleed. */
    @Volatile
    private var quietRun = 0
    /** Consecutive frames the gate has been open. */
    @Volatile
    private var openFrames = 0
    /** Recent frame levels, for [isStable]. */
    private val levelRing = ArrayDeque<Float>(LEVEL_RING)
    @Volatile
    private var lastOpenAt = 0L
    @Volatile
    private var framesSeen = 0

    /** Absolute safety: above this the gate stays shut no matter what (clipping). */
    private val clipCeiling = 0.98f

    /**
     * Feed one frame.
     *
     * @param micLevel level of the frame about to be played (0..1)
     * @param hostLevel current host output level (0..1); 0 when the host is silent,
     *   which trivially opens the gate
     * @param hostingMuted true when the host has muted its own mic playback
     * @param nowMs monotonic time (kept for diagnostics/logging by callers)
     * @return true when the frame may be played
     *
     * Frames are consumed by one audio thread, so the mutable state needs no lock; the
     * counters are volatile only so diagnostics can read them from elsewhere.
     */
    @Synchronized
    fun shouldPass(
        micLevel: Float,
        hostLevel: Float,
        hostingMuted: Boolean = false,
        nowMs: Long = 0L
    ): Boolean {
        framesSeen++
        val mic = micLevel.coerceIn(0f, 1f)
        this.hostLevel += (hostLevel.coerceIn(0f, 1f) - this.hostLevel) * hostSmoothing

        if (hostingMuted) return settle(true, nowMs)

        // Clipping is never a singer we want to amplify.
        if (mic > clipCeiling) return settle(false, nowMs)

        // Nothing playing locally *right now*: there is nothing to echo, so anything the
        // microphone hears is a person. The check uses the instantaneous level, not the
        // smoothed one, so the gate opens the moment a song ends instead of waiting for
        // the estimate to decay.
        if (hostLevel.coerceIn(0f, 1f) < SILENCE_LEVEL || this.hostLevel < SILENCE_LEVEL) {
            return settle(true, nowMs)
        }

        if (levelRing.size == LEVEL_RING) levelRing.removeFirst()
        levelRing.addLast(mic)

        val expected = this.bleedRatio * this.hostLevel
        learnBleed(mic, expected)

        if (mic > expected + openMargin) {
            // A singer came in over the music: open immediately. Onsets matter more than
            // smoothing — a clipped first syllable is exactly what singers notice.
            isOpen = true
            quietRun = 0
            openFrames++
            return settle(true, nowMs)
        }

        // Anything that does not clear the expected bleed is the room talking. Counting
        // *consecutive* non-singer frames rather than comparing to a band matters: a gate
        // that only closes "clearly below" can latch open forever when the room sits just
        // inside the band, which is exactly how the first version behaved while the host
        // level estimate was still ramping up.
        quietRun++
        openFrames = 0
        if (quietRun >= closeAfterFrames) {
            isOpen = false
        }
        return settle(isOpen && quietRun == 0, nowMs)
    }

    /** Immediate hard mute, e.g. when the host pauses the song. */
    fun close(nowMs: Long = 0L) {
        isOpen = false
        quietRun = 0
        openFrames = 0
        lastOpenAt = nowMs
    }

    /** Re-open without waiting for a singer (used when the host unmutes). */
    fun reset(nowMs: Long = 0L) {
        isOpen = true
        quietRun = 0
        lastOpenAt = nowMs
    }

    private fun settle(pass: Boolean, nowMs: Long): Boolean {
        if (pass) lastOpenAt = nowMs
        return pass
    }

    /**
     * Updates the room's bleed estimate.
     *
     * Two rules, and the second one matters: a **constant** level for a long time is not a
     * singer, it is the speaker. Without it, a sustained note taught the gate that singing
     * was "bleed", the expectation crept up to the singer's level, and the gate closed on
     * the person mid-note. Learning from singer-classified frames is therefore slow and
     * only allowed when the incoming level has been flat for a while.
     */
    private fun learnBleed(mic: Float, expected: Float) {
        if (framesSeen < LEARNING_WARMUP) return
        if (hostLevel < 0.05f) return
        val observed = mic / hostLevel
        if (observed <= 0f || observed > maxLearnableBleed) return

        val singerLike = mic > expected + openMargin
        val rate = if (!singerLike) {
            bleedLearningRate
        } else if (openFrames > STABLE_FRAMES && isStable()) {
            bleedLearningRate * 0.1f
        } else {
            return
        }
        bleedRatio += (observed - bleedRatio) * rate
        bleedRatio = bleedRatio.coerceIn(MIN_BLEED, maxLearnableBleed)
    }

    /** True when the last few frames were flat — the signature of speaker bleed. */
    private fun isStable(): Boolean {
        if (levelRing.size < LEVEL_RING) return false
        val min = levelRing.min()
        val max = levelRing.max()
        val mean = levelRing.average().toFloat()
        return max - min <= mean * 0.18f
    }

    companion object {
        /** Starting guess for speaker→mic bleed on a phone lying next to a TV. */
        const val DEFAULT_BLEED = 0.28f
        private const val MIN_BLEED = 0.03f
        private const val SILENCE_LEVEL = 0.02f
        private const val LEARNING_WARMUP = 8
        private const val LEVEL_RING = 8
        /** Frames a level must stay flat before we believe it is the speaker, not a voice. */
        private const val STABLE_FRAMES = 40

        /** Linear RMS of 16-bit mono PCM, 0..1. */
        fun rms(pcm: ByteArray, length: Int = pcm.size): Float {
            if (length < 2) return 0f
            var sumSquares = 0.0
            var count = 0
            var i = 0
            while (i + 1 < length) {
                val low = pcm[i].toInt() and 0xFF
                val high = pcm[i + 1].toInt()
                val sample = (high shl 8) or low
                val normalized = sample / 32768.0
                sumSquares += normalized * normalized
                count++
                i += 2
            }
            if (count == 0) return 0f
            return sqrt(sumSquares / count).toFloat()
        }

        /** Cheap dB helper for logging/metrics. */
        fun db(level: Float): Float = 20f * kotlin.math.log10(abs(level).coerceAtLeast(1e-6f))
    }
}
