package com.openkaraoke.youtube

import com.openkaraoke.model.Song
import com.openkaraoke.network.NetworkProtocol
import com.openkaraoke.security.MasterSearchPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer

/**
 * Host-side YouTube search router: cache first, then the room's key inventory.
 *
 * Every phone's YouTube search ends up here — the host's own search bar and each
 * guest's `SearchSongs` — and the answer comes back through one of three doors:
 *
 *  1. **cache** — the same query was answered recently; no quota is spent at all.
 *     This is the party's most common case: five people type "bohemian" within a
 *     minute, one API call serves all five (and identical in-flight queries share
 *     the single call already running — [search] coalesces them).
 *  2. **the host's keys** — the default spender: while the host has capacity it is
 *     always first in [QuotaInventory.order].
 *  3. **a member's keys** — host out (or failing): the query is delegated with
 *     `ExecuteSearch` to the next phone with capacity, timed out, and retried on
 *     the following member. A member that times out gets a short cooldown; one that
 *     returns a quota error is marked empty until the daily reset.
 *
 * When nobody can serve, the outcome says so with the reset time instead of an
 * empty list that would look like "no karaoke for that song".
 *
 * The network edges are injected: [executeLocal] runs on this phone's own
 * [YouTubeApi], [executeRemote] sends the delegation and suspends until the member
 * answers (the router bounds it with [REMOTE_TIMEOUT_MS]). Pure orchestration — no
 * Android, no sockets — so the whole ladder is unit-tested on the CI host.
 */
