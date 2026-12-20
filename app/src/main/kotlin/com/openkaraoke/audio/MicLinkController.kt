package com.openkaraoke.audio

/**
 * Chooses the microphone coding for each frame — the adaptive half of the
 * mic link.
 *
 * The transport conflates audio frames when the writer falls behind
 * ([com.openkaraoke.network.EdgeTransport.sendAudio] drops the oldest and
 * keeps the newest), which is a direct, local read on "the wire cannot keep
 * up". This controller turns that signal into a two-rung ladder:
 *
 *  * sustained conflation (> [CONGESTION_RATIO] of frames in a
 *    [WINDOW_MS] window) -> step down to ADPCM (4x fewer bytes);
 *  * a clean link for [CLEAN_UPGRADE_MS] -> step back up to PCM16.
 *
 * Two guards keep it honest:
 *
 *  * **Host capability gate.** A host older than protocol v3 plays odd-length
 *    payloads as raw PCM (noise), so the ladder is pinned to PCM16 until the
 *    `Joined` message proves the host is v3+.
 *  * **Dwell/hysteresis.** Downgrades wait [DOWNGRADE_DWELL_MS] between steps
 *    and upgrades require the link to stay clean for [CLEAN_UPGRADE_MS], so a
 *    borderline network oscillates at most once per few seconds, not once per
 *    frame.
 *
 * Pure logic with an injectable clock: [MicLinkControllerTest] drives every
 * transition without touching the network or the wall clock.
 */
class MicLinkController(
    private val nowMs: () -> Long = System::currentTimeMillis,
) {

    /**
     * Host protocol version from `Joined`. The default is the pre-field
     * value: a host that never sent the field cannot decode ADPCM.
     */
    var hostProtocolVersion: Int = OLD_HOST_VERSION
        set(value) {
            field = value
            if (value < COMPRESSED_MIN_HOST_VERSION) {
                codec = MicCodec.Codec.PCM16
            }
        }

    /** Coding to use for the next frame. */
    var codec: MicCodec.Codec = MicCodec.Codec.PCM16
        private set

    private var lastSwitchMs = 0L
    private var lastCongestionMs = 0L
    private var windowStartMs = -1L
    private var windowSent = 0L
    private var windowConflated = 0L
    private var prevSent = 0L
    private var prevConflated = 0L

    /**
     * Called once per transmitted frame with the transport's cumulative
     * counters; returns the codec to encode this frame with.
     */
    fun chooseCodec(sentTotal: Long, conflatedTotal: Long): MicCodec.Codec {
        val now = nowMs()
        val dSent = (sentTotal - prevSent).coerceAtLeast(0)
        val dConf = (conflatedTotal - prevConflated).coerceAtLeast(0)
        prevSent = sentTotal
        prevConflated = conflatedTotal

        if (hostProtocolVersion < COMPRESSED_MIN_HOST_VERSION) {
            codec = MicCodec.Codec.PCM16
            return codec
        }

        if (dConf > 0) lastCongestionMs = now
        if (windowStartMs < 0) windowStartMs = now
        windowSent += dSent
        windowConflated += dConf

        if (now - windowStartMs >= WINDOW_MS) {
            val ratio = if (windowSent > 0) windowConflated.toDouble() / windowSent else 0.0
            windowStartMs = now
            windowSent = 0
            windowConflated = 0
            if (ratio >= CONGESTION_RATIO &&
                codec == MicCodec.Codec.PCM16 &&
                now - lastSwitchMs >= DOWNGRADE_DWELL_MS
            ) {
                codec = MicCodec.Codec.ADPCM
                lastSwitchMs = now
            }
        }

        if (codec == MicCodec.Codec.ADPCM &&
            lastCongestionMs > 0 &&
            now - lastCongestionMs >= CLEAN_UPGRADE_MS &&
            now - lastSwitchMs >= CLEAN_UPGRADE_MS
        ) {
            codec = MicCodec.Codec.PCM16
            lastSwitchMs = now
        }
        return codec
    }

    /** Forget congestion history (mic toggled, room rejoined). */
    fun reset() {
        codec = MicCodec.Codec.PCM16
        lastSwitchMs = 0
        lastCongestionMs = 0
        windowStartMs = -1
        windowSent = 0
        windowConflated = 0
        prevSent = 0
        prevConflated = 0
    }

    companion object {
        /** Version a host that predates the `Joined.protocolVersion` field reports. */
        const val OLD_HOST_VERSION = 2

        /** First host version that decodes odd-length ADPCM mic payloads. */
        const val COMPRESSED_MIN_HOST_VERSION = 3

        const val WINDOW_MS = 1_000L
        const val CONGESTION_RATIO = 0.05
        const val DOWNGRADE_DWELL_MS = 1_500L
        const val CLEAN_UPGRADE_MS = 4_000L
    }
}
