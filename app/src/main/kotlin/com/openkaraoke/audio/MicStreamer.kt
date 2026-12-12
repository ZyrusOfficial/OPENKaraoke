package com.openkaraoke.audio

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.sqrt

/**
 * Captures microphone audio on the guest phone and emits PCM byte chunks
 * to be sent over the network to the host.
 *
 * Sample rate 44100 Hz, mono, 16-bit PCM. Frame size 1024 samples (~23ms)
 * gives low latency suitable for live streaming.
 */
class MicStreamer(
    private val sampleRate: Int = 44100,
    private val channelConfig: Int = AudioFormat.CHANNEL_IN_MONO,
    private val audioFormat: Int = AudioFormat.ENCODING_PCM_16BIT,
    private val frameSize: Int = 1024
) {

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    @Volatile
    private var isRecording = false
    private var recordThread: Thread? = null
    private val audioQueue = ConcurrentLinkedQueue<ByteArray>()

    private val minBufferSize: Int
        get() = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)

    var onAudioFrame: ((ByteArray) -> Unit)? = null
    var onAudioLevel: ((Float) -> Unit)? = null

    fun start(): Boolean {
        if (isRecording) return true
        val bufferSize = maxOf(minBufferSize, frameSize * 2)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                channelConfig,
                audioFormat,
                bufferSize
            )
        } catch (_: SecurityException) {
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }

        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = runCatching {
                AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = runCatching {
                NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }

        audioRecord = record
        try {
            record.startRecording()
        } catch (_: SecurityException) {
            releaseEffects()
            record.release()
            audioRecord = null
            return false
        }
        isRecording = true
        recordThread = Thread {
            val buffer = ByteArray(frameSize * 2) // 16-bit = 2 bytes per sample
            while (isRecording) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0) {
                    val frame = buffer.copyOfRange(0, read)
                    audioQueue.offer(frame)
                    onAudioFrame?.invoke(frame)
                    onAudioLevel?.invoke(computeRmsLevel(frame, read))
                }
            }
        }.apply {
            name = "OpenKaraoke-MicStreamer"
            isDaemon = true
            start()
        }
        return true
    }

    fun stop() {
        isRecording = false
        recordThread?.interrupt()
        try { recordThread?.join(1000) } catch (_: InterruptedException) {}
        recordThread = null
        try { audioRecord?.stop() } catch (_: Exception) {}
        releaseEffects()
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        audioQueue.clear()
        onAudioLevel?.invoke(0f)
    }

    private fun releaseEffects() {
        try { echoCanceler?.release() } catch (_: Exception) {}
        echoCanceler = null
        try { noiseSuppressor?.release() } catch (_: Exception) {}
        noiseSuppressor = null
    }

    fun pollFrame(): ByteArray? = audioQueue.poll()

    fun isActive(): Boolean = isRecording

    companion object {
        fun computeRmsLevel(pcm16: ByteArray, length: Int = pcm16.size): Float {
            if (length < 2) return 0f
            var sumSq = 0.0
            var samples = 0
            var i = 0
            while (i + 1 < length) {
                val low = pcm16[i].toInt() and 0xFF
                val high = pcm16[i + 1].toInt()
                val sample = (high shl 8) or low
                val normalized = sample / 32768.0
                sumSq += normalized * normalized
                samples++
                i += 2
            }
            if (samples == 0) return 0f
            val rms = sqrt(sumSq / samples).toFloat()
            // Scale lightly so normal speaking/singing visibly fills meter
            return (rms * 3.0f).coerceIn(0f, 1f)
        }
    }
}
