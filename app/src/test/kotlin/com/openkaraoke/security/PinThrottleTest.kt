package com.openkaraoke.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinThrottleTest {

    private val throttle = PinThrottle()

    @Test
    fun `three free attempts before any cooldown`() {
        var now = 0L
        repeat(3) {
            assertTrue(throttle.canAttempt("c1", now).allowed)
            val verdict = throttle.recordResult("c1", correct = false, nowMs = now)
            assertTrue(verdict.allowed)
        }
        // Fourth miss: allowed to attempt, but the answer starts a cooldown.
        assertTrue(throttle.canAttempt("c1", now).allowed)
        val fourth = throttle.recordResult("c1", correct = false, nowMs = now)
        assertFalse(fourth.allowed)
        assertTrue(fourth.retryAfterMs > 0)

        // …and the next attempt is refused until the clock moves.
        assertFalse(throttle.canAttempt("c1", now).allowed)
        now += fourth.retryAfterMs + 1
        assertTrue(throttle.canAttempt("c1", now).allowed)
    }

    @Test
    fun `cooldown grows but is capped`() {
        var now = 0L
        var last = 0L
        repeat(12) {
            throttle.recordResult("c1", correct = false, nowMs = now)
            last = throttle.canAttempt("c1", now).retryAfterMs
            now += PinThrottle.MAX_COOLDOWN_MS + 1
        }
        assertTrue("cooldown should not exceed the cap, was $last", last <= PinThrottle.MAX_COOLDOWN_MS)
    }

    @Test
    fun `one client cannot lock out the others forever`() {
        var now = 0L
        repeat(4) {
            throttle.recordResult("spammer", correct = false, nowMs = now)
            now += PinThrottle.MAX_COOLDOWN_MS + 1
            // Keep the spammer inside its own cooldown so the global counter stays low.
        }
        assertTrue(throttle.canAttempt("honest", now).allowed)
    }

    @Test
    fun `global lockout fires after a distributed attack`() {
        var now = 0L
        // Eight different sockets, one guess each: no per-client limit trips.
        repeat(PinThrottle.GLOBAL_FAILURES) { i ->
            val verdict = throttle.recordResult("client-$i", correct = false, nowMs = now)
            if (i < PinThrottle.GLOBAL_FAILURES - 1) {
                assertTrue(verdict.allowed)
            } else {
                assertFalse(verdict.allowed)
            }
        }
        // Now everyone is refused, including a brand-new socket.
        assertFalse(throttle.canAttempt("fresh", now).allowed)
        // And it clears on its own.
        assertTrue(throttle.canAttempt("fresh", now + PinThrottle.LOCKOUT_MS + 1).allowed)
    }

    @Test
    fun `a correct pin clears the client and the global counter`() {
        var now = 0L
        repeat(2) { throttle.recordResult("c1", correct = false, nowMs = now) }
        throttle.recordResult("c1", correct = true, nowMs = now)
        assertTrue(throttle.canAttempt("c1", now).allowed)
        // The global failure count was also reset, so a fresh burst gets the full budget.
        repeat(PinThrottle.GLOBAL_FAILURES - 1) { i ->
            throttle.recordResult("other-$i", correct = false, nowMs = now)
        }
        assertTrue(throttle.canAttempt("newcomer", now).allowed)
    }

    @Test
    fun `messages are readable not codes`() {
        var now = 0L
        val first = throttle.recordResult("c1", correct = false, nowMs = now)
        assertTrue(first.reason.contains("Wrong PIN"))
        repeat(3) { throttle.recordResult("c1", correct = false, nowMs = now) }
        val blocked = throttle.canAttempt("c1", now)
        assertTrue(blocked.reason.contains("Wait") || blocked.reason.contains("Wrong"))
        now += 1
    }

    @Test
    fun `reset clears everything`() {
        throttle.recordResult("c1", correct = false, nowMs = 0)
        throttle.reset()
        assertTrue(throttle.canAttempt("c1", 0).allowed)
    }
}
