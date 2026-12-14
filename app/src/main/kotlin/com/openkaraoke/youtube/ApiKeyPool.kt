package com.openkaraoke.youtube

import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/**
 * Several YouTube Data API keys, used in rotation with failure memory.
 *
 * Why more than one: the free quota is **10 000 units per key per day**, and a search
 * costs 100 units — 100 searches. In a real party that runs out mid-evening, and the
 * failure ("quota exceeded") is indistinguishable from "no results" in the UI. Two or
 * three keys from different Google accounts make a night comfortable.
 *
 * Behaviour:
 *  - keys are tried in order of *least recently failed*, not insertion order, so one
 *    dead key does not slow every search;
 *  - a key that reports quota exhaustion is parked until local midnight (the Pacific
 *    reset time is close enough that being early is harmless — it just tries again);
 *  - a key that is rejected as invalid is parked for a long time instead;
 *  - other errors (transient 5xx, timeouts) do not park the key: the next one is tried
 *    and the healthy one stays in rotation.
 *
 * Pure logic; the network call is injected by [YouTubeApi].
 */
class ApiKeyPool(keys: List<String> = emptyList()) {

    enum class State { HEALTHY, EXHAUSTED, INVALID }

    private class Entry(val key: String) {
        @Volatile var state: State = State.HEALTHY
        @Volatile var pausedUntilMs: Long = 0
        @Volatile var lastUsedMs: Long = 0
        /** Set when the key worked, cleared when it failed: drives ordering. */
        @Volatile var lastFailedMs: Long = 0
    }

    private val entries = ArrayList<Entry>()
    private val cursor = AtomicInteger(0)
    private val lock = Any()

    init {
        keys.map { it.trim() }
            .filter { it.isNotEmpty() && it.length >= MIN_KEY_LENGTH }
            .distinct()
            .forEach { entries.add(Entry(it)) }
    }

    val size: Int get() = synchronized(lock) { entries.size }
    fun isEmpty(): Boolean = size == 0

    /** Adds a key (no-op when it is already known). Returns true when it was added. */
    fun add(key: String): Boolean = synchronized(lock) {
        val cleaned = key.trim()
        if (cleaned.length < MIN_KEY_LENGTH) return false
        if (entries.any { it.key == cleaned }) return false
        entries.add(Entry(cleaned))
        true
    }

    fun remove(key: String): Boolean = synchronized(lock) {
        entries.removeAll { it.key == key.trim() }
    }

    fun keys(): List<String> = synchronized(lock) { entries.map { it.key } }

    /**
     * Keys worth trying right now, best first: healthy before paused, then the ones that
     * have failed least recently, then oldest-used so the load is spread.
     */
    fun ordered(nowMs: Long): List<String> = synchronized(lock) {
        entries
            .filter { it.state == State.HEALTHY || it.pausedUntilMs <= nowMs }
            .sortedWith(
                compareBy<Entry> { if (it.state == State.HEALTHY) 0 else 1 }
                    .thenBy { it.lastFailedMs }
                    .thenBy { it.lastUsedMs }
            )
            .map { it.key }
    }

    fun markUsed(key: String, nowMs: Long) {
        synchronized(lock) { entries.firstOrNull { it.key == key } }?.lastUsedMs = nowMs
    }

    fun markFailed(key: String, state: State, nowMs: Long, pauseMs: Long) {
        val entry = synchronized(lock) { entries.firstOrNull { it.key == key } } ?: return
        entry.state = state
        entry.lastFailedMs = nowMs
        entry.pausedUntilMs = nowMs + pauseMs
    }

    fun markHealthy(key: String) {
        val entry = synchronized(lock) { entries.firstOrNull { it.key == key } } ?: return
        entry.state = State.HEALTHY
        entry.pausedUntilMs = 0
    }

    /** Short, non-reversible label for the UI. Never show a full API key on screen. */
    fun label(key: String): String {
        if (key.length <= 8) return "••••"
        return "${key.take(4)}…${key.takeLast(4)}"
    }

    fun fingerprint(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.trim().toByteArray())
        return digest.take(4).joinToString("") { "%02x".format(it) }
    }

    /** Status rows for the settings screen. */
    data class KeyStatus(val label: String, val state: State, val pausedUntilMs: Long)

    fun statuses(nowMs: Long): List<KeyStatus> = synchronized(lock) {
        entries.map { entry ->
            KeyStatus(
                label = label(entry.key),
                state = if (entry.state != State.HEALTHY && entry.pausedUntilMs <= nowMs) {
                    // The pause has expired; it will be retried by ordered().
                    State.HEALTHY
                } else {
                    entry.state
                },
                pausedUntilMs = entry.pausedUntilMs
            )
        }
    }

    companion object {
        /** Google keys are ~39 chars; anything shorter is a typo. */
        const val MIN_KEY_LENGTH = 20

        /** Quota is daily; park until a little past local midnight. */
        const val QUOTA_PAUSE_MS = 6 * 60 * 60 * 1000L

        /** A rejected key is probably rejected forever. */
        const val INVALID_PAUSE_MS = 24 * 60 * 60 * 1000L

        /** Detects quota exhaustion in the Data API's error payload. */
        fun isQuotaError(message: String?): Boolean {
            if (message.isNullOrBlank()) return false
            val lower = message.lowercase()
            return lower.contains("quota") || lower.contains("dailyLimitExceeded".lowercase()) ||
                lower.contains("rateLimitExceeded".lowercase())
        }

        fun isInvalidKeyError(message: String?): Boolean {
            if (message.isNullOrBlank()) return false
            val lower = message.lowercase()
            return lower.contains("api key not valid") ||
                lower.contains("keyinvalid") ||
                lower.contains("bad request") && lower.contains("key") ||
                lower.contains("api_key_invalid")
        }
    }
}
