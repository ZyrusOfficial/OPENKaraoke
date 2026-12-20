package com.openkaraoke.di

import android.content.Context
import com.openkaraoke.audio.AudioPlayer
import com.openkaraoke.audio.MicStreamer
import com.openkaraoke.catalog.CatalogRepository
import com.openkaraoke.catalog.LocalCatalogPlayer
import com.openkaraoke.room.RoomManager
import com.openkaraoke.youtube.ApiKeyPool
import com.openkaraoke.youtube.FileStorage
import com.openkaraoke.youtube.SearchResultCache
import com.openkaraoke.youtube.YouTubeApi
import java.io.File

/**
 * Simple dependency container using applicationContext to avoid Activity leaks.
 */
object AppContainer {

    private const val PREFS_NAME = "openkaraoke_prefs"
    private const val KEY_YT_API = "youtube_api_key"
    private const val KEY_YT_API_KEYS = "youtube_api_keys"
    private const val KEY_GUEST_NAME = "guest_name"
    private const val KEY_MIC_GAIN = "mic_gain"
    private const val KEY_LAST_HOST = "last_host_ip"
    private const val KEY_FORCE_MIRRORED_STAGE = "force_mirrored_stage"
    private const val KEY_SQUASH_FOR_MIRROR = "squash_for_mirror"
    private const val KEY_MASTER_LOCAL_SEARCH = "master_uses_own_youtube_keys"

    private var micStreamer: MicStreamer? = null
    private var audioPlayer: AudioPlayer? = null
    private var youTubeApi: YouTubeApi? = null
    private var searchCache: SearchResultCache? = null
    private var roomManager: RoomManager? = null
    private var catalogRepository: CatalogRepository? = null
    private var localCatalogPlayer: LocalCatalogPlayer? = null

    fun getRoomManager(): RoomManager {
        return roomManager ?: RoomManager().also { roomManager = it }
    }

    fun getYouTubeApi(context: Context): YouTubeApi {
        val current = youTubeApi
        if (current != null) return current
        // The pool is rebuilt from disk on first use, so a key added in a previous
        // session keeps working without the user re-entering it.
        val pool = ApiKeyPool(getSavedApiKeys(context))
        return YouTubeApi(pool).also { youTubeApi = it }
    }

    /**
     * The host's persistent YouTube search cache — one file per query under
     * `cacheDir/yt_search`, so the room's repeated queries survive an app restart
     * and no duplicate search ever spends quota twice.
     */
    fun getSearchCache(context: Context): SearchResultCache {
        searchCache?.let { return it }
        val dir = File(context.applicationContext.cacheDir, "yt_search")
        return SearchResultCache(FileStorage(dir)).also { searchCache = it }
    }

    /**
     * Every key the host has added, oldest first.
     *
     * Migrates the single-key value written by older builds, so an existing user does not
     * silently lose their key when they update.
     */
    fun getSavedApiKeys(context: Context): List<String> {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_YT_API_KEYS, null)
        if (stored != null) {
            return stored.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        }
        val legacy = prefs.getString(KEY_YT_API, "").orEmpty().trim()
        if (legacy.isEmpty()) return emptyList()
        prefs.edit().putString(KEY_YT_API_KEYS, legacy).remove(KEY_YT_API).apply()
        return listOf(legacy)
    }

    /** Replaces the whole key list (add/remove in the settings screen). */
    fun saveApiKeys(context: Context, keys: List<String>) {
        val clean = keys.map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_YT_API_KEYS, clean.joinToString("\n"))
            .remove(KEY_YT_API)
            .apply()
        youTubeApi = YouTubeApi(ApiKeyPool(clean))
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

    /** The guest's microphone boost (1f = unity; the slider bounds it to 0.5f..4f). */
    fun saveMicGain(context: Context, gain: Float) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_MIC_GAIN, gain)
            .apply()
    }

    fun getSavedMicGain(context: Context): Float {
        // Literal default (not MicGain.DEFAULT_GAIN) to keep this container free
        // of audio-package dependencies; unity is the same value either way.
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getFloat(KEY_MIC_GAIN, 1f)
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

    /**
     * The host's choice between drawing the stage on an external display and
     * drawing it on the phone (needed when a dongle only mirrors the framebuffer).
     * Remembered so the host does not have to re-pick after every restart.
     */
    fun setForceMirroredStage(context: Context, force: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FORCE_MIRRORED_STAGE, force)
            .apply()
    }

    fun isForceMirroredStage(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FORCE_MIRRORED_STAGE, false)
    }

    /**
     * Some TVs / dongles stretch whatever the phone sends back to 16:9. With this
     * on, the mirrored stage is drawn pre-squashed to the phone's real resolution so
     * that the TV restore step lands on correct 16:9 geometry.
     */
    fun setSquashForMirror(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SQUASH_FOR_MIRROR, enabled)
            .apply()
    }

    fun isSquashForMirror(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SQUASH_FOR_MIRROR, false)
    }

    /**
     * Master-guest preference: run searches on this phone's own YouTube keys instead of
     * borrowing the host's.
     *
     * Off by default. The whole reason a guest types the host's PIN is to borrow the
     * room's setup, and silently spending their own quota would be a surprise. Persisted
     * so the choice survives a restart, and per-phone so it never leaks into the host.
     */
    fun setMasterUsesOwnKeys(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MASTER_LOCAL_SEARCH, enabled)
            .apply()
    }

    fun masterUsesOwnKeys(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_MASTER_LOCAL_SEARCH, false)

    /** Catalog index loader (host search; guests borrow it over the socket). */
    fun getCatalogRepository(context: Context): CatalogRepository {
        val appCtx = context.applicationContext
        return catalogRepository ?: CatalogRepository(appCtx).also { catalogRepository = it }
    }

    /** Local song playback (MIDI synth + bundle cache). */
    fun getLocalCatalogPlayer(context: Context): LocalCatalogPlayer {
        val appCtx = context.applicationContext
        return localCatalogPlayer ?: LocalCatalogPlayer(appCtx).also { localCatalogPlayer = it }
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
        localCatalogPlayer?.release()
        localCatalogPlayer = null
    }
}
