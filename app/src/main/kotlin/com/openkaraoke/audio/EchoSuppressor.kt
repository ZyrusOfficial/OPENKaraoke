package com.openkaraoke.audio

/**
 * Software leakage suppressor for the guest phone's microphone.
 *
 * Hardware AEC cannot help in this app (the echo comes from the *host's* speaker), and
 * on many cheap phones `AcousticEchoCanceler` is not even exposed. What a guest phone
 * *can* do locally is notice that the microphone is hearing a steady bed of sound and
 * stop transmitting it: the backing track is loud, continuous and predictable, while a
 * singer keeps changing level.
 *
 * This is deliberately not an adaptive filter (that needs the reference signal we do
 * not have). It is an adaptive *noise floor*:
 *
 *  * track a running median of recent frame levels (robust against the singer's peaks),
 *  * keep a floor of that median plus a margin,
 *  * open instantly on a frame that clears the floor, close slowly so word endings and
 *    breaths are not chopped.
 *
 * The effect on a speaker-bleed-only room is that the guest's "live" indicator goes
 * quiet and nothing is sent; the moment the guest sings above the bed the audio passes.
 * Pure value logic so [EchoSuppressorTest] can drive it.
 */
class EchoSuppressor(
    /** How much louder than the noise floor a frame must be to count as voice. */
    private val openOverFloor: Float = 2.2f,
    /** Extra absolute headroom so a "floor" near zero does not open on a whisper. */
    private val openAbsolute: Float = 0.01f,
    /** Release is slow: keep passing briefly after the last voice frame. */
    private val releaseFrames: Int = 6,
    private val windowSize: Int = 33,
    /** How strongly the floor follows the median (0 = frozen, 1 = instant). */
    private val floorRate: Float = 0.15f,
) {

    private val window = FloatArray(windowSize)
    private var windowCount = 0
    private var windowIndex = 0
    private val scratch = FloatArray(windowSize)

    /** Current estimated bed level (speaker bleed + room tone). */
    var noiseFloor: Float = 0f
        private set

    /** True while voice is being transmitted. */
    var isOpen: Boolean = false
        private set

    private var holdCounter = 0

    /**
     * @param level linear RMS of the frame (0..1)
     * @return true when this frame should be sent to the host
     */
    fun shouldTransmit(level: Float): Boolean {
        val frame = level.coerceIn(0f, 1f)
        push(frame)

        // Wait for a full window before deciding: the first frames define the room.
        if (windowCount < windowSize) {
            noiseFloor = median() * 0.8f
            isOpen = false
            return false
        }

        val median = median()
        val target = median * 0.9f
        noiseFloor += (target - noiseFloor) * floorRate

        val openThreshold = noiseFloor * openOverFloor + openAbsolute
        if (frame >= openThreshold) {
            isOpen = true
            holdCounter = releaseFrames
            return true
        }
        if (isOpen && holdCounter > 0) {
            holdCounter--
            return true
        }
        isOpen = false
        return false
    }

    /** Forget the room (e.g. the guest changed rooms or restarted the mic). */
    fun reset() {
        windowCount = 0
        windowIndex = 0
        noiseFloor = 0f
        isOpen = false
        holdCounter = 0
    }

    private fun push(value: Float) {
        window[windowIndex] = value
        windowIndex = (windowIndex + 1) % windowSize
        if (windowCount < windowSize) windowCount++
    }

    private fun median(): Float {
        if (windowCount == 0) return 0f
        // Sort the scratch prefix in place — this runs on every frame, so the old
        // copyOf + sort allocated a fresh FloatArray 48 000 times a second.
        System.arraycopy(window, 0, scratch, 0, windowCount)
        java.util.Arrays.sort(scratch, 0, windowCount)
        return scratch[windowCount / 2]
    }
}
