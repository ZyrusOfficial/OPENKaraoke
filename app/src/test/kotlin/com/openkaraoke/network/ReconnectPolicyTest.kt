package com.openkaraoke.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ReconnectPolicyTest {

    private val policy = ReconnectPolicy()

    @Test
    fun `first retry is quick`() {
        val delay = policy.delayMs(1, Random(1))
        assertTrue("was $delay", delay in 250..550)
    }

    @Test
    fun `delays grow with the attempt number`() {
        val early = policy.delayMs(1, Random(7))
        val mid = policy.delayMs(3, Random(7))
        val late = policy.delayMs(5, Random(7))
        assertTrue(mid > early)
        assertTrue(late > mid)
    }

    @Test
    fun `the cap holds even for absurd attempt numbers`() {
        listOf(10, 40, 1_000, Int.MAX_VALUE).forEach { attempt ->
            val delay = policy.delayMs(attempt, Random(3))
            assertTrue("attempt $attempt gave $delay", delay <= 8_050)
        }
    }

    @Test
    fun `jitter spreads twelve phones that all retry at once`() {
        // Same attempt number, different random sources: the delays must not be identical.
        val delays = (0 until 12).map { seed -> policy.delayMs(4, Random(seed)) }.toSet()
        assertTrue("all delays were identical: $delays", delays.size > 6)
    }

    @Test
    fun `every delay stays positive`() {
        (1..30).forEach { attempt ->
            (0 until 20).forEach { seed ->
                assertTrue(policy.delayMs(attempt, Random(seed)) > 0)
            }
        }
    }

    @Test
    fun `attempt numbers below one do not throw`() {
        assertTrue(policy.delayMs(0) > 0)
        assertTrue(policy.delayMs(-5) > 0)
    }

    @Test
    fun `a bounded policy gives up but the default does not`() {
        val bounded = ReconnectPolicy(maxAttempts = 3)
        assertFalse(bounded.shouldGiveUp(1))
        assertFalse(bounded.shouldGiveUp(2))
        assertTrue(bounded.shouldGiveUp(3))
        assertFalse(policy.shouldGiveUp(10_000))
    }

    @Test
    fun `status line is readable`() {
        val line = policy.statusLine(3, delayMs = 2_000)
        assertTrue(line.contains("attempt 3"))
        assertTrue(line.contains("2s"))
    }

    @Test
    fun `doubling is exact when the jitter is switched off`() {
        val steady = ReconnectPolicy(jitter = 0.0)
        assertEquals(400L, steady.delayMs(1))
        assertEquals(800L, steady.delayMs(2))
        assertEquals(1_600L, steady.delayMs(3))
        assertEquals(8_000L, steady.delayMs(9))
    }

    @Test
    fun `jitter stays within the documented band`() {
        (1..6).forEach { attempt ->
            val steady = ReconnectPolicy(jitter = 0.0).delayMs(attempt)
            val lo = (steady * 0.75).toLong()
            val hi = (steady * 1.25).toLong()
            (0 until 40).forEach { seed ->
                val delay = policy.delayMs(attempt, Random(seed))
                assertTrue("attempt $attempt seed $seed -> $delay outside $lo..$hi", delay in lo..hi)
            }
        }
    }
}
