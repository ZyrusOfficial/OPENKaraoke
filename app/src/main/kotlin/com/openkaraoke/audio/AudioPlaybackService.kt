package com.openkaraoke.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.openkaraoke.R

/**
 * Foreground service for audio playback on the host.
 * Keeps audio alive while the app is in the background (e.g. when
 * the host phone screen is off but music plays to the TV/Bluetooth speaker).
 */
class AudioPlaybackService : Service() {

    private lateinit var audioPlayer: AudioPlayer
    private val channelId = "openkaraoke_audio_channel"

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        audioPlayer = AudioPlayer(this)
        audioPlayer.start()

        // Start foreground within 5 seconds or Android will kill the service
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("OPENKaraoke")
            .setContentText("Audio playing to TV / Bluetooth speaker")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
        startForeground(1, notification)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopForeground(true)
        audioPlayer.stop()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "OPENKaraoke Audio",
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "Karaoke audio playback to TV and Bluetooth speaker"
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }
}
