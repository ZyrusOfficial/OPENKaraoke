package com.openkaraoke.audio

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlin.math.sqrt

/**
 * Captures the guest phone's microphone and hands frames to [onAudioFrame].
 *
 * Capture configuration is chosen for a *loud room*, not for a voice memo:
 *
 *  * **AudioSource.VOICE_COMMUNICATION** — per the Android CDD this is the source that
 *    is required to expose acoustic echo cancellation and close-talk gain control.
 *    `MIC` (what this used to use) is explicitly the raw path, so attaching
 *    [AcousticEchoCanceler] to it produced an effect that did nothing. The ladder
 *    falls back to `VOICE_RECOGNITION` (flat response, no AGC, decent for singing) and
 *    then `MIC` if a device refuses the communication path (a few do, returning
 *    silence).
 *  * **AudioManager.MODE_IN_COMMUNICATION** while recording, restored on stop. Several
 *    OEMs only arm the echo path in a communication mode; the manifest already asks
 *    for `MODIFY_AUDIO_SETTINGS`, without which the mode change is silently rejected.
 *  * **AEC + NS on, AGC off** — AGC is what makes a singer's quiet verse and loud
 *    chorus arrive at the same level, which defeats the host's gate and pumps the room
 *    noise. We verify each effect actually took control (`hasControl()`), because an
 *    effect object that exists but was refused is worse than none: it lies.
 *  * **48 kHz preferred, 44.1 kHz fallback** — 48 k is the rate most Android audio
 *    hardware runs at natively, so the voice path avoids a resample for every frame.
 *
 * The class is *not* responsible for deciding what is sent; [EchoSuppressor] does that
 * and is applied by the caller before the network sees the frame.
 */
