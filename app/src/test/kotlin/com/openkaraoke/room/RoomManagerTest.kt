package com.openkaraoke.room

import com.openkaraoke.model.Song
import org.junit.Assert.*
import org.junit.Test

class RoomManagerTest {

    private fun sampleSong(id: String, title: String = "Song $id") =
        Song(videoId = id, title = title, channel = "Karaoke Channel", thumbnailUrl = "")

    @Test
    fun `first added song starts playing immediately`() {
        val rm = RoomManager(roomId = "ABCD")
        val state = rm.addSong(sampleSong("v1"), addedByName = "Alice")

        assertEquals("v1", state.currentSong?.videoId)
        assertEquals("Alice", state.currentSong?.addedBy)
        assertTrue(state.isPlaying)
        assertTrue(state.queue.isEmpty())
    }

    @Test
    fun `subsequent songs are appended to queue with sequential positions`() {
        val rm = RoomManager()
        rm.addSong(sampleSong("v1"), "Alice")
        rm.addSong(sampleSong("v2"), "Bob")
        val state = rm.addSong(sampleSong("v3"), "Cara")

        assertEquals("v1", state.currentSong?.videoId)
        assertEquals(2, state.queue.size)
        assertEquals(listOf("v2", "v3"), state.queue.map { it.song.videoId })
        assertEquals(listOf(0, 1), state.queue.map { it.position })
    }

    @Test
    fun `skipOrNext promotes queued song and stops playing when queue becomes empty`() {
        val rm = RoomManager()
        rm.addSong(sampleSong("v1"), "Alice")
        rm.addSong(sampleSong("v2"), "Bob")

        val afterSkip1 = rm.skipOrNext()
        assertEquals("v2", afterSkip1.currentSong?.videoId)
        assertTrue(afterSkip1.isPlaying)
        assertTrue(afterSkip1.queue.isEmpty())

        val afterSkip2 = rm.skipOrNext()
        assertNull(afterSkip2.currentSong)
        assertFalse(afterSkip2.isPlaying)
    }

    @Test
    fun `moveSongUp and removeSong reindex queue positions cleanly`() {
        val rm = RoomManager()
        rm.addSong(sampleSong("v1"), "Host")
        rm.addSong(sampleSong("v2"), "Alice")
        rm.addSong(sampleSong("v3"), "Bob")
        rm.addSong(sampleSong("v4"), "Cara")

        val moved = rm.moveSongUp(2) // move v4 from index 2 to 1
        assertEquals(listOf("v2", "v4", "v3"), moved.queue.map { it.song.videoId })
        assertEquals(listOf(0, 1, 2), moved.queue.map { it.position })

        val removed = rm.removeSong(1) // remove v4
        assertEquals(listOf("v2", "v3"), removed.queue.map { it.song.videoId })
        assertEquals(listOf(0, 1), removed.queue.map { it.position })
    }

    @Test
    fun `guest join, mic toggle, and client disconnect update guests list`() {
        val rm = RoomManager()
        rm.joinGuest("10.0.0.2:1234", "g1", "Alice")
        rm.joinGuest("10.0.0.3:5678", "g2", "Bob")
        val withMic = rm.setMicState("g1", true)

        assertEquals(2, withMic.guestCount)
        assertTrue(withMic.guests.first { it.id == "g1" }.isMicOn)

        val afterDisconnect = rm.disconnectClient("10.0.0.2:1234")
        assertNotNull(afterDisconnect)
        assertEquals(1, afterDisconnect!!.guestCount)
        assertEquals("g2", afterDisconnect.guests.single().id)
    }

    @Test
    fun `setVolume clamps values between 0 and 1`() {
        val rm = RoomManager()
        assertEquals(0f, rm.setVolume(-0.5f).volume, 0.001f)
        assertEquals(1f, rm.setVolume(1.8f).volume, 0.001f)
        assertEquals(0.45f, rm.setVolume(0.45f).volume, 0.001f)
    }
}
