package com.openkaraoke.youtube

import com.openkaraoke.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

    suspend fun search(
        query: String,
        maxResults: Int = 25,
        preferredChannels: Set<String> = emptySet()
    ): List<YouTubeVideo> {
        val karaokeQuery = if (query.contains("karaoke", ignoreCase = true)) query else "$query karaoke"
        val url = "$baseUrl/search?part=snippet&type=video&q=$karaokeQuery&maxResults=$maxResults&key=$apiKey"

        val request = Request.Builder().url(url).build()

        return withContext(Dispatchers.IO) {
            val response = client.newCall(request).execute()
            try {
                if (!response.isSuccessful) {
                    throw RuntimeException("YouTube API error: ${response.code}")
                }
                val body = response.body?.string() ?: "{}"
                parseSearchResponse(body, preferredChannels)
            } finally {
                response.close()
            }
        }
    }

    private fun parseSearchResponse(jsonBody: String, preferredChannels: Set<String>): List<YouTubeVideo> {
        val root = JSONObject(jsonBody)
        val items = root.optJSONArray("items")
        if (items == null) return emptyList()

        val videos = mutableListOf<YouTubeVideo>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val snippet = item.optJSONObject("snippet") ?: continue
            val idObj = item.optJSONObject("id") ?: continue
            val videoId = idObj.optString("videoId", "")
            if (videoId.isEmpty()) continue

            val title = snippet.optString("title", "Unknown title")
            val channel = snippet.optString("channelTitle", "Unknown channel")
            val channelId = snippet.optString("channelId", "")
            val thumb = snippet.optJSONObject("thumbnails")?.optJSONObject("medium")?.optString("url", "")
                ?: snippet.optJSONObject("thumbnails")?.optJSONObject("default")?.optString("url", "")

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

        return rankVideos(videos, preferredChannels)
    }

    /**
     * Rank search results:
     * 1. Videos with "karaoke" or "#karaoke" in title rank higher
     * 2. Videos from preferred (frequently used) channels rank higher
     * 3. Original YouTube order preserved within each tier
     */
    private fun rankVideos(videos: List<YouTubeVideo>, preferredChannels: Set<String>): List<YouTubeVideo> {
        return videos.sortedWith(
            compareBy<YouTubeVideo> {
                // Tier 0: preferred channels first
                if (preferredChannels.contains(it.channelId)) 0 else 1
            }.thenBy {
                // Tier 1: "karaoke" or "#karaoke" in title
                val titleLower = it.title.lowercase()
                if (titleLower.contains("karaoke") || titleLower.contains("#karaoke")) 0 else 1
            }.thenBy {
                // Tier 2: original order (stable sort keeps original order)
                0
            }
        )
    }

    fun videoUrl(videoId: String): String = "https://www.youtube.com/watch?v=$videoId"
    fun embedUrl(videoId: String): String = "https://www.youtube.com/embed/$videoId?enablejsapi=1&origin=*"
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
