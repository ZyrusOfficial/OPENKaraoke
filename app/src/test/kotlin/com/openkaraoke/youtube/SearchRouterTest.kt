package com.openkaraoke.youtube

import com.openkaraoke.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * The router's ladder — cache, host, members, nobody — with every network edge a
 * fake, so each rung is proven without a socket or a real API key.
 */
class SearchRouterTest {

    private var clock = 1_750_000_000_000L
    private val storage = MemoryStorage()
    private val cache = SearchResultCache(storage, nowMs = { clock })
    private val inventory = QuotaInventory { clock }

    private var hostKeys = 1
    private var hostHealthy = 1
    private var localCalls = 0
    private val remoteCalls = mutableListOf<Pair<String, String>>()
    private var localBehaviour: suspend (String) -> List<Song> = { listOf(video("host")) }
    private var remoteBehaviour: suspend (String, String) -> List<Song> = { _, _ -> listOf(video("member")) }

    private fun router(remoteTimeoutMs: Long = 200) = SearchRouter(
        cache = cache,
        inventory = inventory,
        hostKeyCount = { hostKeys },
        hostHealthyKeys = { hostHealthy },
        executeLocal = { query -> localCalls++; localBehaviour(query) },
        executeRemote = { guestId, query ->
            remoteCalls += guestId to query
            remoteBehaviour(guestId, query)
        },
        nowMs = { clock },
        remoteTimeoutMs = remoteTimeoutMs,
    )

    @Test
    fun `the host serves first and books the quota`() = runBlocking {
        hostKeys = 1
        hostHealthy = 1
        val outcome = router().search("bohemian rhapsody", masterClientId = null)

        assertTrue(outcome is SearchRouter.Outcome.Served)
        outcome as SearchRouter.Outcome.Served
        assertEquals("Host", outcome.searchedBy)
        assertTrue(outcome.searchedByHost)
        assertFalse(outcome.fromCache)
        assertEquals(1, localCalls)
        assertTrue(remoteCalls.isEmpty())
        assertEquals(1, inventory.hostEntry()!!.usedToday)
    }

    @Test
    fun `a fresh cache answer spends no quota at all`() = runBlocking {
        hostKeys = 1
        hostHealthy = 1
        val first = router().search("adele hello", masterClientId = null)
        assertTrue(first is SearchRouter.Outcome.Served)

        // A second router (same disk cache, same inventory) answers the repeat
        // without touching the API — the party typed the same song twice.
        localCalls = 0
        val second = router().search("ADELE   hello", masterClientId = null)
        assertTrue(second is SearchRouter.Outcome.Served)
        second as SearchRouter.Outcome.Served
        assertTrue(second.fromCache)
        assertEquals("cache", second.searchedBy)
        assertEquals(0, localCalls)
        assertTrue(remoteCalls.isEmpty())
        assertEquals(1, inventory.hostEntry()!!.usedToday)
    }

    @Test
    fun `an out-of-quota host delegates to the next member`() = runBlocking {
        hostKeys = 1
        hostHealthy = 0 // host spent its day
        inventory.report("g1", "Alice", keyCount = 2, healthyKeys = 2, preferFirst = false)

        val outcome = router().search("take on me", masterClientId = null)

        assertTrue(outcome is SearchRouter.Outcome.Served)
        outcome as SearchRouter.Outcome.Served
        assertEquals("Alice", outcome.searchedBy)
        assertFalse(outcome.searchedByHost)
        assertEquals(listOf("g1" to "take on me"), remoteCalls)
        assertEquals(1, inventory.entry("g1")!!.usedToday)
        assertEquals(0, inventory.hostEntry()!!.usedToday)
    }

    @Test
    fun `the master's preferFirst keys are spent before the host's`() = runBlocking {
        hostKeys = 1
        hostHealthy = 1
        inventory.report("g1", "Master Phone", keyCount = 1, healthyKeys = 1, preferFirst = true)

        val outcome = router().search("hello", masterClientId = "g1")

        assertTrue(outcome is SearchRouter.Outcome.Served)
        outcome as SearchRouter.Outcome.Served
        assertEquals("Master Phone", outcome.searchedBy)
        assertEquals(listOf("g1" to "hello"), remoteCalls)
        assertEquals(0, inventory.hostEntry()!!.usedToday)
    }

    @Test
    fun `a dozing member times out and the next one serves`() = runBlocking {
        hostKeys = 0
        hostHealthy = 0
        inventory.report("g1", "Sleepy", keyCount = 1, healthyKeys = 1, preferFirst = false)
        inventory.report("g2", "Awake", keyCount = 1, healthyKeys = 1, preferFirst = false)
        remoteBehaviour = { guestId, _ ->
            if (guestId == "g1") awaitCancellation() else listOf(video("awake"))
        }

        val outcome = router(remoteTimeoutMs = 100).search("rolling in the deep", null)

        assertTrue(outcome is SearchRouter.Outcome.Served)
        outcome as SearchRouter.Outcome.Served
        assertEquals("Awake", outcome.searchedBy)
        assertEquals(listOf("g1" to "rolling in the deep", "g2" to "rolling in the deep"), remoteCalls)
        // The sleeper is on cooldown, not condemned: its keys are still healthy.
        assertTrue(inventory.entry("g1")!!.unavailableUntilMs > clock)
        assertEquals(1, inventory.entry("g1")!!.healthyKeys)
    }

