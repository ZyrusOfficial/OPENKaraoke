package com.openkaraoke.youtube

import com.openkaraoke.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.text.Normalizer
import java.util.concurrent.TimeUnit

/**
 * YouTube Data API v3 client, backed by a pool of keys.
 *
 * The free quota is 10 000 units per key per day and a search costs 100 — so a single
 * key buys 100 searches, which a party exhausts. [ApiKeyPool] holds every key the host
 * has added; each request walks the healthy ones, parks a key that reports quota
 * exhaustion or an invalid key, and moves on. A request only fails when every key in
 * the pool has failed for the same call.
 *
 * Only search is used — no stream extraction. Playback uses the official YouTube IFrame
 * Player API (WebView) on the host.
 */
class YouTubeApi(private val pool: ApiKeyPool = ApiKeyPool()) {

    constructor(apiKey: String) : this(ApiKeyPool(listOf(apiKey)))

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val baseUrl = "https://www.googleapis.com/youtube/v3"

    fun hasKey(): Boolean = !pool.isEmpty()

    /** Snapshot of the pool for the settings screen. */
    fun keyStatuses(nowMs: Long = System.currentTimeMillis()): List<ApiKeyPool.KeyStatus> =
        pool.statuses(nowMs)

    fun keyCount(): Int = pool.size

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

        // Fold accents and case before querying: a typed `nino` must find *Niño*.
        // YouTube mostly does that on its own, but the ranker below scores results
        // against exactly this string, so folding here keeps recall and ranking honest.
        val folded = SearchRanker.fold(trimmed)
        val karaokeQuery = if (folded.contains("karaoke")) folded else "$folded karaoke"

        val body = executeWithKeyRotation { key ->
            "$baseUrl/search".toHttpUrl().newBuilder()
                .addQueryParameter("part", "snippet")
                .addQueryParameter("type", "video")
                .addQueryParameter("videoEmbeddable", "true")
                .addQueryParameter("q", karaokeQuery)
                .addQueryParameter("maxResults", maxResults.toString())
                .addQueryParameter("key", key)
                .build()
        }

