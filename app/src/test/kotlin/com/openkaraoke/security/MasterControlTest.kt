package com.openkaraoke.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MasterControlTest {

    private val control = MasterControl(grantTtlMs = 1_000)

    @Test
    fun `nobody holds it at the start`() {
        assertNull(control.current(0))
        assertFalse(control.isHolder("c1", 0))
        assertFalse(control.checkTransport("c1", 0).allowed)
    }

    @Test
    fun `a grant lets exactly one socket drive the room`() {
        control.grant(clientId = "c1", guestId = "g1", guestName = "Alice", nowMs = 0)
        assertTrue(control.isHolder("c1", 1))
        assertTrue(control.checkTransport("c1", 1).allowed)

        val other = control.checkTransport("c2", 1)
        assertFalse(other.allowed)
        // The refusal names the holder, so the guest knows who to ask.
        assertTrue(other.reason.contains("Alice"))
    }

    @Test
    fun `a new grant supersedes the previous holder`() {
        control.grant("c1", "g1", "Alice", nowMs = 0)
        control.grant("c2", "g2", "Bob", nowMs = 10)
        assertFalse(control.isHolder("c1", 20))
        assertTrue(control.isHolder("c2", 20))
        assertEquals("Bob", control.current(20)?.guestName)
    }

    @Test
    fun `a dropped socket loses the grant immediately`() {
        control.grant("c1", "g1", "Alice", nowMs = 0)
        control.onClientGone("c1")
        assertNull(control.current(1))
        assertFalse(control.checkTransport("c1", 1).allowed)
        // A reconnect on a new socket must re-enter the PIN.
        assertFalse(control.isHolder("c1-reconnected", 2))
    }

    @Test
    fun `removing someone else's socket leaves the grant alone`() {
        control.grant("c1", "g1", "Alice", nowMs = 0)
        control.onClientGone("c2")
        assertTrue(control.isHolder("c1", 1))
    }

    @Test
    fun `release is idempotent and only by the holder`() {
        control.grant("c1", "g1", "Alice", nowMs = 0)
        assertFalse(control.release("c2"))
        assertTrue(control.release("c1"))
        assertFalse(control.release("c1"))
        assertNull(control.current(1))
    }

    @Test
    fun `a grant expires on its own`() {
        control.grant("c1", "g1", "Alice", nowMs = 0)
        assertNotNull(control.current(999))
        assertNull(control.current(1_000))
        assertFalse(control.checkTransport("c1", 1_000).allowed)
    }

    @Test
    fun `revoke clears everything at once`() {
        control.grant("c1", "g1", "Alice", nowMs = 0)
        control.revoke()
        assertNull(control.current(0))
        assertFalse(control.checkTransport("c1", 0).allowed)
    }

    @Test
    fun `the refusal tells a guest how to get control`() {
        val decision = control.checkTransport("c1", 0)
        assertFalse(decision.allowed)
        assertTrue(decision.reason.contains("PIN"))
    }

    @Test
    fun `the default lifetime spans a party but not a day`() {
        assertTrue(MasterControl.DEFAULT_TTL_MS >= 4 * 60 * 60 * 1000L)
        assertTrue(MasterControl.DEFAULT_TTL_MS <= 24 * 60 * 60 * 1000L)
    }
}
