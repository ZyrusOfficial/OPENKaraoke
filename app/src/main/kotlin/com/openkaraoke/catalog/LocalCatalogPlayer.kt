package com.openkaraoke.catalog

import android.content.Context
import com.openkaraoke.model.Song
import com.openkaraoke.synth.Lyrics
import com.openkaraoke.synth.LyricsTimeline
import com.openkaraoke.synth.MidiSequence
import com.openkaraoke.synth.MidiSynthPlayer
import com.openkaraoke.synth.SoundFont
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.TimeUnit

/**
 * Plays a `local:` catalog song: videoId -> download (LRU cache) -> parse MIDI ->
 * [MidiSynthPlayer]. One song at a time, mirroring the YouTube surface:
 *
 *     setSong(song)          swap/clear the current local song
 *     setPlaying(true/false) play / pause (the Room state's isPlaying)
 *     setVolume(v)           backing track volume
 *     endedCallback          -> host advances (same place onVideoEnded does
 *     failedCallback         -> handleUnplayableSong's local branch
 *
 * All callbacks arrive on the main thread. The controller owns no Compose state
 * - MainActivity wires the callbacks to RoomManager/broadcast/advance.
 *
 * The soundfont ships inside the APK (hash-verified GeneralUser GS, bundled by
 * CI), is copied into the cache on first use, then memory-mapped for the
 * process lifetime; the `catalog` release download only serves builds that
 * were assembled without the bundled asset.
 */
class LocalCatalogPlayer(context: Context) {

    fun interface EndedCallback { fun invoke() }
    fun interface FailedCallback { fun invoke(reason: String) }

    var endedCallback: EndedCallback? = null
    var failedCallback: FailedCallback? = null

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val cache = CatalogCache(appContext)
    private val synth = MidiSynthPlayer()

    private var currentVideoId: String? = null
    private var loadedVideoId: String? = null
    private var loadingVideoId: String? = null
    private var desiredPlaying = false

    private var soundFont: SoundFont? = null
    private var soundFontMap: ByteBuffer? = null
    private var soundFontRaf: RandomAccessFile? = null

    /**
     * Lines for the stage's colour-wiping display, rebuilt whenever a song
     * finishes loading; null when the song has no lyric metas.
     */
    private val _lyrics = MutableStateFlow<LyricsTimeline?>(null)
    val lyrics: StateFlow<LyricsTimeline?> = _lyrics

    /**
     * Render-clock position at ~10 Hz. The stage composable collects this to
     * advance the wipe - a plain lambda would be stale across recompositions.
     */
    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs

    init {
        synth.listener = object : MidiSynthPlayer.Listener {
            override fun onEnded() {
                loadedVideoId = null // a replay must reload
                endedCallback?.invoke()
            }

            override fun onFailed(reason: String) {
                failedCallback?.invoke(reason)
            }
        }
        // Position ticker: cheap (one volatile read + a flow write) and only
        // meaningful while a song is loaded; zeroed when nothing is pointed at.
        scope.launch {
            while (true) {
                _positionMs.value = if (currentVideoId == null) 0L else synth.positionMs()
                delay(100)
            }
        }
    }

    /** True when [song] is a local catalog row. */
    fun owns(song: Song?): Boolean = song != null && LocalSongRef.isLocal(song.videoId)

    /**
     * Point the player at [song] (a local row) or clear with null. A different
     * song stops the old one immediately; the same song is a no-op.
     */
    fun setSong(song: Song?) {
        val videoId = song?.videoId
        val ref = if (videoId != null && LocalSongRef.isLocal(videoId)) {
            LocalSongRef.decode(videoId)
        } else null
        if (ref == null || videoId == null) {
            stopInternal()
            currentVideoId = null
            return
        }
        if (currentVideoId == videoId) return
        stopInternal()
        currentVideoId = videoId
        if (desiredPlaying) startLoadPlay(ref)
    }

    fun setPlaying(play: Boolean) {
        desiredPlaying = play
        val videoId = currentVideoId ?: return
        if (!play) {
            synth.pause()
            return
        }
        if (loadedVideoId == videoId) {
            synth.play()
        } else {
            // startLoadPlay self-guards against a second in-flight load of the
            // same song (setSong + setPlaying both fire when a local song starts).
            LocalSongRef.decode(videoId)?.let { startLoadPlay(it) }
        }
    }

    fun setVolume(v: Float) = synth.setVolume(v)

    /** Stop and forget everything (including any in-flight load). */
    fun stop() {
        desiredPlaying = false
        stopInternal()
        currentVideoId = null
    }

    fun release() {
        stop()
        scope.cancel()
        unmapSoundFont()
    }

    // ------------------------------------------------------------- internals

