package com.openkaraoke.room

import com.openkaraoke.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mic authority and reconnect behaviour. Both were sources of "why did that happen?"
 * during a party: a guest going live while the host had muted the room, and a singer
 * reappearing as a second person after a Wi-Fi blip.
 */
class RoomMicAndReconnectTest {

    private fun song(id: String) = Song(id, "Song $id", "chan", "")

    private fun joined(): RoomManager {
        val rm = RoomManager(roomId = "TEST")
        rm.joinGuest("socket-1", "guest-a", "Alice")
        return rm
    }

    @Test
    fun `a guest can go live when the room is open`() {
        val rm = joined()
        assertTrue(rm.setMicState("guest-a", true).guests.single().isMicOn)
    }

    @Test
    fun `a guest cannot go live while the host has muted the room`() {
        val rm = joined()
        rm.setGuestMicMuted(true)
        val state = rm.setMicState("guest-a", true)
        assertFalse("host mute must win", state.guests.single().isMicOn)
    }

    @Test
    fun `muting the room turns every live mic off`() {
        val rm = joined()
        rm.joinGuest("socket-2", "guest-b", "Bob")
        rm.setMicState("guest-a", true)
        rm.setMicState("guest-b", true)
        val muted = rm.setGuestMicMuted(true)
        assertTrue(muted.guestMicMuted)
        assertTrue(muted.guests.none { it.isMicOn })
    }

    @Test
    fun `unmuting the room does not force mics back on`() {
        val rm = joined()
        rm.setGuestMicMuted(true)
        val state = rm.setGuestMicMuted(false)
        assertFalse(state.guestMicMuted)
        assertFalse("each guest keeps their own choice", state.guests.single().isMicOn)
    }

    @Test
    fun `reconnecting keeps the guest in place, not a duplicate`() {
        val rm = RoomManager(roomId = "TEST")
        rm.joinGuest("socket-1", "guest-a", "Alice")
        rm.addSong(song("aaa"))
        // Wi-Fi blip: same guestId on a new socket.
        val state = rm.reconnectGuest("socket-2", "guest-a", "Alice")
        assertEquals(1, state.guestCount)
        assertEquals("aaa", state.currentSong?.videoId)
        assertFalse("the dead capture must not look live", state.guests.single().isMicOn)
    }

    @Test
    fun `reconnecting with a new name updates the guest list`() {
        val rm = joined()
        val state = rm.reconnectGuest("socket-2", "guest-a", "Alice B")
        assertEquals("Alice B", state.guests.single().name)
    }

    @Test
    fun `a reconnect for an unknown guest adds them`() {
        val rm = joined()
        val state = rm.reconnectGuest("socket-9", "guest-z", "Zed")
        assertEquals(2, state.guestCount)
        assertTrue(state.guests.any { it.id == "guest-z" })
    }

    @Test
    fun `the room token survives a reset`() {
        val rm = RoomManager(roomId = "TEST")
        rm.updateHostInfo("192.168.1.2", 8080, false, roomToken = "tok123")
        assertTrue(rm.state.value.roomToken.isNotEmpty())
        val fresh = rm.reset()
        assertEquals("tok123", fresh.roomToken)
        assertEquals(0, fresh.guestCount)
    }

    @Test
    fun `mic state for an unknown guest is a no-op`() {
        val rm = joined()
        val state = rm.setMicState("nobody", true)
        assertTrue(state.guests.none { it.isMicOn })
    }
}
