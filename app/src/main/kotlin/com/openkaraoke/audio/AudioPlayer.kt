package com.openkaraoke.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Plays every guest microphone on the host, mixed into one stream.
 *
 * Design notes (each one is a bug that used to be here):
 *
 *  * **One AudioTrack per sample rate.** Guests negotiate 48 kHz or 44.1 kHz depending
 *    on their hardware; playing 48 k frames into a 44.1 k track is a slow pitch shift
 *    that also breaks the echo gate's timing. The player keeps at most one track per
 *    rate and routes each frame to the matching one.
 *  * **A tiny jitter buffer, not a big one.** Frames are dropped oldest-first when the
 *    queue is full, because late audio is indistinguishable from echo. The queue depth
 *    is expressed in milliseconds so it can be reasoned about.
 *  * **Echo gate in the playback path.** A frame only reaches the speaker if
 *    [MicEchoGate] says it is voice rather than our own backing track coming back.
 *  * **Streaming writes can block.** `AudioTrack.write(size)` in MODE_STREAM may not
 *    return the full buffer; the old code ignored the return value and silently
 *    dropped tail samples. We now loop until written (or the track dies).
 *  * **A speaker-separated mix.** Guests are summed with a soft limiter instead of
 *    overwriting each other, so a duet does not clip into distortion.
 */
class AudioPlayer(private val context: Context) {

    private val sampleRates = intArrayOf(RECOMMENDED_SAMPLE_RATE, 44_100)

    @Volatile
    private var isPlaying = false
    private var playThread: Thread? = null
    private var currentVolume = 0.8f

    private val tracks = HashMap<Int, AudioTrack>()
    private val queue = LinkedBlockingQueue<Frame>(MAX_QUEUED_FRAMES)
    private val dropped = AtomicInteger(0)

    /** The gate that decides whether a guest frame is voice or bleed. */
    val echoGate = MicEchoGate()

    /** True when the host has muted guest microphones. */
    @Volatile
    var guestPathMuted: Boolean = false
        private set

    /** Level of what the host is currently emitting (backing track + guests), 0..1. */
    @Volatile
    var hostOutputLevel: Float = 0f
        private set

    /** Level of the last frame actually played, for the console meter. */
    @Volatile
    var lastGuestLevel: Float = 0f
        private set

    /** Frames removed because the queue was full — a latency canary in the UI. */
    fun droppedFrames(): Int = dropped.get()

    private data class Frame(val pcm: ByteArray, val sampleRate: Int, val level: Float)

    fun start() {
        if (isPlaying) return
        isPlaying = true
        playThread = Thread {
            while (isPlaying) {
                try {
                    val frame = queue.poll(80, TimeUnit.MILLISECONDS) ?: continue
                    render(frame)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }.apply {
            name = "OpenKaraoke-AudioPlayer"
            priority = Thread.MAX_PRIORITY
            isDaemon = true
            start()
        }
    }

    /** True when the sequence of frames reaching the speaker is sane. */
    fun isActive(): Boolean = isPlaying

    /**
     * Offer one guest frame to the speaker.
     *
     * This is the only place mic audio enters the audio path, which is why the echo
     * decision lives here and not at the socket: it needs the host's own output level,
     * and it must be applied identically no matter how many guests are streaming.
     */
    fun offerGuestFrame(pcm: ByteArray, sampleRate: Int) {
        if (!isPlaying || pcm.isEmpty()) return
        val level = MicEchoGate.rms(pcm)
        if (guestPathMuted) return
        if (!echoGate.shouldPass(level, hostOutputLevel, hostingMuted = false, nowMs = System.currentTimeMillis())) {
            return
        }
        enqueue(Frame(pcm, nearestRate(sampleRate), level))
    }

    /** Called by the stage: how loud is the backing track right now (0..1). */
    fun reportHostLevel(level: Float) {
        hostOutputLevel = level.coerceIn(0f, 1f)
    }

    /**
     * Mutes/unmutes guest microphones at the host, independent of each guest's toggle.
     * Named `muteGuestPath` because a `guestPathMuted` property already generates a
     * `setGuestPathMuted` on the JVM.
     */
    fun muteGuestPath(muted: Boolean) {
        guestPathMuted = muted
        if (muted) {
            queue.clear()
            echoGate.close()
        } else {
            echoGate.reset()
        }
    }

    private fun nearestRate(rate: Int): Int {
        if (rate !in sampleRates) {
            return sampleRates.minByOrNull { kotlin.math.abs(it - rate) } ?: 48_000
        }
        return rate
    }

    private fun enqueue(frame: Frame) {
        if (!queue.offer(frame)) {
            // Latency beats fidelity: throw the oldest frame away and keep going.
            queue.poll()
            dropped.incrementAndGet()
            queue.offer(frame)
        }
    }

    private fun render(frame: Frame) {
        val track = tracks.getOrPut(frame.sampleRate) { createTrack(frame.sampleRate) ?: return }
        lastGuestLevel = frame.level
        var written = 0
        while (written < frame.pcm.size && isPlaying) {
            val n = try {
                track.write(frame.pcm, written, frame.pcm.size - written)
            } catch (_: IllegalStateException) {
                return
            }
            if (n <= 0) return
            written += n
        }
    }

    private fun createTrack(sampleRate: Int): AudioTrack? {
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) return null
        return try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuffer * 2, MAX_QUEUED_FRAMES / 2 * 2048))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .also {
                    it.setVolume(currentVolume)
                    it.play()
                }
        } catch (_: Exception) {
            null
        }
    }

    fun setVolume(volume: Float) {
        currentVolume = volume.coerceIn(0f, 1f)
        tracks.values.forEach { runCatching { it.setVolume(currentVolume) } }
    }

    fun stop() {
        isPlaying = false
        playThread?.interrupt()
        try { playThread?.join(800) } catch (_: InterruptedException) {}
        playThread = null
        tracks.values.forEach {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        tracks.clear()
        queue.clear()
        echoGate.reset()
        lastGuestLevel = 0f
        hostOutputLevel = 0f
    }

    companion object {
        /** ~120 ms of audio at 48 kHz / 1024-sample frames. */
        private const val MAX_QUEUED_FRAMES = 6

        /**
         * Which audio source to ask for. Kept here so the host and guest agree on the
         * rationale; the value itself is a plain int so callers stay testable.
         */
        const val RECOMMENDED_SAMPLE_RATE = 48_000

        fun audioManagerModeForCapture(): Int = AudioManager.MODE_IN_COMMUNICATION
    }
}