    private fun stopInternal() {
        synth.stop()
        loadedVideoId = null
        loadingVideoId = null
        _lyrics.value = null
    }

    private fun startLoadPlay(ref: LocalSongRef) {
        val videoId = currentVideoId ?: return
        if (loadingVideoId == videoId || loadedVideoId == videoId) return
        loadingVideoId = videoId
        scope.launch {
            val result = runCatching {
                // All disk/network work off the main thread; the callbacks below
                // resume on Main because the scope is Main.immediate.
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    // .mid/.midi/.kar are all Standard MIDI Files - same parser,
                    // same synth (the catalog ships all three). Compressed audio
                    // (.mp3/.m4a/.ogg) still needs a decoder this app does not have.
                    val lower = ref.member.lowercase()
                    val isSmf = lower.endsWith(".mid") || lower.endsWith(".midi") ||
                        lower.endsWith(".kar")
                    if (!isSmf) {
                        throw IllegalStateException(
                            "local video playback is not available yet (" +
                                ref.member.substringAfterLast('.') + ")"
                        )
                    }
                    val file = cache.ensureSong(ref.bundleUrl, ref.member)
                    val seq = MidiSequence.parse(file.readBytes())
                    val sf = ensureSoundFont()
                    Triple(seq, sf, currentVideoId == videoId)
                }
            }
            val (seq, sf, stillCurrent) = result.getOrElse { e ->
                if (loadingVideoId == videoId) loadingVideoId = null
                if (currentVideoId == videoId) {
                    failedCallback?.invoke(e.message ?: e.javaClass.simpleName)
                }
                return@launch
            }
            if (loadingVideoId == videoId) loadingVideoId = null
            if (!stillCurrent || currentVideoId != videoId) return@launch // swapped mid-download
            if (!synth.load(sf, seq)) {
                failedCallback?.invoke("empty MIDI sequence")
                return@launch
            }
            _lyrics.value = if (seq.lyrics.isEmpty()) {
                null
            } else {
                Lyrics.build(seq.lyrics, seq::tickToMs, seq.durationMs())
                    .takeIf { it.lines.isNotEmpty() }
            }
            loadedVideoId = videoId
            if (desiredPlaying) synth.play()
        }
    }

    private fun ensureSoundFont(): SoundFont {
        soundFont?.let { return it }
        synchronized(this) {
            soundFont?.let { return it }
            val file = File(appContext.cacheDir, "catalog/soundfont.ksf")
            if (!file.exists() || file.length() == 0L) {
                // The APK ships the hash-verified GeneralUser GS; the release
                // download only serves builds without the bundled asset.
                if (!copyBundledSoundFont(file)) {
                    val part = File(file.parentFile, "soundfont.ksf.part")
                    val req = Request.Builder().url(CatalogRepository.SOUND_FONT_URL).build()
                    val bytes = client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} for soundfont")
                        resp.body?.bytes() ?: throw IllegalStateException("empty soundfont body")
                    }
                    part.writeBytes(bytes)
                    if (!part.renameTo(file)) {
                        part.copyTo(file, overwrite = true)
                        part.delete()
                    }
                }
            }
            // Memory-map: the sample bank stays out of the heap.
            val raf = RandomAccessFile(file, "r")
            val map: ByteBuffer = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length())
            val sf = SoundFont.parse(map)
                ?: run { raf.close(); throw IllegalStateException("soundfont parse failed") }
            soundFontRaf = raf
            soundFontMap = map
            soundFont = sf
            return sf
        }
    }

    /** Copies the APK-bundled soundfont into [file]; false when not bundled. */
    private fun copyBundledSoundFont(file: File): Boolean =
        copyBundled({ appContext.assets.open(CatalogRepository.SOUND_FONT_ASSET) }, file)

    private fun unmapSoundFont() {
        soundFont = null
        soundFontMap = null
        runCatching { soundFontRaf?.close() }
        soundFontRaf = null
    }
}

/**
 * Installs the bundled soundfont asset at [file] atomically (part file, then
 * rename). Returns false - leaving no part file behind - when the asset is
 * missing or unreadable, so callers fall back to the release download. Kept
 * as a top-level function so unit tests can drive it without a Context.
 */
internal fun copyBundled(openAsset: () -> InputStream, file: File): Boolean {
    file.parentFile?.mkdirs()
    val part = File(file.parentFile, "soundfont.ksf.part")
    return try {
        openAsset().use { input ->
            part.outputStream().use { out -> input.copyTo(out) }
        }
        if (!part.renameTo(file)) {
            part.copyTo(file, overwrite = true)
            part.delete()
        }
        true
    } catch (e: Exception) {
        part.delete()
        false
    }
}
