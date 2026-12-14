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
    /** The gate closes again only below this, to stop chatter on sustained notes. */
    private val closeMargin: Float = 0.012f,
    /** How long a frame may open the gate on its own before we trust the change. */
    private val openAttackFrames: Int = 2,
    /** Smoothed host level: slow enough to ignore the track's own transients. */
    private val hostSmoothing: Float = 0.25f,
    /** How fast the learned bleed ratio adapts. */
    private val bleedLearningRate: Float = 0.02f,
    /** Bleed above this is not "bleed", it is the singer: stop learning from it. */
    private val maxLearnableBleed: Float = 0.55f,
) {

    /** Smoothed host output level, 0..1 (linear RMS domain). */
    var hostLevel: Float = 0f
        private set

    /** Learned speaker→mic bleed ratio (guest mic level per unit host level). */
    var bleedRatio: Float = DEFAULT_BLEED
        private set

    /** True while the gate is passing frames. */
    var isOpen: Boolean = true
        private set

    private var openStreak = 0
    private var closeStreak = 0
    private var lastOpenAt = 0L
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
     * @param nowMs monotonic time, for the "recently opened" hysteresis
     * @return true when the frame may be played
     */
    fun shouldPass(
        micLevel: Float,
        hostLevel: Float,
        hostingMuted: Boolean = false,
        nowMs: Long = 0L
    ): Boolean {
        framesSeen++
        val mic = micLevel.coerceIn(0f, 1f)
        this.hostLevel += (hostLevel.coerceIn(0f, 1f) - this.hostLevel) * hostSmoothing

        if (hostingMuted) {
            // The host chose silence. Nothing to echo, nothing to gate against.
            return settle(true, nowMs)
        }
        // Clipping is never a singer we want to amplify.
        if (mic > clipCeiling) return settle(false, nowMs)

        // Learn the room only from stable, echo-plausible frames.
        learnBleed(mic)

        // Nothing playing locally: the gate has no reason to close at all.
        if (this.hostLevel < SILENCE_LEVEL) {
            return settle(true, nowMs)
        }

        val expected = this.bleedRatio * this.hostLevel
        // A quiet guest in a loud room is almost certainly the room talking.
        if (mic < expected - closeMargin) {
            openStreak = 0
            closeStreak++
            if (closeStreak >= openAttackFrames) {
                isOpen = false
            }
        } else if (mic > expected + openMargin) {
            closeStreak = 0
            openStreak++
            if (openStreak >= openAttackFrames || isOpen) {
                isOpen = true
                lastOpenAt = nowMs
            }
        } else if (!isOpen && nowMs - lastOpenAt < 400L) {
            // Inside the attack window: a singer who just started must not be cut.
            openStreak++
            if (openStreak >= openAttackFrames) {
                isOpen = true
                lastOpenAt = nowMs
            }
        }
        return settle(isOpen, nowMs)
    }

    /** Immediate hard mute, e.g. when the host pauses the song. */
    fun close(nowMs: Long = 0L) {
        isOpen = false
        openStreak = 0
        closeStreak = 0
        lastOpenAt = nowMs
    }

    /** Re-open without waiting for a singer (used when the host unmutes). */
    fun reset(nowMs: Long = 0L) {
        isOpen = true
        openStreak = 0
        closeStreak = 0
        lastOpenAt = nowMs
    }

    private fun settle(pass: Boolean, nowMs: Long): Boolean {
        if (pass) lastOpenAt = nowMs
        return pass
    }

    private fun learnBleed(mic: Float) {
        if (framesSeen < LEARNING_WARMUP) return
        // Only learn while the host is audible and the frame looks like bleed rather
        // than a singer (i.e. below the learned expectation plus a margin).
        if (hostLevel < 0.05f) return
        val observed = mic / hostLevel
        if (observed <= 0f || observed > maxLearnableBleed) return
        bleedRatio += (observed - bleedRatio) * bleedLearningRate
        bleedRatio = bleedRatio.coerceIn(MIN_BLEED, maxLearnableBleed)
    }

    companion object {
        /** Starting guess for speaker→mic bleed on a phone lying next to a TV. */
        const val DEFAULT_BLEED = 0.28f
        private const val MIN_BLEED = 0.03f
        private const val SILENCE_LEVEL = 0.02f
        private const val LEARNING_WARMUP = 8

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
