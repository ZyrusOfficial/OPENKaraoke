package com.openkaraoke.security

/**
 * Rate limits PIN guesses so a 4-digit code is not brute-forced in seconds.
 *
 * A 10 000-value space is nothing for a script on the same Wi-Fi: at 200 guesses per
 * second it falls in under a minute. Two independent limits stop that:
 *
 *  - **per client**: after [FREE_ATTEMPTS] misses, each further miss costs an
 *    exponentially growing cooldown (capped), so one socket cannot spray guesses;
 *  - **global**: a hard lockout of [LOCKOUT_MS] after [GLOBAL_FAILURES] misses across
 *    all clients, so many sockets cannot combine into a parallel attack either.
 *
 * Successful verification clears the client's counter. Pure logic (no clock, no
 * Android) so [PinThrottleTest] can drive it; callers pass `nowMs`.
 */
class PinThrottle(
    private val freeAttempts: Int = FREE_ATTEMPTS,
    private val globalFailureLimit: Int = GLOBAL_FAILURES,
    private val lockoutMs: Long = LOCKOUT_MS,
    private val baseCooldownMs: Long = BASE_COOLDOWN_MS,
    private val maxCooldownMs: Long = MAX_COOLDOWN_MS,
) {

    data class Verdict(
        val allowed: Boolean,
        /** When the caller must wait before trying again, 0 when allowed. */
        val retryAfterMs: Long = 0,
        val reason: String = "",
    )

    private class ClientState(var failures: Int = 0, var blockedUntil: Long = 0)

    private val clients = HashMap<String, ClientState>()
    private var globalFailures = 0
    private var globalBlockedUntil = 0L

    /**
     * True when a guess *right now* would be considered.
     *
     * Synchronized like the rest: PIN checks arrive on IO threads (the host's message
     * handler) while the settings screen reads state from the main thread.
     */
    fun canAttempt(clientId: String, nowMs: Long): Verdict = synchronized(this) {
        val globalWait = globalBlockedUntil - nowMs
        if (globalWait > 0) {
            return@synchronized Verdict(
                allowed = false,
                retryAfterMs = globalWait,
                reason = "Too many wrong PINs. Try again in ${(globalWait + 999) / 1000}s."
            )
        }
        val state = clients[clientId]
        if (state != null) {
            val wait = state.blockedUntil - nowMs
            if (wait > 0) {
                return@synchronized Verdict(
                    allowed = false,
                    retryAfterMs = wait,
                    reason = "Wrong PIN too often. Wait ${(wait + 999) / 1000}s."
                )
            }
        }
        Verdict(allowed = true)
    }

    /**
     * Records the outcome of a guess that [canAttempt] allowed.
     *
     * @return the updated verdict, so the caller can tell the guest what to do next.
     */
    fun recordResult(clientId: String, correct: Boolean, nowMs: Long): Verdict = synchronized(this) {
        if (correct) {
            clients.remove(clientId)
            globalFailures = 0
            globalBlockedUntil = 0
            return@synchronized Verdict(allowed = true)
        }
        val state = clients.getOrPut(clientId) { ClientState() }
        state.failures++
        globalFailures++

        if (globalFailures >= globalFailureLimit) {
            globalFailures = 0
            globalBlockedUntil = nowMs + lockoutMs
            return@synchronized Verdict(
                allowed = false,
                retryAfterMs = lockoutMs,
                reason = "Wrong PIN too many times. Locked for ${lockoutMs / 1000}s."
            )
        }

        if (state.failures > freeAttempts) {
            val over = state.failures - freeAttempts
            var cooldown = baseCooldownMs shl (over - 1).coerceIn(0, 10)
            if (cooldown <= 0 || cooldown > maxCooldownMs) cooldown = maxCooldownMs
            state.blockedUntil = nowMs + cooldown
            return@synchronized Verdict(
                allowed = false,
                retryAfterMs = cooldown,
                reason = "Wrong PIN. Wait ${(cooldown + 999) / 1000}s before trying again."
            )
        }
        val remaining = freeAttempts - state.failures
        Verdict(
            allowed = true,
            reason = if (remaining > 0) {
                "Wrong PIN. $remaining ${if (remaining == 1) "try" else "tries"} left."
            } else {
                "Wrong PIN."
            }
        )
    }

    fun forget(clientId: String) {
        synchronized(this) { clients.remove(clientId) }
    }

    /** Clears everything, e.g. when a new PIN is created. */
    fun reset() {
        synchronized(this) {
            clients.clear()
            globalFailures = 0
            globalBlockedUntil = 0
        }
    }

    companion object {
        const val FREE_ATTEMPTS = 3
        const val GLOBAL_FAILURES = 8
        const val LOCKOUT_MS = 60_000L
        const val BASE_COOLDOWN_MS = 3_000L
        const val MAX_COOLDOWN_MS = 30_000L
    }
}
