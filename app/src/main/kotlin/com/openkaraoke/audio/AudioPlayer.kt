package com.openkaraoke.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Plays incoming mic audio from guests on the host.
 *
 * Echo prevention: the guest's local mic monitoring is DISABLED — guests
 * do not hear their own mic through their own speaker, which eliminates
 * the primary echo source. Bluetooth audio output is handled automatically
 * by AudioTrack when a Bluetooth device is connected.
 */
class AudioPlayer(private val context: Context) {

    private val sampleRate = 44100
    private val channelConfig = AudioFormat.CHANNEL_OUT_MONO
    private val audioFormat = AudioFormat.ENCODING_PCM_16BIT

    private var audioTrack: AudioTrack? = null
    @Volatile
    private var isPlaying = false
    private var playThread: Thread? = null
    private var currentVolume = 0.8f

    private val audioQueue = LinkedBlockingQueue<ByteArray>(32)

    fun start() {
        if (isPlaying) return
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        val bufferSize = maxOf(minBuf, 4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelConfig)
                    .setEncoding(audioFormat)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        track.setVolume(currentVolume)
        track.play()
        audioTrack = track
        isPlaying = true

        playThread = Thread {
            while (isPlaying) {
                try {
                    val frame = audioQueue.poll(100, TimeUnit.MILLISECONDS)
                    if (frame != null && isPlaying) {
                        audioTrack?.write(frame, 0, frame.size)
                    }
                } catch (_: InterruptedException) {
                    break
                }
            }
        }.apply {
            name = "OpenKaraoke-AudioPlayer"
            isDaemon = true
            start()
        }
    }

    fun writeFrame(pcm: ByteArray) {
        if (!isPlaying) return
        if (!audioQueue.offer(pcm)) {
            // Drop oldest frame to preserve low latency instead of accumulating delay
            audioQueue.poll()
            audioQueue.offer(pcm)
        }
    }

    fun setVolume(volume: Float) {
        currentVolume = volume.coerceIn(0f, 1f)
        try {
            audioTrack?.setVolume(currentVolume)
        } catch (_: Exception) {}
    }

    fun stop() {
        isPlaying = false
        playThread?.interrupt()
        try { playThread?.join(1000) } catch (_: InterruptedException) {}
        playThread = null
        try { audioTrack?.stop() } catch (_: Exception) {}
        try { audioTrack?.release() } catch (_: Exception) {}
        audioTrack = null
        audioQueue.clear()
    }

    fun isActive(): Boolean = isPlaying
}
