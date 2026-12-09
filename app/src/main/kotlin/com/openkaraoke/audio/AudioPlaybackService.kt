package com.openkaraoke.audio

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Foreground service for audio playback on the host.
 * Keeps audio alive while the app is in the background (e.g. when
 * the host phone screen is off but music plays to the TV/Bluetooth speaker).
 */
class AudioPlaybackService : Service() {

    private lateinit var audioPlayer: AudioPlayer

    override fun onCreate() {
        super.onCreate()
        audioPlayer = AudioPlayer(this)
        audioPlayer.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        audioPlayer.stop()
        super.onDestroy()
    }
}