        // Re-rank with the query as well: relevance is the strongest signal we have,
        // and the parser alone does not know what was asked for.
        return SearchRanker.rank(
            parseSearchResponse(body, preferredChannels),
            preferredChannels,
            query = trimmed
        )
    }

    /**
     * Runs [buildUrl] once per key in the pool, in [ApiKeyPool.ordered] order, until a
     * response comes back successful.
     *
     * Keys that report quota exhaustion or invalidity are parked in the pool so the
     * *next* search does not pay for the same failure again. Transient errors are
     * simply moved past; if every key fails, the last error is thrown, because a
     * silent empty list would look like "no karaoke for that song" in the UI and that
     * is a much worse lie than an error message.
     */
    private suspend fun executeWithKeyRotation(buildUrl: (String) -> HttpUrl): String =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val keys = pool.ordered(now)
            if (keys.isEmpty()) {
                throw IllegalStateException(
                    "Every YouTube key is out of quota or invalid. Add another key in Settings."
                )
            }
            var lastError: Throwable? = null
            for (key in keys) {
                val request = Request.Builder().url(buildUrl(key)).build()
                try {
                    client.newCall(request).execute().use { response ->
                        val body = response.body?.string() ?: "{}"
                        if (response.isSuccessful) {
                            pool.markHealthy(key)
                            return@withContext body
                        }
                        val apiMsg = runCatching {
                            JSONObject(body).optJSONObject("error")?.optString("message")
                        }.getOrNull()
                        val message = apiMsg ?: "YouTube API error: ${response.code}"
                        val failedAt = System.currentTimeMillis()
                        when {
                            ApiKeyPool.isQuotaError(message) -> pool.markFailed(
                                key, ApiKeyPool.State.EXHAUSTED, failedAt, ApiKeyPool.QUOTA_PAUSE_MS
                            )
                            ApiKeyPool.isInvalidKeyError(message) -> pool.markFailed(
                                key, ApiKeyPool.State.INVALID, failedAt, ApiKeyPool.INVALID_PAUSE_MS
                            )
                            else -> pool.markUsed(key, failedAt)
                        }
                        lastError = RuntimeException(message)
                    }
                } catch (t: Throwable) {
                    // Network-level failure: try the next key, keep this one in rotation.
                    lastError = t
                }
            }
            throw lastError ?: IllegalStateException("YouTube search failed for an unknown reason.")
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

        // `trimmed` lives in search(); the parser only has the body, so rank without
        // query context here and let search() re-rank with the query.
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

        val seenIds = mutableSetOf(song.videoId)
        val seenTitles = mutableSetOf(normaliseTitle(song.title))
        val candidates = mutableListOf<YouTubeVideo>()
        for (query in queries) {
            val results = runCatching { search(query, maxResults = maxResults) }.getOrDefault(emptyList())
            for (video in results) {
                // The old check only compared ids, so three uploads of the *same*
                // arrangement could fill the ladder and all fail the same way.
                val titleKey = normaliseTitle(video.title)
                if (!seenIds.add(video.videoId)) continue
                if (!seenTitles.add(titleKey)) continue
                if (NOISE_TITLE.containsMatchIn(video.title)) continue
                candidates += video
            }
            if (candidates.size >= 3) break
        }
        // Ask the API which of these may actually be embedded before the TV tries them.
        return filterEmbeddable(candidates).take(3)
    }

    /**
     * Asks the Data API whether a video may be embedded at all
     * (`status.embeddable`). Returns null when the key is missing or the call fails,
     * so callers can treat it as "unknown" rather than "blocked".
     */
    suspend fun isEmbeddable(videoId: String): Boolean? {
        if (!hasKey() || videoId.isBlank()) return null
        // A `videos` lookup costs 1 unit against a 100-unit search, so pre-checking three
        // fallback candidates is cheap next to the round trip + WebView load a dead video
        // would otherwise burn on the TV.
        val body = runCatching {
            executeWithKeyRotation { key ->
                "$baseUrl/videos".toHttpUrl().newBuilder()
                    .addQueryParameter("part", "status")
                    .addQueryParameter("id", videoId)
                    .addQueryParameter("key", key)
                    .build()
            }
        }.getOrNull() ?: return null
        return runCatching {
            val root = JSONObject(body)
            val item = root.optJSONArray("items")?.optJSONObject(0) ?: return null
            item.optJSONObject("status")?.optBoolean("embeddable", true)
        }.getOrNull()
    }

    /**
     * Filters [candidates] down to the ones YouTube says may be embedded, worst-case
     * falling back to "unknown means keep".
     *
     * This is the function that was missing: the ladder used to hand candidates to the TV
     * one at a time and discover each blocked one by *failing*, which cost a video load
     * (and several seconds of a silent party) per rejection. Checking first turns that into
     * a 1-unit API call per candidate.
     *
     * If every candidate is blocked, the original list is returned untouched — the caller
     * still learns the truth from the player, and a stale "not embeddable" from the API can
     * never leave the queue with nothing to try.
     */
    suspend fun filterEmbeddable(candidates: List<YouTubeVideo>): List<YouTubeVideo> {
        if (candidates.isEmpty() || !hasKey()) return candidates
        val verdicts = candidates.associate { it.videoId to isEmbeddable(it.videoId) }
        return keepPlayable(candidates, verdicts)
    }

    private fun normaliseTitle(title: String): String =
        SearchRanker.fold(title)
            // Apostrophes dropped, not split, so "Don't Stop" dedups against "dont stop".
            .replace(Regex("[’'`´]"), "")
            .replace(Regex("[\\s\\p{Punct}]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    companion object {
        /**
         * The decision half of [filterEmbeddable], kept pure so it can be tested.
         *
         * Two rules, both deliberate:
         *  - `true` or `null` keeps the candidate. A lookup that failed, timed out or ran
         *    out of quota is *not* evidence the video is blocked, and dropping a playable
         *    song is worse than trying it.
         *  - if nothing survives, the original list comes back. The TV player is the real
         *    authority; a stale or wrong "not embeddable" must never empty the ladder.
         */
        fun keepPlayable(
            candidates: List<YouTubeVideo>,
            verdicts: Map<String, Boolean?>,
        ): List<YouTubeVideo> {
            if (candidates.isEmpty()) return candidates
            val allowed = candidates.filter { video -> verdicts[video.videoId] != false }
            return allowed.ifEmpty { candidates }
        }

        /** Titles that are never a usable backing track, whatever the ranker says. */
        private val NOISE_TITLE = Regex(
            "\\b(reaction|review|tutorial|lesson|8d audio|nightcore|slowed|1 hour|10 hours)\\b",
            RegexOption.IGNORE_CASE
        )

        private val YOUTUBE_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
        private val URL_REGEX = Regex(
            "(?:youtube\\.com/(?:watch\\?.*v=|embed/|shorts/|live/)|youtu\\.be/)([A-Za-z0-9_-]{11})"
        )

        fun extractVideoId(input: String): String? {
            val trimmed = input.trim()
            if (YOUTUBE_ID_REGEX.matches(trimmed)) return trimmed
            return URL_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
        }

        /**
         * True when [id] is a syntactically valid 11-character YouTube video id.
         *
         * Wire-boundary guard: a guest-supplied videoId ends up inside an iframe URL and
         * an inline script on the host's WebView, so anything outside `[A-Za-z0-9_-]{11}`
         * must be rejected before it can break out of the markup.
         */
        fun isValidVideoId(id: String): Boolean = YOUTUBE_ID_REGEX.matches(id)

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
 *
 * The old ranker only asked "is the literal word karaoke in the title", so
 * "Bohemian Rhapsody (8D Audio)", "Bohemian Rhapsody - cover by x" and
 * "Bohemian Rhapsody karaoke" all tied whenever the API order obliged, and a query like
 * "queen bohemian" could surface a Queen documentary. Ordering must also be **stable**:
 * equal scores keep the API's own relevance order, which YouTube computed with much more
 * signal than we have.
 *
 * Score = query relevance + karaoke-ness + channel trust − noise penalties.
 */
object SearchRanker {

    /** Words that mean "this is the track without the original vocals". */
    private val karaokeMarkers = listOf(
        "karaoke", "#karaoke", "instrumental", "backing track", "minus one",
        "sing along", "sing-along", "off vocal", "no vocals", "lyrics"
    )

    /** Words that mean "this is not what a singer wants", or is a degraded copy. */
    private val noiseMarkers = listOf(
        "reaction", "review", "tutorial", "lesson", "how to play", "guitar tab",
        "8d audio", "slowed", "reverb", "nightcore", "bass boosted", "1 hour",
        "10 hours", "loop", "remix", "mashup", "sped up", "live at", "concert"
    )

    /** Weak signal: often right, sometimes a different arrangement of the song. */
    private val softMarkers = listOf("cover", "acoustic", "piano version", "demo")

    fun rank(
        videos: List<YouTubeVideo>,
        preferredChannels: Set<String> = emptySet(),
        query: String = ""
    ): List<YouTubeVideo> {
        if (videos.isEmpty()) return videos
        val queryTokens = normalise(query).split(' ').filter { it.length > 2 }
        // withIndex keeps the original API order as the final, stable tie-break.
        return videos.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<YouTubeVideo>> {
                    score(it.value, queryTokens, preferredChannels)
                }.thenBy { it.index }
            )
            .map { it.value }
    }

    /** Exposed for tests: the exact score a result would sort by. */
    fun score(
        video: YouTubeVideo,
        queryTokens: List<String>,
        preferredChannels: Set<String> = emptySet()
    ): Int {
        val title = normalise(video.title)
        val channel = normalise(video.channel)
        var score = 0

        if (queryTokens.isNotEmpty()) {
            val joined = queryTokens.joinToString(" ")
            if (title.contains(joined)) score += 4
            val matched = queryTokens.count { token -> title.contains(token) ||
                channel.contains(token) }
            score += matched * 2
            if (title.startsWith(queryTokens.first())) score += 1
        }
        if (karaokeMarkers.any { title.contains(it) }) score += 3
        if (softMarkers.any { title.contains(it) }) score -= 1
        if (noiseMarkers.any { title.contains(it) }) score -= 3
        // Explicit user trust outranks the automatic "karaoke" keyword: if the host told
        // us a channel is good, its plain upload is more useful than a stranger's
        // karaoke-adjacent title. One point is enough to break that tie.
        if (preferredChannels.contains(video.channelId)) score += 4

        // A channel that calls itself karaoke is a strong hint on its own.
        if (channel.contains("karaoke") || channel.contains("sing")) score += 1
        return score
    }

    /**
     * Case- and diacritic-folding, so a typed `nino` matches *Niño* and `cafe` matches
     * *Café* — the way a person types at a party. Punctuation is left to [normalise],
     * because apostrophes are dropped there while hyphens stay separators.
     */
    fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase()
            .replace(Regex("\\s+"), " ")
            .trim()

    /** Exposed so the local catalog ranker normalizes identically to YouTube results. */
    fun normalise(text: String): String =
        fold(text)
            // Apostrophes are dropped, not split: `dont` must match *Don't*.
            .replace(Regex("[’'`´]"), "")
            .replace(Regex("[\\s\\p{Punct}]+"), " ")
            .trim()
}
