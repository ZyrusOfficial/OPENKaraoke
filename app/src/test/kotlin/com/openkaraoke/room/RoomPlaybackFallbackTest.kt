package com.openkaraoke.room

import com.openkaraoke.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomPlaybackFallbackTest {

    private fun song(id: String) =
        Song(videoId = id, title = "Song $id", channel = "chan", thumbnailUrl = "")

    @Test
    fun `adding first song plays it and clears the failure flag`() {
        val rm = RoomManager()
        val state = rm.addSong(song("aaaaaaaaaaa"))
        assertEquals("aaaaaaaaaaa", state.currentSong?.videoId)
        assertTrue(state.isPlaying)
        assertFalse(state.playbackFailed)
    }

    @Test
    fun `replaceCurrentSong swaps the track and keeps playing`() {
        val rm = RoomManager()
        rm.addSong(song("aaaaaaaaaaa"))
        val failed = rm.markCurrentSongFailed()
        assertTrue(failed.playbackFailed)
        assertFalse(failed.isPlaying)

        val replaced = rm.replaceCurrentSong(song("bbbbbbbbbbb").copy(fallbackAttempt = 1))
        assertEquals("bbbbbbbbbbb", replaced.currentSong?.videoId)
        assertEquals(1, replaced.currentSong?.fallbackAttempt)
        assertTrue(replaced.isPlaying)
        assertFalse(replaced.playbackFailed)
    }

    @Test
    fun `markCurrentSongFailed is a no-op without a song`() {
        val rm = RoomManager()
        val state = rm.markCurrentSongFailed()
        assertFalse(state.playbackFailed)
    }

    @Test
    fun `skipping clears the failure flag`() {
        val rm = RoomManager()
        rm.addSong(song("aaaaaaaaaaa"))
        rm.addSong(song("ccccccccccc"))
        rm.markCurrentSongFailed()
        val next = rm.skipOrNext()
        assertEquals("ccccccccccc", next.currentSong?.videoId)
        assertFalse(next.playbackFailed)
    }
}