class MicStreamer(
    private val sampleRateCandidates: List<Int> = listOf(48_000, 44_100),
    private val channelConfig: Int = AudioFormat.CHANNEL_IN_MONO,
    private val audioFormat: Int = AudioFormat.ENCODING_PCM_16BIT,
    private val frameSamples: Int = 1024
) {

    /** What the last [start] actually negotiated, for the UI/diagnostics. */
    data class Capture(
        val sampleRate: Int,
        val audioSource: Int,
        val echoCanceller: Boolean,
        val noiseSuppressor: Boolean,
        val gainControl: Boolean,
    ) {
        val sourceName: String
            get() = when (audioSource) {
                MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "voice-communication"
                MediaRecorder.AudioSource.VOICE_RECOGNITION -> "voice-recognition"
                else -> "mic"
            }
    }

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var gainControl: AutomaticGainControl? = null
    private var audioManager: AudioManager? = null
    private var previousAudioMode: Int? = null

    private var sampleRate: Int = sampleRateCandidates.first()

    @Volatile
    private var isRecording = false

    /** Guards against two concurrent [start] calls opening two AudioRecords. */
    private val startLock = Any()

    @Volatile
    private var starting = false
    private var recordThread: Thread? = null

    var onAudioFrame: ((ByteArray) -> Unit)? = null
    var onAudioLevel: ((Float) -> Unit)? = null

    @Volatile
    var capture: Capture? = null
        private set

    fun isActive(): Boolean = isRecording

    /** True while a [start] call is between its guard and a successful open. */
    fun isStarting(): Boolean = starting

    /** Current negotiated sample rate (the host must play back at the same one). */
    fun currentSampleRate(): Int = capture?.sampleRate ?: sampleRate

    /**
     * Starts capture, or returns false if no configuration works.
     *
     * @param context used for [AudioManager]; optional so the class stays testable.
     */
    fun start(context: Context? = null): Boolean {
        /*
         * The guard has to be atomic. `isRecording` only becomes true inside startReading,
         * *after* a successful AudioRecord open, so two fast taps (or the permission
         * callback racing a manual tap) could both pass an `if (isRecording) return true`
         * check and open two AudioRecords on the same device. The second open usually
         * fails, but when it succeeds the mic is captured twice and the guest is heard
         * twice — a doubling effect that looks exactly like an echo-cancellation bug.
         */
        synchronized(startLock) {
            if (isRecording) return true
            if (starting) return false
            starting = true
        }
        try {
            return startLocked(context)
        } finally {
            synchronized(startLock) { starting = false }
        }
    }

    private fun startLocked(context: Context?): Boolean {
        for (rate in sampleRateCandidates) {
            val attempt = open(rate, context)
            if (attempt == null) continue
            audioRecord = attempt.record
            sampleRate = rate
            capture = attempt.capture
            applyEffects(attempt.record, attempt.capture)
            audioManager = attempt.audioManager
            previousAudioMode = attempt.previousMode
            if (startReading(attempt.record)) return true
            // This candidate opened but could not actually start recording (permission
            // revoked mid-start, source rejected startRecording): drop its state and try
            // the next rate instead of reporting success with no capture thread.
            // startReading already released the record and restored the audio mode.
            capture = null
            audioManager = null
            previousAudioMode = null
        }
        return false
    }

    private class OpenAttempt(
        val record: AudioRecord,
        val capture: Capture,
        val audioManager: AudioManager?,
        val previousMode: Int?,
    )

    private fun open(rate: Int, context: Context?): OpenAttempt? {
        // Ordered best → worst: the first source the device accepts wins.
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        val minBuffer = AudioRecord.getMinBufferSize(rate, channelConfig, audioFormat)
        if (minBuffer <= 0) return null
        val bufferSize = maxOf(minBuffer, frameSamples * 2 * 4)

        val manager = context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val previousMode = manager?.mode
        if (manager != null) {
            // Arm the echo path on OEMs that only run it inside a communication session.
            runCatching { manager.mode = AudioManager.MODE_IN_COMMUNICATION }
        }

        for (source in sources) {
            val record = try {
                AudioRecord(source, rate, channelConfig, audioFormat, bufferSize)
            } catch (_: SecurityException) {
                return null
            } catch (_: IllegalArgumentException) {
                continue
            } catch (_: UnsupportedOperationException) {
                continue
            }
            if (record.state == AudioRecord.STATE_INITIALIZED) {
                return OpenAttempt(
                    record = record,
                    capture = Capture(
                        sampleRate = rate,
                        audioSource = source,
                        echoCanceller = false,
                        noiseSuppressor = false,
                        gainControl = false
                    ),
                    audioManager = manager,
                    previousMode = previousMode
                )
            }
            record.release()
        }

        // Nothing worked: leave the phone how we found it.
        if (manager != null && previousMode != null) {
            runCatching { manager.mode = previousMode }
        }
        return null
    }

    private fun applyEffects(record: AudioRecord, base: Capture) {
        val session = record.audioSessionId
        // AEC first: it must see the unmodified signal path.
        echoCanceler = if (AcousticEchoCanceler.isAvailable()) {
            val canceler = runCatching { AcousticEchoCanceler.create(session) }.getOrNull()
            if (canceler != null && enableVerified(canceler)) canceler else null
        } else null

        noiseSuppressor = if (NoiseSuppressor.isAvailable()) {
            val suppressor = runCatching { NoiseSuppressor.create(session) }.getOrNull()
            if (suppressor != null && enableVerified(suppressor)) suppressor else null
        } else null

        // Deliberately not enabled: AGC pumps a loud room and flattens the dynamics the
        // host gate relies on. It is reported only so the console can show the truth.
        gainControl = if (AutomaticGainControl.isAvailable()) {
            runCatching { AutomaticGainControl.create(session) }.getOrNull()
        } else null

        capture = base.copy(
            echoCanceller = echoCanceler != null,
            noiseSuppressor = noiseSuppressor != null,
            gainControl = false
        )
    }

    /**
     * Turns an audio effect on and checks it was accepted.
     *
     * `AudioEffect.setEnabled` returns a status code and `enabled` is a Kotlin property
     * that resolves to `getEnabled()`; more importantly a HAL is free to *refuse* the
     * effect with {@code ERROR_INVALID_OPERATION}. Trusting `create()` alone is how the
     * old code reported "echo cancellation on" on phones where it was doing nothing.
     */
    private fun enableVerified(effect: AudioEffect): Boolean {
        return try {
            effect.enabled = true
            effect.hasControl() && effect.enabled
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Starts [record] and its reader thread. Returns false when the device refused
     * (permission revoked or a dead source) after cleaning up this attempt's state —
     * the caller then falls through to the next sample-rate candidate instead of
     * claiming a capture that will never produce frames.
     */
    private fun startReading(record: AudioRecord): Boolean {
        try {
            record.startRecording()
        } catch (_: SecurityException) {
            releaseEffects()
            runCatching { record.release() }
            audioRecord = null
            restoreAudioMode()
            return false
        } catch (_: IllegalStateException) {
            releaseEffects()
            runCatching { record.release() }
            audioRecord = null
            restoreAudioMode()
            return false
        }
        isRecording = true

        recordThread = Thread {
            val buffer = ByteArray(frameSamples * 2)
            while (isRecording) {
                val read = try {
                    record.read(buffer, 0, buffer.size)
                } catch (_: IllegalStateException) {
                    break
                }
                if (read > 0) {
                    val frame = buffer.copyOf(read)
                    onAudioFrame?.invoke(frame)
                    onAudioLevel?.invoke(computeRmsLevel(frame, read))
                } else if (read < 0) {
                    // ERROR_INVALID_OPERATION / ERROR_DEAD_OBJECT: the device was taken.
                    break
                }
            }
        }.apply {
            name = "OpenKaraoke-Mic"
            priority = Thread.MAX_PRIORITY
            isDaemon = true
            start()
        }
        return true
    }

    fun stop() {
        isRecording = false
        try { recordThread?.join(600) } catch (_: InterruptedException) {}
        recordThread = null
        try { audioRecord?.stop() } catch (_: Exception) {}
        releaseEffects()
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        capture = null
        restoreAudioMode()
        onAudioLevel?.invoke(0f)
    }

    private fun restoreAudioMode() {
        val manager = audioManager
        val previous = previousAudioMode
        if (manager != null && previous != null) {
            runCatching { manager.mode = previous }
        }
        audioManager = null
        previousAudioMode = null
    }

    private fun releaseEffects() {
        try { echoCanceler?.release() } catch (_: Exception) {}
        echoCanceler = null
        try { noiseSuppressor?.release() } catch (_: Exception) {}
        noiseSuppressor = null
        // AGC was never enabled; release the handle if we created one.
        try { gainControl?.release() } catch (_: Exception) {}
        gainControl = null
    }

    companion object {
        /** Level with a light curve so normal singing visibly fills a meter. */
        fun computeRmsLevel(pcm16: ByteArray, length: Int = pcm16.size): Float {
            if (length < 2) return 0f
            val rms = MicEchoGate.rms(pcm16, length)
            return (sqrt(rms) * 2.4f).coerceIn(0f, 1f)
        }
    }
}
