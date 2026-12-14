package com.openkaraoke.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Identity is bound to the socket, not to what a message claims. These cases are the
 * ones that used to let one phone be several singers, or speak as someone else.
 */
class SessionRegistryTest {

    @Test
    fun `a socket resolves to the guest that joined on it`() {
        val registry = SessionRegistry()
        registry.bind("10.0.0.2:5000", guestId = "guest-a", guestName = "Alice", roomToken = "tok")
        assertEquals("guest-a", registry.guestIdFor("10.0.0.2:5000"))
        assertEquals("Alice", registry.sessionFor("10.0.0.2:5000")?.guestName)
    }

    @Test
    fun `a message claiming another guest is not allowed`() {
        val registry = SessionRegistry()
        registry.bind("socket-1", guestId = "guest-a", guestName = "Alice", roomToken = null)
        assertTrue(registry.isClaimAllowed("socket-1", "guest-a"))
        assertFalse(registry.isClaimAllowed("socket-1", "guest-b"))
        assertFalse(registry.isClaimAllowed("socket-2", "guest-a"))
        assertFalse(registry.isClaimAllowed("socket-1", null))
    }

    @Test
    fun `an unjoined socket has no identity`() {
        val registry = SessionRegistry()
        assertNull(registry.guestIdFor("socket-x"))
        assertFalse(registry.isClaimAllowed("socket-x", "guest-a"))
    }

    @Test
    fun `a reconnect on a new socket supersedes the old one`() {
        val registry = SessionRegistry()
        registry.bind("old", guestId = "guest-a", guestName = "Alice", roomToken = null)
        val previous = registry.bind("new", guestId = "guest-a", guestName = "Alice", roomToken = null)
        assertEquals("old", previous)
        assertNull("the stale socket must lose its identity", registry.sessionFor("old"))
        assertEquals("guest-a", registry.guestIdFor("new"))
        assertEquals(1, registry.size())
    }

    @Test
    fun `two different guests coexist`() {
        val registry = SessionRegistry()
        registry.bind("s1", "guest-a", "Alice", null)
        registry.bind("s2", "guest-b", "Bob", null)
        assertEquals(2, registry.size())
        assertEquals("guest-a", registry.guestIdFor("s1"))
        assertEquals("guest-b", registry.guestIdFor("s2"))
    }

    @Test
    fun `unbinding releases the guest id for reuse`() {
        val registry = SessionRegistry()
        registry.bind("s1", "guest-a", "Alice", null)
        assertEquals("guest-a", registry.unbind("s1"))
        assertNull(registry.unbind("s1"))
        assertEquals(0, registry.size())
        // A fresh socket with the same guest id is accepted again (rejoin after leave).
        registry.bind("s2", "guest-a", "Alice", null)
        assertEquals("guest-a", registry.guestIdFor("s2"))
    }

    @Test
    fun `sample rate is clamped to something plausible`() {
        val registry = SessionRegistry()
        registry.bind("s1", "guest-a", "Alice", null, sampleRate = 0)
        registry.updateSampleRate("s1", 96_000)
        assertEquals(48_000, registry.sessionFor("s1")?.sampleRate)
        registry.updateSampleRate("s1", 8_000)
        assertEquals(8_000, registry.sessionFor("s1")?.sampleRate)
    }

    @Test
    fun `blank names become Guest`() {
        val registry = SessionRegistry()
        registry.bind("s1", "guest-a", "   ", null)
        assertEquals("Guest", registry.sessionFor("s1")?.guestName)
    }
}
