package com.openkaraoke.di

import android.content.Context
import com.openkaraoke.audio.AudioPlayer
import com.openkaraoke.audio.MicStreamer
import com.openkaraoke.room.RoomManager
import com.openkaraoke.youtube.YouTubeApi

/**
 * Simple dependency container using applicationContext to avoid Activity leaks.
 */
object AppContainer {

    private const val PREFS_NAME = "openkaraoke_prefs"
    private const val KEY_YT_API = "youtube_api_key"
    private const val KEY_GUEST_NAME = "guest_name"
    private const val KEY_LAST_HOST = "last_host_ip"

    private var micStreamer: MicStreamer? = null
    private var audioPlayer: AudioPlayer? = null
    private var youTubeApi: YouTubeApi? = null
    private var roomManager: RoomManager? = null

    fun getRoomManager(): RoomManager {
        return roomManager ?: RoomManager().also { roomManager = it }
    }

    fun getYouTubeApi(context: Context): YouTubeApi {
        val savedKey = getSavedApiKey(context)
        val current = youTubeApi
        if (current != null) return current
        return YouTubeApi(savedKey).also { youTubeApi = it }
    }

    fun saveApiKey(context: Context, apiKey: String) {
        val trimmed = apiKey.trim()
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_YT_API, trimmed)
            .apply()
        youTubeApi = YouTubeApi(trimmed)
    }

    fun getSavedApiKey(context: Context): String {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_YT_API, "")
            .orEmpty()
    }

    fun saveGuestName(context: Context, name: String) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_GUEST_NAME, name.trim())
            .apply()
    }

    fun getSavedGuestName(context: Context): String {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_GUEST_NAME, "")
            .orEmpty()
    }

    fun saveLastHost(context: Context, host: String) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_HOST, host.trim())
            .apply()
    }

    fun getLastHost(context: Context): String {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_HOST, "")
            .orEmpty()
    }

    fun getMicStreamer(): MicStreamer {
        return micStreamer ?: MicStreamer().also { micStreamer = it }
    }

    fun getAudioPlayer(context: Context): AudioPlayer {
        val appCtx = context.applicationContext
        return audioPlayer ?: AudioPlayer(appCtx).also { audioPlayer = it }
    }

    fun shutdown() {
        micStreamer?.stop()
        micStreamer = null
        audioPlayer?.stop()
        audioPlayer = null
    }
}
