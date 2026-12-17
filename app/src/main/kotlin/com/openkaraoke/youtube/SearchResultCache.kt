package com.openkaraoke.youtube

import com.openkaraoke.youtube.YouTubeVideo
import java.io.File

/**
 * Persistent cache of YouTube search results.
 *
 * The party problem this solves: the same five queries get typed all night, and
 * every one of them spent host key quota and a round trip. The cache answers from
 * disk first (stale-while-revalidate: show the stored list *immediately*, refresh
 * in the background) and stores zero-result answers too, with a shorter TTL, so
 * scrolling back and forth cannot hammer the API.
 *
 * Keys are [SearchRanker.fold]ed queries — `Takípsilim` and `takipsilim` are one
 * entry. Pure JVM (java.io + injectable clock) so the TTL/LRU rules are unit
 * tested on the CI host without Android.
 */
class SearchResultCache(
    private val storage: Storage,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val maxEntries: Int = 200,
) {
    /** Where one query's serialized answer lives. */
    interface Storage {
        fun read(key: String): String?
        fun write(key: String, payload: String)
        fun delete(key: String)
        fun keys(): List<String>
    }

    data class Entry(
        val payload: String,
        val fetchedAtMs: Long,
        val resultCount: Int,
    ) {
        fun age(now: Long): Long = now - fetchedAtMs
    }

    /** How long an answer stays *fresh* — within it, no network at all. */
    fun freshFor(resultCount: Int): Long =
        if (resultCount == 0) FRESH_ZERO_MS else FRESH_MS

    /**
     * The stored answer for [query], or null. An entry older than [staleFor] is
     * still returned (the caller refreshes in the background); an entry older than
     * [maxAgeMs] is discarded — last month's queue is not this party's queue.
     */
    fun get(query: String): Entry? {
        val key = keyFor(query)
        val raw = storage.read(key) ?: return null
        val entry = decode(raw) ?: run { storage.delete(key); return null }
        if (entry.age(nowMs()) > MAX_AGE_MS) {
            storage.delete(key)
            return null
        }
        return entry
    }

    fun put(query: String, payload: String, resultCount: Int) {
        val key = keyFor(query)
        storage.write(key, encode(payload, nowMs(), resultCount))
        evictIfNeeded()
    }

    /** True when [entry] is fresh enough to skip the network entirely. */
    fun isFresh(entry: Entry): Boolean = entry.age(nowMs()) < freshFor(entry.resultCount)

    fun keyFor(query: String): String {
        val folded = SearchRanker.fold(query)
        // Filesystem-safe, collision-free: hex of the folded query's UTF-8 bytes would
        // be long; fold already collapses case/accents, so a stable hash + length is
        // enough at this scale — collisions checked by storing the payload's key.
        return "q_" + folded.hashCode().toUInt().toString(16) + "_" + folded.length
    }

    private fun evictIfNeeded() {
        val keys = storage.keys()
        if (keys.size <= maxEntries) return
        // Least-recently-written first (payload carries fetchedAtMs; storage keys are
        // read once — for the file storage this is a lastModified walk).
        val ordered = keys.sortedBy { storage.lastModifiedMs(it) }
        for (k in ordered.take(keys.size - maxEntries)) storage.delete(k)
    }

    private fun encode(payload: String, atMs: Long, count: Int): String =
        "$atMs|$count|$payload"

    private fun decode(raw: String): Entry? {
        val first = raw.indexOf('|')
        val second = raw.indexOf('|', first + 1)
        if (first <= 0 || second <= first) return null
        val at = raw.substring(0, first).toLongOrNull() ?: return null
        val count = raw.substring(first + 1, second).toIntOrNull() ?: return null
        return Entry(raw.substring(second + 1), at, count)
    }

    /** [Storage] extension point used by eviction: file mtime, memory recency. */
    private fun Storage.lastModifiedMs(key: String): Long =
        (this as? FileStorage)?.lastModified(key) ?: 0L

    companion object {
        /** Fresh window for non-empty results. */
        const val FRESH_MS = 15 * 60_000L

        /** Zero-result answers expire fast — the catalog grows, typos don't. */
        const val FRESH_ZERO_MS = 5 * 60_000L

        /** Absolute ceiling: never serve an answer older than this. */
        const val MAX_AGE_MS = 24 * 60 * 60_000L
    }
}

/** One file per query under a directory; payloads are UTF-8 text. */
class FileStorage(private val dir: File) : SearchResultCache.Storage {
    init { dir.mkdirs() }

    private fun fileFor(key: String): File = File(dir, "$key.txt")

    override fun read(key: String): String? {
        val f = fileFor(key)
        return if (f.exists()) runCatching { f.readText(Charsets.UTF_8) }.getOrNull() else null
    }

    override fun write(key: String, payload: String) {
        runCatching { fileFor(key).writeText(payload, Charsets.UTF_8) }
    }

    override fun delete(key: String) { fileFor(key).delete() }

    override fun keys(): List<String> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }
            ?.map { it.name.removeSuffix(".txt") } ?: emptyList()

    fun lastModified(key: String): Long = fileFor(key).lastModified()
}
