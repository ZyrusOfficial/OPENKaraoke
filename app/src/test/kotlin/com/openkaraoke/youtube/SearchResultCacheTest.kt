package com.openkaraoke.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchResultCacheTest {

    /** In-memory storage with deterministic key order (insertion order). */
    private class MemoryStorage : SearchResultCache.Storage {
        val map = LinkedHashMap<String, String>()
        override fun read(key: String): String? = map[key]
        override fun write(key: String, payload: String) { map[key] = payload }
        override fun delete(key: String) { map.remove(key) }
        override fun keys(): List<String> = map.keys.toList()
    }

    private var clock = 1_000_000L
    private val storage = MemoryStorage()
    private val cache = SearchResultCache(storage, nowMs = { clock })

    @Test
    fun keyIsStableAndFoldsAccentsAndCase() {
        assertEquals(cache.keyFor("Takípsilim"), cache.keyFor("takipsilim"))
        assertEquals(cache.keyFor("CAFÉ"), cache.keyFor("cafe"))
        assertNotEquals(cache.keyFor("bohemian"), cache.keyFor("bohemian rhapsody"))
    }

    @Test
    fun putGetRoundTrip() {
        cache.put("bohemian queen", payload = "[{A|B}]", resultCount = 12)
        val entry = cache.get("Bohemian Queen")
        assertTrue(entry != null)
        assertEquals("[{A|B}]", entry!!.payload) // pipes in the payload survive
        assertEquals(12, entry.resultCount)
        assertEquals(0L, entry.age(clock))
    }

    @Test
    fun freshWindowForNormalResults() {
        cache.put("yellow", payload = "[]", resultCount = 3)
        val entry = cache.get("yellow")!!
        assertTrue(cache.isFresh(entry))
        clock += SearchResultCache.FRESH_MS - 1
        assertTrue(cache.isFresh(cache.get("yellow")!!))
        clock += 2
        assertFalse(cache.isFresh(cache.get("yellow")!!)) // stale-but-servable
        assertTrue(cache.get("yellow") != null)
    }

    @Test
    fun zeroResultsExpireFaster() {
        cache.put("nothinghere", payload = "[]", resultCount = 0)
        clock += SearchResultCache.FRESH_ZERO_MS - 1
        assertTrue(cache.isFresh(cache.get("nothinghere")!!))
        clock += 2
        assertFalse(cache.isFresh(cache.get("nothinghere")!!))
        // ...but still served (stale) until the absolute ceiling.
        assertTrue(cache.get("nothinghere") != null)
    }

    @Test
    fun entriesPastMaxAgeAreDiscarded() {
        cache.put("oldquery", payload = "[]", resultCount = 3)
        clock += SearchResultCache.MAX_AGE_MS + 1
        assertNull(cache.get("oldquery"))
        assertFalse(storage.map.containsKey(cache.keyFor("oldquery"))) // deleted on read
    }

    @Test
    fun corruptEntriesAreDroppedOnRead() {
        storage.write(cache.keyFor("broken"), "not-a-valid-entry")
        assertNull(cache.get("broken"))
        assertFalse(storage.map.containsKey(cache.keyFor("broken")))
    }

    @Test
    fun lruEvictsPastMaxEntries() {
        val small = SearchResultCache(storage, nowMs = { clock }, maxEntries = 3)
        small.put("one", "1", 1)
        small.put("two", "2", 1)
        small.put("three", "3", 1)
        small.put("four", "4", 1) // pushes over the cap
        assertEquals(3, storage.map.size)
        assertFalse(storage.map.containsKey(small.keyFor("one")))
        assertTrue(storage.map.containsKey(small.keyFor("four")))
    }

    @Test
    fun constantsMatchThePlan() {
        assertEquals(15 * 60_000L, SearchResultCache.FRESH_MS)
        assertEquals(5 * 60_000L, SearchResultCache.FRESH_ZERO_MS)
        assertEquals(24 * 60 * 60_000L, SearchResultCache.MAX_AGE_MS)
    }
}
