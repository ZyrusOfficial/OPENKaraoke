package com.openkaraoke.room

import com.openkaraoke.model.RoomState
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
    // ---- next-request authority: identity, not display names -------------------------

    @Test
    fun `requester id wins over name when two guests share a name`() {
        val rm = RoomManager(roomId = "ABCD")
        rm.joinGuest(clientId = "c1", guestId = "g1", guestName = "Alex")
        rm.joinGuest(clientId = "c2", guestId = "g2", guestName = "Alex")

        rm.addSong(sampleSong("v1"), addedByName = "Alex", addedById = "g2")

        assertFalse("g1 must not be able to skip g2's song", rm.isCurrentSongRequester("g1"))
        assertTrue("g2 queued it, so g2 may skip it", rm.isCurrentSongRequester("g2"))
    }

    @Test
    fun `legacy song without a requester id falls back to a unique name`() {
        val rm = RoomManager(roomId = "ABCD")
        rm.joinGuest(clientId = "c1", guestId = "g1", guestName = "Alex")
        rm.joinGuest(clientId = "c2", guestId = "g2", guestName = "Blair")

        // No addedById: this is how a song looks coming off an older saved queue.
        rm.addSong(sampleSong("v1"), addedByName = "Alex")

        assertTrue(rm.isCurrentSongRequester("g1"))
        assertFalse(rm.isCurrentSongRequester("g2"))
    }

    @Test
    fun `legacy song is refused when the name is ambiguous`() {
        val rm = RoomManager(roomId = "ABCD")
        rm.joinGuest(clientId = "c1", guestId = "g1", guestName = "Alex")
        rm.joinGuest(clientId = "c2", guestId = "g2", guestName = "Alex")

        rm.addSong(sampleSong("v1"), addedByName = "Alex")

        // Ambiguous name with no id: refuse both rather than let two Alexes skip each other.
        assertFalse(rm.isCurrentSongRequester("g1"))
        assertFalse(rm.isCurrentSongRequester("g2"))
    }

    @Test
    fun `host-added song with no guest requester cannot be skipped by a guest`() {
        val rm = RoomManager(roomId = "ABCD")
        rm.joinGuest(clientId = "c1", guestId = "g1", guestName = "Alex")

        rm.addSong(sampleSong("v1"), addedByName = "Host")

        assertFalse(rm.isCurrentSongRequester("g1"))
        assertFalse(rm.isCurrentSongRequester("Host"))
    }

    @Test
    fun `no current song means nobody is the requester`() {
        val rm = RoomManager(roomId = "ABCD")
        rm.joinGuest(clientId = "c1", guestId = "g1", guestName = "Alex")

        assertFalse(rm.isCurrentSongRequester("g1"))
    }

    @Test
    fun `queued songs keep their own requester id`() {
        val rm = RoomManager(roomId = "ABCD")
        rm.joinGuest(clientId = "c1", guestId = "g1", guestName = "Alex")
        rm.joinGuest(clientId = "c2", guestId = "g2", guestName = "Alex")

        rm.addSong(sampleSong("v1"), addedByName = "Alex", addedById = "g1")
        rm.addSong(sampleSong("v2"), addedByName = "Alex", addedById = "g2")

        assertEquals("g1", rm.state.value.currentSong?.requesterId)
        assertEquals("g2", rm.state.value.queue.single().song.requesterId)
    }

    // ---- advance reason --------------------------------------------------------------

    @Test
    fun `skip and song end are recorded differently`() {
        val rm = RoomManager(roomId = "ABCD")
        rm.addSong(sampleSong("v1"), addedByName = "Alex")
        rm.addSong(sampleSong("v2"), addedByName = "Alex")

        val skipped = rm.skipOrNext(RoomState.ADVANCE_SKIPPED)
        assertEquals(RoomState.ADVANCE_SKIPPED, skipped.lastAdvance)

        rm.addSong(sampleSong("v3"), addedByName = "Alex")
        val ended = rm.skipOrNext(RoomState.ADVANCE_SONG_ENDED)
        assertEquals(RoomState.ADVANCE_SONG_ENDED, ended.lastAdvance)
    }

    @Test
    fun `an empty queue clears the advance reason`() {
        val rm = RoomManager(roomId = "ABCD")
        rm.addSong(sampleSong("v1"), addedByName = "Alex")

        val afterSkip = rm.skipOrNext()
        assertNull("nothing is playing, so nothing advanced", afterSkip.lastAdvance)
        assertNull(afterSkip.currentSong)
    }

    // ---- queue cap ----------------------------------------------------------------

    @Test
    fun `the queue refuses to grow past MAX_QUEUE`() {
        val rm = RoomManager(roomId = "ABCD")
        rm.addSong(sampleSong("first"), addedByName = "Host")
        repeat(RoomManager.MAX_QUEUE) { i ->
            rm.addSong(sampleSong("q$i"), addedByName = "Host")
        }
        assertEquals(RoomManager.MAX_QUEUE, rm.state.value.queue.size)

        // One more is refused: the queue stays at the cap, the currently playing
        // song is untouched, and nothing throws.
        val after = rm.addSong(sampleSong("overflow"), addedByName = "Host")
        assertEquals(RoomManager.MAX_QUEUE, after.queue.size)
        assertEquals("first", after.currentSong?.videoId)
        assertNull(after.queue.firstOrNull { it.song.videoId == "overflow" })
    }
}
