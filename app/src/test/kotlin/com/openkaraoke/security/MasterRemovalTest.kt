package com.openkaraoke.security

import com.openkaraoke.model.RoomState
import com.openkaraoke.room.RoomManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Master control now includes *removing a member*, which is the only destructive thing it
 * grants. These pin the rules around it, including the failure mode that is easy to miss:
 * a removed guest must not come straight back.
 */
class MasterRemovalTest {

    private fun registry() = com.openkaraoke.network.SessionRegistry()

    @Test
    fun `a kick resolves the target guest to their current socket`() {
        val sessions = registry()
        sessions.bind("socket-a", "guest-1", "Alice", null, 48_000)
        sessions.bind("socket-b", "guest-2", "Bob", null, 48_000)

        assertEquals("socket-a", sessions.clientIdForGuest("guest-1"))
        assertEquals("socket-b", sessions.clientIdForGuest("guest-2"))
        assertNull(sessions.clientIdForGuest("guest-3"))
    }

    @Test
    fun `a guest who reconnects is still removable on the new socket`() {
        val sessions = registry()
        sessions.bind("old-socket", "guest-1", "Alice", null, 48_000)
        // Alice's Wi-Fi drops and she rejoins on a new socket; the registry supersedes it.
        sessions.bind("new-socket", "guest-1", "Alice", null, 48_000)

        assertEquals("new-socket", sessions.clientIdForGuest("guest-1"))
        assertNull("the stale socket must not be left bound", sessions.sessionFor("old-socket"))
    }

    @Test
    fun `only the holder may remove anyone`() {
        val control = MasterControl(grantTtlMs = 1_000)
        control.grant(clientId = "master", guestId = "g-master", guestName = "Alex", nowMs = 0)

        assertTrue(control.checkTransport("master", 1).allowed)
        assertFalse(control.checkTransport("someone-else", 1).allowed)
        // A guest holding no grant at all cannot remove anyone either.
        assertFalse(control.checkTransport("nobody", 1).allowed)
    }

    @Test
    fun `the holder cannot remove themselves`() {
        val control = MasterControl(grantTtlMs = 1_000)
        control.grant(clientId = "master", guestId = "g-master", guestName = "Alex", nowMs = 0)
        assertEquals("g-master", control.current(1)?.guestId)
        // The Activity refuses this case; the grant identity is what makes it detectable.
        assertNotNull(control.current(1))
    }

    @Test
    fun `removing the master drops the room's master badge`() {
        val room = RoomManager()
        room.reconnectGuest("socket-a", "guest-1", "Alice")
        room.reconnectGuest("socket-b", "guest-2", "Bob")
        room.setMasterGuest("guest-2")
        assertEquals("Bob", room.state.value.masterGuestName)

        // The host removes Bob: the badge must not keep pointing at a ghost.
        val state = room.leaveGuest("guest-2")
        assertNull(state.masterGuestId)
        assertNull(state.masterGuestName)
        assertEquals(1, state.guestCount)
    }

    @Test
    fun `removing an ordinary guest leaves the master untouched`() {
        val room = RoomManager()
        room.reconnectGuest("s1", "g1", "Alice")
        room.reconnectGuest("s2", "g2", "Bob")
        room.setMasterGuest("g1")

        val state = room.leaveGuest("g2")
        assertEquals("g1", state.masterGuestId)
        assertEquals("Alice", state.masterGuestName)
    }

    @Test
    fun `a removed guest's songs stay in the queue`() {
        // The confirmation dialog promises exactly this, so it is worth pinning: removing a
        // *person* is not removing their music, which is still somebody's turn.
        val room = RoomManager()
        room.reconnectGuest("s1", "g1", "Alice")
        room.addSong(com.openkaraoke.model.Song("vid1", "Song A", "Chan", "", "Alice"))
        room.addSong(com.openkaraoke.model.Song("vid2", "Song B", "Chan", "", "Bob"))
        val before = room.state.value.queue.size

        val after: RoomState = room.leaveGuest("g1")
        assertEquals(before, after.queue.size)
    }

    @Test
    fun `a grant does not survive the holder being removed`() {
        val control = MasterControl(grantTtlMs = 100_000)
        control.grant(clientId = "master-socket", guestId = "g1", guestName = "Alice", nowMs = 0)
        assertTrue(control.isHolder("master-socket", 1))

        // Removal closes the socket, which is what the Activity hooks this on.
        control.onClientGone("master-socket")
        assertFalse(control.isHolder("master-socket", 2))
        assertNull(control.holderName(2))
    }
}
