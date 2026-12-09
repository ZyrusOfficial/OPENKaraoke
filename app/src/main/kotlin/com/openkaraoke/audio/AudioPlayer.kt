package com.openkaraoke.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlinx.coroutines.*

/**
 * Plays incoming mic audio from guests on the host.
 *
 * Echo prevention: the host mixes guest mic audio into the same output stream
 * as the media player. The guest's local mic monitoring is DISABLED — guests
 * do not hear their own mic through their own speaker, which eliminates
 * the primary echo source. Bluetooth audio output is handled automatically
 * by AudioTrack when a Bluetooth device is connected.
 */
class AudioPlayer(private val context: Context) {

    private val sampleRate = 44100
    private val channelConfig = AudioFormat.CHANNEL_OUT_MONO
    private val audioFormat = AudioFormat.ENCODING_PCM_16BIT

    private var audioTrack: AudioTrack? = null
    private var isPlaying = false
    private var playThread: Thread? = null

    private val audioQueue = java.util.concurrent.ConcurrentLinkedQueue<ByteArray>()

    fun start() {
        if (isPlaying) return
        val bufferSize = AudioTrack.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        audioTrack = AudioTrack(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
            AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(channelConfig)
                .setEncoding(audioFormat)
                .build(),
            bufferSize,
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE
        )
        audioTrack!!.play()
        isPlaying = true
        playThread = Thread {
            val buffer = ByteArray(4096)
            while (isPlaying) {
                val frame = audioQueue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (frame != null) {
                    audioTrack!!.write(frame, 0, frame.size)
                }
            }
        }
        playThread!!.isDaemon = true
        playThread!!.start()
    }

    fun writeFrame(pcm: ByteArray) {
        if (isPlaying) {
            audioQueue.offer(pcm)
        }
    }

    fun stop() {
        isPlaying = false
        playThread?.interrupt()
        playThread?.join(1000)
        playThread = null
        try { audioTrack?.stop() } catch (_: Exception) {}
        try { audioTrack?.release() } catch (_: Exception) {}
        audioTrack = null
        audioQueue.clear()
    }

    fun isActive(): Boolean = isPlaying
}
