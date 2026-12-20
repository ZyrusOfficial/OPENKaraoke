package com.openkaraoke.catalog

/**
 * One row of the slim catalog index (format v1):
 * `[title, artist, bundleIdx, size, ext]`.
 *
 * The member file name and download URL are *derived*, never stored - see
 * [CatalogIndex.memberOf] / [CatalogIndex.urlOf]. This is what keeps the gzipped
 * index around 800 KB instead of 16 MB.
 */
data class CatalogSong(
    val title: String,
    val artist: String,
    val bundleIdx: Int,
    val size: Long,
    val ext: String,
)

/**
 * Parsed `index.json` (format v1, produced by `.github/scripts/build_catalog_index.py`).
 *
 * Structure: `{"v":1,"m":"bundled","importedAt":...,"b":[url,...],"s":[row,...]}` where
 * each row is `[title, artist, bundleIdx, size, ext]`, sorted by title.
 *
 * Parsing is hand-rolled rather than tree-based on purpose: 47,907 rows through a
 * general JSON DOM costs tens of MB of transient heap on the low-end API-28 devices
 * this app targets. The cursor below allocates only the strings that survive.
 *
 * Pure Kotlin (java only) so unit tests run on the JVM without Android.
 */
class CatalogIndex private constructor(
    val mode: String,
    val importedAt: String?,
    val bundles: List<String>,
    val songs: List<CatalogSong>,
) {
    /** `Artist - Title.ext`, or `Title.ext` when the artist is empty - the exact inverse of the publisher's `parse_name`. */
    fun memberOf(song: CatalogSong): String =
        if (song.artist.isEmpty()) "${song.title}.${song.ext}"
        else "${song.artist} - ${song.title}.${song.ext}"

    fun urlOf(song: CatalogSong): String = bundles[song.bundleIdx]

    /**
     * Display category derived from the bundle name:
     * `02_International-part03.zip` -> `International`.
     */
    fun categoryOf(song: CatalogSong): String {
        val name = bundles[song.bundleIdx].substringAfterLast('/')
        val stem = name.removeSuffix(".zip").substringBefore("-part")
        val label = stem.substringAfter('_', stem)
        return label.replace('_', ' ')
    }

    /** Titles/artists folded once per index load; the ranker scans these per keystroke. */
    private var titleFoldCache: Array<String>? = null
    private var artistFoldCache: Array<String>? = null

    fun foldedTitles(): Array<String> =
        titleFoldCache ?: Array(songs.size) { i ->
            com.openkaraoke.youtube.SearchRanker.normalise(songs[i].title)
        }.also { titleFoldCache = it }

    fun foldedArtists(): Array<String> =
        artistFoldCache ?: Array(songs.size) { i ->
            com.openkaraoke.youtube.SearchRanker.normalise(songs[i].artist)
        }.also { artistFoldCache = it }

    /**
     * Search entry point for the unified bar: tiered local ranking (see
     * [LocalCatalogRanker]) over the folded caches, mapped to the [Song] rows
     * the rest of the app already renders. Pure and synchronous - callers run
     * it off the main thread.
     */
    fun search(query: String, limit: Int = LocalCatalogRanker.DEFAULT_LIMIT): List<com.openkaraoke.model.Song> =
        LocalCatalogRanker.rank(this, query, limit).map { toSong(it) }

    companion object {
        /**
         * Parses the compact v1 JSON. Throws [IllegalArgumentException] on anything
         * that is not a well-formed index - callers treat that as "no catalog".
         */
        fun parse(bytes: ByteArray): CatalogIndex {
            val c = Cursor(String(bytes, Charsets.UTF_8))
            c.expect('{')
            var mode: String? = null
            var importedAt: String? = null
            var bundles: List<String>? = null
            var songs: List<CatalogSong>? = null
            var version = -1
            while (true) {
                when (c.readKey()) {
                    "v" -> version = c.readInt().toInt()
                    "m" -> mode = c.readString()
                    "importedAt" -> importedAt = c.readNullOrString()
                    "b" -> bundles = c.readStringArray()
                    "s" -> songs = c.readSongRows()
                    else -> c.skipValue() // forward compatibility with v2 fields
                }
                if (c.tryConsume('}')) break
                c.expect(',')
            }
            require(version == 1) { "unsupported index version $version" }
            require(mode == "bundled" || mode == "flat") { "bad index mode $mode" }
            requireNotNull(bundles) { "index has no bundle table" }
            requireNotNull(songs) { "index has no rows" }
            @Suppress("UNCHECKED_CAST")
            return CatalogIndex(mode as String, importedAt, bundles, songs)
        }

        /** Minimal cursor over our own compact JSON - no backtracking, no DOM. */
        private class Cursor(private val s: String) {
            private var i = 0

            fun expect(ch: Char) {
                skipWs()
                if (i >= s.length || s[i] != ch) fail("expected '$ch' at $i")
                i++
            }

            fun tryConsume(ch: Char): Boolean {
                skipWs()
                return if (i < s.length && s[i] == ch) { i++; true } else false
            }

            private fun skipWs() {
                while (i < s.length && s[i].isWhitespace()) i++
            }

            fun readKey(): String {
                skipWs()
                if (i < s.length && s[i] == '}') fail("trailing key at $i")
                val k = readStringRaw()
                expect(':')
                return k
            }

            fun readString(): String {
                skipWs()
                if (i < s.length && s[i] == '"') return readStringRaw()
                return fail("expected string at $i")
            }

            fun readNullOrString(): String? {
                skipWs()
                if (s.startsWith("null", i)) { i += 4; return null }
                return readString()
            }

            fun readInt(): Long {
                skipWs()
                val start = i
                if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
                while (i < s.length && s[i].isDigit()) i++
                if (start == i) return fail("expected number at $i")
                return s.substring(start, i).toLongOrNull() ?: fail("bad number at $start")
            }

            fun readStringArray(): List<String> {
                expect('[')
                val out = ArrayList<String>(64)
                if (tryConsume(']')) return out
                while (true) {
                    out.add(readString())
                    if (tryConsume(']')) return out
                    expect(',')
                }
            }

            fun readSongRows(): List<CatalogSong> {
                expect('[')
                val out = ArrayList<CatalogSong>(47_907)
                if (tryConsume(']')) return out
                while (true) {
                    expect('[')
                    val title = readString()
                    expect(',')
                    val artist = readString()
                    expect(',')
                    val bundleIdx = readInt().toInt()
                    expect(',')
                    val size = readInt()
                    expect(',')
                    val ext = readString()
                    expect(']')
                    out.add(CatalogSong(title, artist, bundleIdx, size, ext))
                    if (tryConsume(']')) return out
                    expect(',')
                }
            }

            fun skipValue() {
                skipWs()
                when {
                    i >= s.length -> fail("unexpected end")
                    s[i] == '"' -> readStringRaw()
                    s[i] == '[' -> {
                        expect('[')
                        if (!tryConsume(']')) {
                            skipValue()
                            while (tryConsume(',')) skipValue()
                            expect(']')
                        }
                    }
                    s[i] == '{' -> {
                        expect('{')
                        if (!tryConsume('}')) {
                            while (true) {
                                readKey()
                                skipValue()
                                if (tryConsume('}')) break
                                expect(',')
                            }
                        }
                    }
                    s.startsWith("null", i) -> i += 4
                    else -> while (i < s.length && s[i] != ',' && s[i] != '}' && s[i] != ']') i++
                }
            }

            private fun readStringRaw(): String {
                skipWs()
                if (i >= s.length || s[i] != '"') return fail("expected quote at $i")
                i++
                val sb = StringBuilder(32)
                while (true) {
                    if (i >= s.length) return fail("unterminated string")
                    val ch = s[i]
                    when {
                        ch == '"' -> { i++; return sb.toString() }
                        ch == '\\' -> {
                            i++
                            if (i >= s.length) return fail("bad escape")
                            when (val e = s[i]) {
                                '"', '\\', '/' -> sb.append(e)
                                'n' -> sb.append('\n')
                                't' -> sb.append('\t')
                                'r' -> sb.append('\r')
                                'b' -> sb.append('\b')
                                'f' -> sb.append(12.toChar())
                                'u' -> {
                                    if (i + 4 >= s.length) return fail("bad unicode escape")
                                    val code = s.substring(i + 1, i + 5).toInt(16)
                                    sb.append(code.toChar())
                                    i += 4
                                }
                                else -> return fail("bad escape: $e")
                            }
                            i++
                        }
                        else -> { sb.append(ch); i++ }
                    }
                }
            }

            private fun fail(msg: String): Nothing = throw IllegalArgumentException("index parse error: $msg")
        }
    }
}