    @Test
    fun `a quota verdict from a member empties it and the room moves on`() = runBlocking {
        hostKeys = 0
        hostHealthy = 0
        inventory.report("g1", "Full", keyCount = 1, healthyKeys = 1, preferFirst = false)
        inventory.report("g2", "Fresh", keyCount = 1, healthyKeys = 1, preferFirst = false)
        remoteBehaviour = { guestId, _ ->
            if (guestId == "g1") {
                throw IOException("The request cannot be completed because you have exceeded your quota.")
            }
            listOf(video("fresh"))
        }

        val outcome = router().search("yellow submarine", null)

        assertTrue(outcome is SearchRouter.Outcome.Served)
        assertEquals(0, inventory.entry("g1")!!.healthyKeys)
        assertEquals("Fresh", (outcome as SearchRouter.Outcome.Served).searchedBy)
    }

    @Test
    fun `a failed host search falls through to the members`() = runBlocking {
        hostKeys = 1
        hostHealthy = 1
        inventory.report("g1", "Alice", keyCount = 1, healthyKeys = 1, preferFirst = false)
        localBehaviour = { throw IOException("host network is down") }

        val outcome = router().search("bohemian rhapsody", null)

        assertTrue(outcome is SearchRouter.Outcome.Served)
        assertEquals("Alice", (outcome as SearchRouter.Outcome.Served).searchedBy)
    }

    @Test
    fun `nobody with capacity reports the reset instead of an empty list`() = runBlocking {
        hostKeys = 1
        hostHealthy = 0
        inventory.report("g1", "Alice", keyCount = 1, healthyKeys = 0, preferFirst = false)

        val outcome = router().search("any song at all", null)

        assertTrue(outcome is SearchRouter.Outcome.Exhausted)
        val error = (outcome as SearchRouter.Outcome.Exhausted).error
        assertTrue("got: $error", error.contains("out of YouTube quota"))
        assertTrue("got: $error", error.contains("Pacific time"))
        assertEquals(0, localCalls)
        assertTrue(remoteCalls.isEmpty())
    }

    @Test
    fun `identical in-flight queries share one execution`() = runBlocking {
        hostKeys = 0
        hostHealthy = 0
        inventory.report("g1", "Alice", keyCount = 1, healthyKeys = 1, preferFirst = false)
        val gate = CompletableDeferred<Unit>()
        remoteBehaviour = { _, _ -> gate.await(); listOf(video("shared")) }

        // ONE router instance — coalescing lives in its inFlight map, so a second
        // router() call would be a separate leader executing its own API call.
        // Unconfined then starts each search synchronously on this thread until its
        // first suspension, so the leader is provably registered on the gate before
        // the second call looks for it — no dispatcher-ordering luck involved.
        val shared = router()
        val first = async(Dispatchers.Unconfined) { shared.search("bohemian rhapsody", null) }
        val second = async(Dispatchers.Unconfined) { shared.search("Bohemian   Rhapsody", null) }
        gate.complete(Unit)
        val results = listOf(first.await(), second.await())

        assertEquals(1, remoteCalls.size)
        results.forEach {
            assertTrue(it is SearchRouter.Outcome.Served)
            assertEquals("Alice", (it as SearchRouter.Outcome.Served).searchedBy)
        }
        assertEquals(1, inventory.entry("g1")!!.usedToday)
    }

    @Test
    fun `a pasted link resolves locally with no quota and no cache entry`() = runBlocking {
        hostKeys = 1
        hostHealthy = 1
        // The router short-circuits links before it refreshes the host entry, so the
        // inventory needs the entry created here for the usedToday assertion below.
        inventory.refreshHost(1, 1)

        val outcome = router().search("dQw4w9WgXcQ", null)

        assertTrue(outcome is SearchRouter.Outcome.Served)
        outcome as SearchRouter.Outcome.Served
        assertEquals("link", outcome.searchedBy)
        assertEquals(1, localCalls)
        assertEquals(0, inventory.hostEntry()!!.usedToday)
        assertTrue(storage.keys().isEmpty())
    }

    @Test
    fun `a stale cache entry is served when the room is out of quota`() = runBlocking {
        // Answer once, then let the fresh window lapse while everyone runs dry.
        hostKeys = 1
        hostHealthy = 1
        assertTrue(router().search("stale song", null) is SearchRouter.Outcome.Served)
        clock += SearchResultCache.FRESH_MS + 1
        hostHealthy = 0

        val outcome = router().search("stale song", null)

        assertTrue("stale beats an error at a party", outcome is SearchRouter.Outcome.Served)
        outcome as SearchRouter.Outcome.Served
        assertTrue(outcome.fromCache)
        assertEquals("cache", outcome.searchedBy)
        assertEquals(listOf(video("host")), outcome.songs)
    }

    @Test
    fun `cached payloads survive a round trip through the storage`() {
        val songs = listOf(video("one"), video("two"))
        val payload = SearchRouter.encodeCached(songs)
        assertEquals(songs, SearchRouter.decodeCached(payload))
        assertEquals(emptyList<Song>(), SearchRouter.decodeCached("1|not json"))
        assertEquals(emptyList<Song>(), SearchRouter.decodeCached(""))
    }

    private fun video(id: String) = Song(
        videoId = "v$id".take(11).padEnd(11, '0'),
        title = "Song $id",
        channel = "Channel",
        thumbnailUrl = "",
        // Pinned: Song's default is System.currentTimeMillis(), and a cached song
        // keeps the millisecond it was created with — comparing it against a fixture
        // built later in the same test then fails whenever the clock ticks between.
        addedAt = 0L,
    )

    private class MemoryStorage : SearchResultCache.Storage {
        private val files = LinkedHashMap<String, String>()
        override fun read(key: String): String? = files[key]
        override fun write(key: String, payload: String) { files[key] = payload }
        override fun delete(key: String) { files.remove(key) }
        override fun keys(): List<String> = files.keys.toList()
    }
}
