package com.openkaraoke.network

import kotlin.random.Random

/**
 * How long to wait before trying the host again.
 *
 * Exponential backoff with jitter: 400 ms, 800 ms, 1.6 s … capped at 8 s, and each
 * delay is scattered by ±25 %. Two things this buys, both learned the hard way:
 *
 *  * **Jitter** matters because every guest in the room reconnects at the same instant
 *    when the router hiccups. Without jitter, twelve phones retry in lock-step forever,
 *    colliding on the host's accept queue. With it they spread out and one gets through
 *    on the first pass.
 *  * **A cap** matters because the party is not over: someone who walks back into range
 *    after two minutes should be reconnected within eight seconds, not two hours, which
 *    is where un-capped exponential backoff lands.
 *
 * Pure logic (randomness injected) so it is testable and so tests are deterministic.
 */
class ReconnectPolicy(
    private val baseMs: Long = 400L,
    private val maxMs: Long = 8_000L,
    private val jitter: Double = 0.25,
    private val maxAttempts: Int = 0, // 0 = keep trying forever
) {

    /** 1-based attempt number → delay in milliseconds. */
    fun delayMs(attempt: Int, random: Random = Random.Default): Long {
        val step = (attempt - 1).coerceIn(0, 20)
        // Shifting can overflow for large attempts; clamp the exponent first.
        val raw = baseMs.toDouble() * Math.pow(2.0, step.toDouble())
        val capped = raw.coerceAtMost(maxMs.toDouble())
        val spread = capped * jitter
        val jittered = capped + (random.nextDouble() * 2.0 - 1.0) * spread
        return jittered.toLong().coerceIn(50L, maxMs + 50L)
    }

    fun shouldGiveUp(attempt: Int): Boolean = maxAttempts > 0 && attempt >= maxAttempts

    /** Short human line for the guest UI: "Reconnecting · attempt 3, retrying in 3s". */
    fun statusLine(attempt: Int, delayMs: Long = delayMs(attempt)): String =
        "Reconnecting… attempt $attempt, retrying in ${(delayMs / 1000).coerceAtLeast(1)}s"
}
