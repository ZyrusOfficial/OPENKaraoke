package com.openkaraoke.di

import com.openkaraoke.audio.AudioPlayer
import com.openkaraoke.audio.MicStreamer
import com.openkaraoke.network.GuestClient
import com.openkaraoke.network.HostServer
import com.openkaraoke.youtube.YouTubeApi
import android.content.Context

/**
 * Simple dependency injection container.
 * In production, consider Dagger/Hilt or Koin for more complex needs.
 */
object AppContainer {

    private var hostServer: HostServer? = null
    private var guestClient: GuestClient? = null
    private var micStreamer: MicStreamer? = null
    private var audioPlayer: AudioPlayer? = null
    private var youTubeApi: YouTubeApi? = null

    fun init(context: Context, apiKey: String) {
        youTubeApi = YouTubeApi(apiKey)
    }

    fun getYouTubeApi(): YouTubeApi = youTubeApi
        ?: error("AppContainer not initialized. Call init() first.")

    fun getHostServer(context: Context): HostServer {
        return hostServer ?: HostServer(context).also { hostServer = it }
    }

    fun getGuestClient(hostAddress: String): GuestClient {
        return guestClient ?: GuestClient(hostAddress).also { guestClient = it }
    }

    fun getMicStreamer(): MicStreamer {
        return micStreamer ?: MicStreamer().also { micStreamer = it }
    }

    fun getAudioPlayer(context: Context): AudioPlayer {
        return audioPlayer ?: AudioPlayer(context).also { audioPlayer = it }
    }

    fun shutdown() {
        hostServer?.stop()
        hostServer = null
        guestClient?.disconnect()
        guestClient = null
        micStreamer?.stop()
        micStreamer = null
        audioPlayer?.stop()
        audioPlayer = null
    }
}