class SearchRouter(
    private val cache: SearchResultCache,
    private val inventory: QuotaInventory,
    private val hostKeyCount: () -> Int,
    private val hostHealthyKeys: () -> Int,
    private val executeLocal: suspend (query: String) -> List<Song>,
    private val executeRemote: suspend (guestId: String, query: String) -> List<Song>,
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** Injectable so tests do not wait out the real 10-second member timeout. */
    private val remoteTimeoutMs: Long = REMOTE_TIMEOUT_MS,
) {

    sealed class Outcome {
        /** The answer, who produced it, and whether the cache served it. */
        data class Served(
            val songs: List<Song>,
            val searchedBy: String,
            val searchedByHost: Boolean,
            val fromCache: Boolean = false,
        ) : Outcome()

        /** Nobody in the room can run this search right now. */
        data class Exhausted(val error: String) : Outcome()
    }

    /** Searches answered (cache hits included) — tests and the host console read this. */
    var servedCount: Int = 0
        private set
    var cacheHits: Int = 0
        private set

    private val inFlight = HashMap<String, CompletableDeferred<Outcome>>()
    private val lock = Any()

    /**
     * Answer [query] for the room. Concurrent identical queries share one execution:
     * the first caller runs it, everyone else awaits the same result.
     */
    suspend fun search(query: String, masterClientId: String?): Outcome {
        val key = SearchRanker.fold(query)
        lateinit var deferred: CompletableDeferred<Outcome>
        var leader = false
        synchronized(lock) {
            val existing = inFlight[key]
            if (existing != null) {
                deferred = existing
            } else {
                deferred = CompletableDeferred()
                inFlight[key] = deferred
                leader = true
            }
        }
        if (!leader) return deferred.await()

        val outcome = try {
            runSearch(query, masterClientId)
        } catch (e: CancellationException) {
            deferred.complete(Outcome.Exhausted("Search cancelled"))
            synchronized(lock) { inFlight.remove(key, deferred) }
            throw e
        } catch (t: Throwable) {
            Outcome.Exhausted(t.message ?: "Search failed")
        }
        deferred.complete(outcome)
        synchronized(lock) { inFlight.remove(key, deferred) }
        return outcome
    }

    private suspend fun runSearch(query: String, masterClientId: String?): Outcome {
        // A pasted link/ID resolves with zero quota — never cached, never counted.
        if (MasterSearchPolicy.isDirectReference(query)) {
            val songs = executeLocal(query)
            return Outcome.Served(songs, searchedBy = "link", searchedByHost = true)
        }

        // The cache answers fresh entries outright; a miss (or a stale entry) falls
        // through to the inventory and rewrites the entry on success.
        cache.get(query)?.let { entry ->
            if (cache.isFresh(entry)) {
                cacheHits += 1
                return Outcome.Served(
                    songs = decodeCached(entry.payload),
                    searchedBy = "cache",
                    searchedByHost = true,
                    fromCache = true,
                )
            }
        }

        val now = nowMs()
        inventory.refreshHost(hostKeyCount(), hostHealthyKeys())
        val candidates = inventory.order(masterClientId, now)
        if (candidates.isEmpty()) {
            return staleOrExhausted(query, now)
        }

        var lastError: String? = null
        for (entry in candidates) {
            val songs = if (entry.isHost) {
                try {
                    executeLocal(query)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    // The host's own pool failed: remember why, move to the members.
                    lastError = t.message ?: "Host search failed"
                    continue
                }
            } else {
                val remote = try {
                    withTimeoutOrNull(remoteTimeoutMs) { executeRemote(entry.guestId, query) }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    // The member answered with an error. A quota verdict is ground
                    // truth about their pool — zero capacity until the reset; anything
                    // else is transient and gets a short cooldown instead.
                    if (ApiKeyPool.isQuotaError(t.message)) {
                        inventory.markQuotaExhausted(entry.guestId)
                    } else {
                        inventory.markUnavailable(entry.guestId, nowMs() + UNAVAILABLE_PAUSE_MS)
                    }
                    lastError = t.message
                    continue
                }
                if (remote == null) {
                    // Timeout: the phone may be dozing. Cooldown, then the next one.
                    inventory.markUnavailable(entry.guestId, nowMs() + UNAVAILABLE_PAUSE_MS)
                    continue
                }
                remote
            }

            // Success: book the quota, store the answer, tell the room who served it.
            inventory.recordServed(entry.guestId)
            cache.put(query, encodeCached(songs), songs.size)
            servedCount += 1
            return Outcome.Served(
                songs = songs,
                searchedBy = entry.name,
                searchedByHost = entry.isHost,
            )
        }

        return staleOrExhausted(query, now, lastError)
    }

    /**
     * The end of the road: no phone could run this search. A stale cache entry beats
     * an empty error at a party — last night's answer to this exact query (bounded by
     * the cache's 24-hour ceiling) is far more useful than "out of quota until
     * midnight" — so the cache gets the final word before the error.
     */
    private fun staleOrExhausted(query: String, now: Long, lastError: String? = null): Outcome {
        cache.get(query)?.let { stale ->
            return Outcome.Served(
                songs = decodeCached(stale.payload),
                searchedBy = "cache",
                searchedByHost = true,
                fromCache = true,
            )
        }
        return Outcome.Exhausted(exhaustedMessage(now, lastError))
    }

    private fun exhaustedMessage(now: Long, lastError: String? = null): String {
        val reset = QuotaInventory.resetLabel(now)
        val base = "The room is out of YouTube quota until $reset (Pacific time)."
        return if (lastError != null) "$base $lastError" else base
    }

    companion object {
        /** A member phone may be dozing; 10 s is generous before trying the next one. */
        const val REMOTE_TIMEOUT_MS = 10_000L

        /** Cooldown after a timeout or transient failure — not a quota verdict. */
        const val UNAVAILABLE_PAUSE_MS = 45_000L

        private const val CACHE_PAYLOAD_VERSION = "1"

        /** Serialize the YouTube half of an answer for [SearchResultCache]. */
        fun encodeCached(songs: List<Song>): String {
            val json = NetworkProtocol.json.encodeToString(ListSerializer(Song.serializer()), songs)
            return "$CACHE_PAYLOAD_VERSION|$json"
        }

        fun decodeCached(payload: String): List<Song> {
            val body = payload.substringAfter('|', missingDelimiterValue = "")
            if (body.isEmpty()) return emptyList()
            return runCatching {
                NetworkProtocol.json.decodeFromString(ListSerializer(Song.serializer()), body)
            }.getOrDefault(emptyList())
        }
    }
}
