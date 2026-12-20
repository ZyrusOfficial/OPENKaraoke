package com.openkaraoke.catalog

import com.openkaraoke.model.Song
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Where a local catalog song lives, encoded into a `videoId` so the whole app
 * (queue, protocol, search results, LazyColumn keys) carries it unchanged:
 *
 *     local:<urlencoded bundle download url>|<urlencoded member name>
 *
 * Only two places branch on the prefix: the host's playback path and the TV
 * stage. Everything else treats these rows like any other [Song].
 * [URLEncoder] keeps `|`, spaces, and non-ASCII titles safe on the wire.
 */
data class LocalSongRef(
    val bundleUrl: String,
    val member: String,
) {
    companion object {
        const val PREFIX = "local:"

        fun isLocal(videoId: String): Boolean = videoId.startsWith(PREFIX)

        fun encode(bundleUrl: String, member: String): String {
            val u = URLEncoder.encode(bundleUrl, "UTF-8")
            val m = URLEncoder.encode(member, "UTF-8")
            return "$PREFIX$u|$m"
        }

        /** Returns null when [videoId] is not a local ref or is malformed. */
        fun decode(videoId: String): LocalSongRef? {
            if (!isLocal(videoId)) return null
            val body = videoId.removePrefix(PREFIX)
            val sep = body.indexOf('|')
            if (sep <= 0 || sep == body.length - 1) return null
            return try {
                val url = URLDecoder.decode(body.substring(0, sep), "UTF-8")
                val member = URLDecoder.decode(body.substring(sep + 1), "UTF-8")
                if (url.isBlank() || member.isBlank()) null
                else LocalSongRef(url, member)
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** True when this queued/searched song should play from the local catalog. */
fun Song.isLocalCatalogSong(): Boolean = LocalSongRef.isLocal(videoId)

/** Catalog row -> the [Song] shape the whole app already understands. */
fun CatalogIndex.toSong(song: CatalogSong): Song = Song(
    videoId = LocalSongRef.encode(urlOf(song), memberOf(song)),
    title = song.title,
    channel = categoryOf(song),
    thumbnailUrl = "",
)
