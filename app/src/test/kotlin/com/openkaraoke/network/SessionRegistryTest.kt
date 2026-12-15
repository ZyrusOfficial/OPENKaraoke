package com.openkaraoke.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun `identity comes from the socket, never the payload`() {
        val registry = SessionRegistry()
        registry.bind("socket-1", guestId = "guest-a", guestName = "Alice", roomToken = null)
        // A message carrying another guestId cannot borrow that identity: only the
        // socket's own binding answers, which is exactly what the deleted
        // isClaimAllowed() used to be asked.
        assertEquals("guest-a", registry.guestIdFor("socket-1"))
        assertNull(registry.guestIdFor("socket-2"))
        assertNull(registry.sessionFor("socket-2"))
    }

    @Test
    fun `an unjoined socket has no identity`() {
        val registry = SessionRegistry()
        assertNull(registry.guestIdFor("socket-x"))
        assertNull(registry.sessionFor("socket-x"))
    }

    @Test
    fun `a reconnect on a new socket supersedes the old one`() {
        val registry = SessionRegistry()
        registry.bind("old", guestId = "guest-a", guestName = "Alice", roomToken = null)
        val previous = registry.bind("new", guestId = "guest-a", guestName = "Alice", roomToken = null)
        assertEquals("old", previous)
        assertNull("the stale socket must lose its identity", registry.sessionFor("old"))
        assertEquals("guest-a", registry.guestIdFor("new"))
    }

    @Test
    fun `two different guests coexist`() {
        val registry = SessionRegistry()
        registry.bind("s1", "guest-a", "Alice", null)
        registry.bind("s2", "guest-b", "Bob", null)
        assertEquals("guest-a", registry.guestIdFor("s1"))
        assertEquals("guest-b", registry.guestIdFor("s2"))
    }

    @Test
    fun `unbinding releases the guest id for reuse`() {
        val registry = SessionRegistry()
        registry.bind("s1", "guest-a", "Alice", null)
        assertEquals("guest-a", registry.unbind("s1"))
        assertNull(registry.unbind("s1"))
        assertNull(registry.guestIdFor("s1"))
        // A fresh socket with the same guest id is accepted again (rejoin after leave).
        registry.bind("s2", "guest-a", "Alice", null)
        assertEquals("guest-a", registry.guestIdFor("s2"))
    }

    @Test
    fun `blank names become Guest`() {
        val registry = SessionRegistry()
        registry.bind("s1", "guest-a", "   ", null)
        assertEquals("Guest", registry.sessionFor("s1")?.guestName)
    }
}
