package com.openkaraoke.audio

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Captures microphone audio on the guest phone and emits PCM byte chunks
 * to be sent over the network to the host.
 *
 * Sample rate 44100 Hz, mono, 16-bit PCM. Frame size 1024 samples (~23ms)
 * gives low latency suitable for live monitoring.
 */
class MicStreamer(
    private val sampleRate: Int = 44100,
    private val channelConfig: Int = AudioFormat.CHANNEL_IN_MONO,
    private val audioFormat: Int = AudioFormat.ENCODING_PCM_16BIT,
    private val frameSize: Int = 1024
) {

    private var audioRecord: AudioRecord? = null
    private var isRecording = false
    private var recordThread: Thread? = null
    private val audioQueue = ConcurrentLinkedQueue<ByteArray>()

    private val minBufferSize: Int
        get() = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)

    var onAudioFrame: ((ByteArray) -> Unit)? = null

    fun start() {
        if (isRecording) return
        val bufferSize = maxOf(minBufferSize, frameSize * 2)
        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            channelConfig,
            audioFormat,
            bufferSize
        )
        audioRecord!!.startRecording()
        isRecording = true
        recordThread = Thread {
            val buffer = ByteArray(frameSize * 2) // 16-bit = 2 bytes per sample
            while (isRecording) {
                val read = audioRecord!!.read(buffer, 0, buffer.size)
                if (read > 0) {
                    val frame = buffer.copyOfRange(0, read)
                    audioQueue.offer(frame)
                    onAudioFrame?.invoke(frame)
                }
            }
        }
        recordThread!!.isDaemon = true
        recordThread!!.start()
    }

    fun stop() {
        isRecording = false
        recordThread?.interrupt()
        recordThread?.join(1000)
        recordThread = null
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        audioQueue.clear()
    }

    fun pollFrame(): ByteArray? = audioQueue.poll()

    fun isActive(): Boolean = isRecording
}
