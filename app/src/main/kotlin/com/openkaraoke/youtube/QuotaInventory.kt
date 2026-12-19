package com.openkaraoke.youtube

import com.openkaraoke.model.YouTubeQuota
import java.util.Calendar
import java.util.TimeZone

/**
 * The room's shared YouTube capacity: who can still run a search, and in what order
 * the router should spend them.
 *
 * Why this exists: one phone's key pool runs out mid-party (100 searches per key,
 * per day) and every other phone in the room may hold keys that go unused. The host
 * keeps this inventory, members report their key counts with [report], and the
 * router walks [order] — host first (the room owner's quota is the default spend),
 * then the master's phone if it asked to be preferred, then whoever has the most
 * searches left.
 *
 * Accounting rules, all deliberate:
 *  - the host is the single bookkeeper: [recordServed] is the only writer of
 *    [Entry.usedToday], so two phones can never disagree about what has been spent;
 *  - capacity is an *estimate* (YouTube does not expose a remaining-quota API):
 *    `keyCount × `[SEARCHES_PER_KEY], with real exhaustion arriving as a failed
 *    search — [markQuotaExhausted] — which is ground truth and overrides it;
 *  - counters reset at YouTube's own reset time, midnight Pacific — see
 *    [nextResetMs] — early or late by an hour for half the planet, harmless:
 *    an early retry just spends a real 403 and gets parked again.
 *
 * Pure JVM (java.util.Calendar + injectable clock) so every rule is unit-tested on
 * the CI host.
 */
class QuotaInventory(private val nowMs: () -> Long = System::currentTimeMillis) {

    /**
     * One phone's entry. The host is an entry too ([HOST_ID]), reported by the
     * router itself from its own pool before every search.
     */
    class Entry(
        val guestId: String,
        var name: String,
        val isHost: Boolean,
    ) {
        var keyCount: Int = 0
            internal set
        var healthyKeys: Int = 0
            internal set
        var usedToday: Int = 0
            internal set
        /** The master's "use my own keys first" choice; only meaningful for the master. */
        var preferFirst: Boolean = false
            internal set
        /** Circuit breaker: skip this member until then (timeout / transient failure). */
        @Volatile
        var unavailableUntilMs: Long = 0
        /** Join/report order — the stable tie-break so selection never jitters. */
        var seq: Int = 0
            internal set

        /** The day's theoretical budget: every key, full 100 searches each. */
        val capacity: Int get() = keyCount * SEARCHES_PER_KEY

        /**
         * Searches this phone can still serve: the *healthy* keys' budget minus what
         * the room has already spent through them. A key the API parked as exhausted
         * contributes nothing — the estimate never claims capacity that returns 403.
         */
        val remaining: Int get() = (healthyKeys * SEARCHES_PER_KEY - usedToday).coerceAtLeast(0)

        /** True when this phone could answer a search right now. */
        fun canServe(now: Long): Boolean =
            healthyKeys > 0 && remaining > 0 && unavailableUntilMs <= now

        fun snapshot(now: Long): YouTubeQuota = YouTubeQuota(
            guestId = guestId,
            name = name,
            keyCount = keyCount,
            remaining = remaining,
            available = canServe(now),
        )
    }

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private var nextSeq = 0

    /** The host's own capacity, refreshed by the router from its pool each search. */
    fun refreshHost(keyCount: Int, healthyKeys: Int) = synchronized(lock) {
        val host = entries.getOrPut(HOST_ID) { Entry(HOST_ID, "Host", isHost = true).also { it.seq = nextSeq++ } }
        host.keyCount = keyCount
        host.healthyKeys = healthyKeys
    }

    /** A member's capacity report (join, key-settings change, post-execution update). */
    fun report(guestId: String, name: String, keyCount: Int, healthyKeys: Int, preferFirst: Boolean) {
        if (guestId.isBlank()) return
        synchronized(lock) {
            val entry = entries.getOrPut(guestId) {
                Entry(guestId, name.ifBlank { "Guest" }, isHost = false).also { it.seq = nextSeq++ }
            }
            entry.keyCount = keyCount
            entry.healthyKeys = healthyKeys
            entry.preferFirst = preferFirst
            if (name.isNotBlank()) entry.name = name
        }
    }

