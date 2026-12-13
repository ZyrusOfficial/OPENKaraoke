package com.openkaraoke.youtube

import com.openkaraoke.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * YouTube Data API v3 client.
 *
 * Requires an API key from the Google Cloud Console with the
 * YouTube Data API v3 enabled. The key is passed in at construction time.
 *
 * Only search is used — no stream extraction. Playback uses the official
 * YouTube IFrame Player API (WebView) on the host.
 */
class YouTubeApi(private val apiKey: String) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val baseUrl = "https://www.googleapis.com/youtube/v3"

    fun hasKey(): Boolean = apiKey.isNotBlank()

    suspend fun search(
        query: String,
        maxResults: Int = 25,
        preferredChannels: Set<String> = emptySet()
    ): List<YouTubeVideo> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        // Allow pasting any YouTube link or 11-char video ID even without an API key
        extractVideoId(trimmed)?.let { directId ->
            return listOf(
                YouTubeVideo(
                    videoId = directId,
                    title = "YouTube Video ($directId)",
                    channel = "Direct YouTube Link",
                    thumbnailUrl = "https://i.ytimg.com/vi/$directId/mqdefault.jpg"
                )
            )
        }

        if (!hasKey()) {
            throw IllegalStateException("YouTube Data API v3 key is not configured.")
        }

        val karaokeQuery = if (trimmed.contains("karaoke", ignoreCase = true)) trimmed else "$trimmed karaoke"
        val url = "$baseUrl/search".toHttpUrl().newBuilder()
            .addQueryParameter("part", "snippet")
            .addQueryParameter("type", "video")
            .addQueryParameter("videoEmbeddable", "true")
            .addQueryParameter("q", karaokeQuery)
            .addQueryParameter("maxResults", maxResults.toString())
            .addQueryParameter("key", apiKey.trim())
            .build()

        val request = Request.Builder().url(url).build()

        return withContext(Dispatchers.IO) {
            val response = client.newCall(request).execute()
            try {
                val body = response.body?.string() ?: "{}"
                if (!response.isSuccessful) {
                    val apiMsg = runCatching {
                        JSONObject(body).optJSONObject("error")?.optString("message")
                    }.getOrNull()
                    throw RuntimeException(apiMsg ?: "YouTube API error: ${response.code}")
                }
                parseSearchResponse(body, preferredChannels)
            } finally {
                response.close()
            }
        }
    }

    internal fun parseSearchResponse(jsonBody: String, preferredChannels: Set<String>): List<YouTubeVideo> {
        val root = JSONObject(jsonBody)
        val items = root.optJSONArray("items") ?: return emptyList()

        val videos = mutableListOf<YouTubeVideo>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val snippet = item.optJSONObject("snippet") ?: continue
            val idObj = item.optJSONObject("id") ?: continue
            val videoId = idObj.optString("videoId", "")
            if (videoId.isEmpty()) continue

            val title = decodeHtmlEntities(snippet.optString("title", "Unknown title"))
            val channel = decodeHtmlEntities(snippet.optString("channelTitle", "Unknown channel"))
            val channelId = snippet.optString("channelId", "")
            val thumb = snippet.optJSONObject("thumbnails")?.optJSONObject("medium")?.optString("url", "")
                ?.takeIf { it.isNotEmpty() }
                ?: snippet.optJSONObject("thumbnails")?.optJSONObject("default")?.optString("url", "")
                ?: "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"

            videos.add(
                YouTubeVideo(
                    videoId = videoId,
                    title = title,
                    channel = channel,
                    channelId = channelId,
                    thumbnailUrl = thumb
                )
            )
        }

        return SearchRanker.rank(videos, preferredChannels)
    }

    /**
     * Backing-track candidates for a song that will not play, best first.
     *
     * This is the "the original video is broken / blocked" fallback: the same tune
     * is searched again as an instrumental, excluding the video that just failed, and
     * only embeddable results are kept. Returns an empty list when there is no API
     * key or nothing usable — callers then just skip the song.
     */
    suspend fun findFallbacks(song: Song, maxResults: Int = 6): List<YouTubeVideo> {
        if (!hasKey()) return emptyList()
        val baseTitle = song.title
            .replace(Regex("\\(?\\b(official|lyrics?|karaoke|instrumental|video|audio|hd|4k)\\b\\)?", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\[[^]]*]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { song.title }
        val queries = listOf(
            "$baseTitle karaoke",
            "$baseTitle instrumental",
            "$baseTitle karaoke version"
        )

        val seen = mutableSetOf(song.videoId)
        val candidates = mutableListOf<YouTubeVideo>()
        for (query in queries) {
            val results = runCatching { search(query, maxResults = maxResults) }.getOrDefault(emptyList())
            for (video in results) {
                if (seen.add(video.videoId)) candidates.add(video)
            }
            if (candidates.size >= 3) break
        }
        return candidates.take(3)
    }

    /**
     * Asks the Data API whether a video may be embedded at all
     * (`status.embeddable`). Returns null when the key is missing or the call fails,
     * so callers can treat it as "unknown" rather than "blocked".
     */
    suspend fun isEmbeddable(videoId: String): Boolean? {
        if (!hasKey() || videoId.isBlank()) return null
        val url = "$baseUrl/videos".toHttpUrl().newBuilder()
            .addQueryParameter("part", "status")
            .addQueryParameter("id", videoId)
            .addQueryParameter("key", apiKey.trim())
            .build()
        return withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val root = JSONObject(response.body?.string() ?: "{}")
                    val item = root.optJSONArray("items")?.optJSONObject(0) ?: return@use null
                    item.optJSONObject("status")?.optBoolean("embeddable", true)
                }
            }.getOrNull()
        }
    }

    fun videoUrl(videoId: String): String = "https://www.youtube.com/watch?v=$videoId"
    fun embedUrl(videoId: String): String = "https://www.youtube.com/embed/$videoId?enablejsapi=1&origin=*"

    companion object {
        private val YOUTUBE_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
        private val URL_REGEX = Regex(
            "(?:youtube\\.com/(?:watch\\?.*v=|embed/|shorts/|live/)|youtu\\.be/)([A-Za-z0-9_-]{11})"
        )

        fun extractVideoId(input: String): String? {
            val trimmed = input.trim()
            if (YOUTUBE_ID_REGEX.matches(trimmed)) return trimmed
            return URL_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
        }

        fun decodeHtmlEntities(text: String): String {
            return text
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
        }

        val sampleKaraokeSongs: List<Song> = listOf(
            Song(
                videoId = "fJ9rUzIMcZQ",
                title = "Queen - Bohemian Rhapsody (Karaoke)",
                channel = "Karaoke Classics",
                thumbnailUrl = "https://i.ytimg.com/vi/fJ9rUzIMcZQ/mqdefault.jpg"
            ),
            Song(
                videoId = "dQw4w9WgXcQ",
                title = "Never Gonna Give You Up (Karaoke Version)",
                channel = "Sing King Karaoke",
                thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg"
            ),
            Song(
                videoId = "JGwWNGJdvx8",
                title = "Ed Sheeran - Shape of You (Karaoke)",
                channel = "Sing King Karaoke",
                thumbnailUrl = "https://i.ytimg.com/vi/JGwWNGJdvx8/mqdefault.jpg"
            ),
            Song(
                videoId = "4NRXx6U8ABQ",
                title = "The Weeknd - Blinding Lights (Karaoke)",
                channel = "Karafun Karaoke",
                thumbnailUrl = "https://i.ytimg.com/vi/4NRXx6U8ABQ/mqdefault.jpg"
            ),
            Song(
                videoId = "RgKAFK5djSk",
                title = "See You Again - Wiz Khalifa ft. Charlie Puth (Karaoke)",
                channel = "Karaoke Hits",
                thumbnailUrl = "https://i.ytimg.com/vi/RgKAFK5djSk/mqdefault.jpg"
            )
        )
    }
}

data class YouTubeVideo(
    val videoId: String,
    val title: String,
    val channel: String,
    val channelId: String = "",
    val thumbnailUrl: String = ""
) {
    fun toSong(addedBy: String? = null): Song =
        Song(
            videoId = videoId,
            title = title,
            channel = channel,
            thumbnailUrl = thumbnailUrl,
            addedBy = addedBy
        )
}

/**
 * Pure search-ranking logic, extracted for unit testing without Android dependencies.
 */
object SearchRanker {
    fun rank(
        videos: List<YouTubeVideo>,
        preferredChannels: Set<String> = emptySet()
    ): List<YouTubeVideo> {
        return videos.sortedWith(
            compareBy<YouTubeVideo> {
                if (preferredChannels.contains(it.channelId)) 0 else 1
            }.thenBy {
                val titleLower = it.title.lowercase()
                if (titleLower.contains("karaoke") || titleLower.contains("#karaoke")) 0 else 1
            }
        )
    }
}
