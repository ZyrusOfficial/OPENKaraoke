package com.openkaraoke.synth

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/**
 * Streams one loaded [MidiSequence] through a [SynthEngine] to an [AudioTrack].
 *
 * One render thread owns the engine (events are dispatched from the same thread,
 * scheduled against the frames actually rendered - drift-free by construction).
 * Control methods (play/pause/stop/seek/setVolume) are safe from the main thread.
 *
 * Output: 48 kHz stereo 16-bit, USAGE_MEDIA - it is the backing track, so it
 * behaves like the YouTube path for audio focus and routing.
 *
 * The write loop mirrors [com.openkaraoke.audio.AudioPlayer]: NON_BLOCKING writes
 * with a stall deadline, because a blocking write can park forever on a wedged
 * output device and freeze the whole song.
 */
class MidiSynthPlayer(private val sampleRate: Int = 48_000) {

    interface Listener {
        /** Every event rendered and every voice silent. */
        fun onEnded()

        fun onFailed(reason: String)
    }

    var listener: Listener? = null

    private val lock = Any()
    private var engine: SynthEngine? = null
    private var events: List<MidiEvent> = emptyList()
    private var eventTimesMs: LongArray = LongArray(0)
    private var durationMs = 0L
    private var track: AudioTrack? = null
    private var thread: Thread? = null

    @Volatile private var playing = false
    @Volatile private var paused = false
    @Volatile private var volume = 1f
    @Volatile private var pendingSeekMs = -1L
    private var eventIdx = 0
    // The stage reads this from the main thread to wipe lyrics at 10 Hz.
    @Volatile private var framesRendered = 0L

    val isPlaying: Boolean get() = playing && !paused

    /** Position of the render clock, milliseconds. */
    fun positionMs(): Long = framesRendered * 1000L / sampleRate

    /**
     * Prepare a song. Any previously loaded song is stopped. Returns false when
     * the sequence has no events (nothing to play - caller should fail the song).
     */
    fun load(sf: SoundFont, seq: MidiSequence): Boolean {
        stop()
        if (seq.events.isEmpty()) return false
        synchronized(lock) {
            engine = SynthEngine(sf, sampleRate)
            events = seq.events
            eventTimesMs = LongArray(seq.events.size) { i -> seq.tickToMs(seq.events[i].tick) }
            durationMs = seq.durationMs()
            eventIdx = 0
            framesRendered = 0L
        }
        return true
    }

    fun play() {
        synchronized(lock) {
            if (engine == null) return
            if (thread?.isAlive == true) {
                paused = false
                return
            }
            playing = true
            paused = false
            eventIdx = eventIdx // owned by thread once started
            thread = Thread({ runLoop() }, "OpenKaraoke-MidiSynth").apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY
                start()
            }
        }
    }

    fun pause() {
        if (playing) paused = true
    }

    fun seekTo(ms: Long) {
        pendingSeekMs = ms.coerceAtLeast(0L)
        if (!playing) {
            // Not running: apply now so the next play() starts at the right spot.
            val apply = pendingSeekMs
            if (apply >= 0) {
                pendingSeekMs = -1L
                applySeek(apply)
            }
        }
    }

    fun setVolume(v: Float) {
        volume = v.coerceIn(0f, 1f)
        track?.setVolume(volume)
    }

    fun stop() {
        playing = false
        paused = false
        val t = thread
        thread = null
        try {
            t?.join(600)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        releaseTrack()
        synchronized(lock) {
            engine = null
            events = emptyList()
            eventTimesMs = LongArray(0)
            eventIdx = 0
            framesRendered = 0L
        }
    }

    // ---------------------------------------------------------------- thread

    private fun runLoop() {
        val tr = createTrack() ?: run {
            playing = false
            listener?.onFailed("audio output unavailable")
            return
        }
        track = tr
        tr.setVolume(volume)
        tr.play()

        val frames = BLOCK_FRAMES
        val pcm = ShortArray(frames * 2)
        var stall = 0
        while (playing) {
            val seek = pendingSeekMs
            if (seek >= 0) {
                pendingSeekMs = -1L
                applySeek(seek)
            }
            if (paused) {
                try {
                    Thread.sleep(20)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }
            val eng = engine ?: break

            // Dispatch every event due at or before the current clock.
            val nowMs = positionMs()
            while (eventIdx < events.size && eventTimesMs[eventIdx] <= nowMs) {
                dispatch(eng, events[eventIdx])
                eventIdx++
            }

            val buf = FloatArray(frames * 2)
            eng.render(buf, frames)
            for (i in buf.indices) {
                val s = (buf[i] * 32767f).toInt().coerceIn(-32768, 32767)
                pcm[i] = s.toShort()
            }

            var written = 0
            while (written < pcm.size * 2 && playing && !paused) {
                val n = tr.write(
                    pcm, written / 2, (pcm.size - written / 2), AudioTrack.WRITE_NON_BLOCKING
                )
                if (n < 0) {
                    playing = false
                    listener?.onFailed("audio track write failed")
                    break
                }
                if (n == 0) {
                    stall++
                    if (stall > MAX_STALLS) {
                        playing = false
                        listener?.onFailed("audio output wedged")
                        break
                    }
                    try {
                        Thread.sleep(2)
                    } catch (_: InterruptedException) {
                        playing = false
                        break
                    }
                } else {
                    stall = 0
                    written += n * 2
                }
            }
            framesRendered += frames

            if (eventIdx >= events.size && !eng.anyVoiceActive() &&
                positionMs() >= durationMs + END_TAIL_MS
            ) {
                playing = false
                listener?.onEnded()
                break
            }
        }
        releaseTrack()
    }

    private fun dispatch(eng: SynthEngine, e: MidiEvent) {
        when (e.type) {
            MidiEvent.TYPE_NOTE_ON -> eng.noteOn(e.channel, e.data1, e.data2)
            MidiEvent.TYPE_NOTE_OFF -> eng.noteOff(e.channel, e.data1)
            MidiEvent.TYPE_PROGRAM -> eng.programChange(e.channel, e.data1)
            MidiEvent.TYPE_CONTROL -> eng.controlChange(e.channel, e.data1, e.data2)
            MidiEvent.TYPE_PITCH_BEND -> eng.pitchBend(e.channel, e.data1)
            // TYPE_TEMPO was consumed during parsing (tick -> ms conversion).
        }
    }

    private fun applySeek(ms: Long) {
        synchronized(lock) {
            val eng = engine ?: return
            for (ch in 0..15) eng.controlChange(ch, SynthEngine.CC_ALL_SOUND_OFF, 0)
            // First event strictly after the target: binary search over the times.
            var lo = 0
            var hi = eventTimesMs.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (eventTimesMs[mid] <= ms) lo = mid + 1 else hi = mid
            }
            eventIdx = lo
            framesRendered = ms * sampleRate / 1000L
        }
    }

    private fun createTrack(): AudioTrack? {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null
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
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf * 2, BLOCK_FRAMES * 4 * 8))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            null
        }
    }

    private fun releaseTrack() {
        val tr = track
        track = null
        if (tr != null) {
            runCatching { tr.stop() }
            runCatching { tr.release() }
        }
    }

    companion object {
        /** ~21 ms per block at 48 kHz. */
        const val BLOCK_FRAMES = 1024

        /** Empty non-blocking writes before the output is called wedged. */
        private const val MAX_STALLS = 200

        /** Render clock must pass duration + tail before onEnded fires. */
        private const val END_TAIL_MS = 2_000L
    }
}