    /** A member left the room: its capacity leaves with it. */
    fun remove(guestId: String) = synchronized(lock) { entries.remove(guestId) }

    /** Book one served search against [guestId]'s daily capacity. */
    fun recordServed(guestId: String) = synchronized(lock) {
        entries[guestId]?.let { it.usedToday += 1 }
    }

    /** A delegated search timed out or failed transiently: skip this member for a while. */
    fun markUnavailable(guestId: String, untilMs: Long) = synchronized(lock) {
        entries[guestId]?.unavailableUntilMs = untilMs
    }

    /** The member's keys really are out (a quota error came back): capacity is zero. */
    fun markQuotaExhausted(guestId: String) = synchronized(lock) {
        entries[guestId]?.let {
            it.healthyKeys = 0
            it.unavailableUntilMs = 0
        }
    }

    /**
     * Roll every counter at YouTube's daily reset (midnight Pacific) and give
     * exhausted members their keys back. Called before each search and before each
     * snapshot — cheap enough to be the only clock this class needs.
     */
    fun tick() {
        val now = nowMs()
        synchronized(lock) { tickLocked(now) }
    }

    /**
     * Execution order for the router: host first, then the master's phone when it
     * asked to spend its own keys first, then everyone else by most searches left.
     * Members that cannot serve (no keys, out of quota, on a cooldown) are absent.
     */
    fun order(masterClientId: String?, now: Long = nowMs()): List<Entry> = synchronized(lock) {
        tickLocked(now)
        val serving = entries.values.filter { it.canServe(now) }
        val result = ArrayList<Entry>(serving.size)

        val master = masterClientId?.let { id -> entries[id]?.takeIf { it.preferFirst && it in serving } }
        if (master != null) result += master

        val host = entries[HOST_ID]
        if (host != null && host in serving && host !in result) result += host

        serving
            .filter { it !in result }
            .sortedWith(compareByDescending<Entry> { it.remaining }.thenBy { it.seq })
            .forEach { result += it }
        result
    }

    /** Broadcast view for every phone's UI. */
    fun snapshot(): List<YouTubeQuota> {
        val now = nowMs()
        val view = synchronized(lock) {
            tickLocked(now)
            entries.values.map { it.snapshot(now) }
        }
        return view
    }

    fun hostEntry(): Entry? = synchronized(lock) { entries[HOST_ID] }

    fun entry(guestId: String): Entry? = synchronized(lock) { entries[guestId] }

    // --- clock -----------------------------------------------------------------------------

    private var lastResetAt: Long = 0

    init {
        lastResetAt = nextResetMs(nowMs())
    }

    private fun tickLocked(now: Long) {
        if (now < lastResetAt) return
        lastResetAt = nextResetMs(now)
        entries.values.forEach { entry ->
            entry.usedToday = 0
            entry.unavailableUntilMs = 0
            if (entry.keyCount > 0) entry.healthyKeys = entry.keyCount
        }
    }

    companion object {
        /** One search = 100 units of a key's daily 10 000. */
        const val SEARCHES_PER_KEY = 100

        /** The host's inventory key. */
        const val HOST_ID = ""

        /** YouTube resets quotas at midnight Pacific — DST handled by the zone. */
        private const val RESET_ZONE = "America/Los_Angeles"

        /** The next midnight Pacific strictly after [nowMs]. */
        fun nextResetMs(nowMs: Long): Long {
            val cal = Calendar.getInstance(TimeZone.getTimeZone(RESET_ZONE)).apply {
                timeInMillis = nowMs
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis
        }

        /** Local time string ("23:41") of the next reset, for the exhausted-room message. */
        fun resetLabel(nowMs: Long): String {
            val cal = Calendar.getInstance(TimeZone.getTimeZone(RESET_ZONE)).apply {
                timeInMillis = nextResetMs(nowMs)
            }
            return "%02d:%02d".format(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
        }
    }
}
