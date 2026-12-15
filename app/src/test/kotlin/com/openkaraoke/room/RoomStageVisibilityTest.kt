package com.openkaraoke.room

import com.openkaraoke.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The TV stage has two independent visibility switches:
 *  - QR: "can people still join?" — must be honoured exactly, everywhere.
 *  - Status bar: "should the now-playing strip cover part of the video?"
 *
 * They used to be tangled (a guest-count override made hiding the QR look broken,
 * and hiding the QR also hid the join card). These tests pin the decoupling.
 */
class RoomStageVisibilityTest {

    private fun song(id: String) =
        Song(videoId = id, title = "Song $id", channel = "chan", thumbnailUrl = "")

    @Test
    fun `hiding the QR does not touch the status bar`() {
        val rm = RoomManager()
        rm.addSong(song("aaaaaaaaaaa"))
        val hidden = rm.setQrVisible(false)
        assertFalse(hidden.qrVisible)
        assertTrue(hidden.showStatus)

        val shown = rm.toggleQrVisible()
        assertTrue(shown.qrVisible)
        assertTrue(shown.showStatus)
    }

    @Test
    fun `hiding the status bar does not touch the QR`() {
        val rm = RoomManager()
        rm.addSong(song("aaaaaaaaaaa"))
        val hidden = rm.setShowStatus(false)
        assertFalse(hidden.showStatus)
        assertTrue(hidden.qrVisible)

        val shown = rm.toggleShowStatus()
        assertTrue(shown.showStatus)
        assertTrue(shown.qrVisible)
    }

    @Test
    fun `qr stays hidden through queue changes`() {
        val rm = RoomManager()
        rm.addSong(song("aaaaaaaaaaa"))
        rm.addSong(song("bbbbbbbbbbb"))
        rm.setQrVisible(false)

        // Advancing the queue must not silently bring the QR back.
        val next = rm.skipOrNext()
        assertEquals("bbbbbbbbbbb", next.currentSong?.videoId)
        assertFalse(next.qrVisible)

        val added = rm.addSong(song("ccccccccccc"))
        assertFalse(added.qrVisible)
    }

    @Test
    fun `hiding the qr survives a playback failure`() {
        val rm = RoomManager()
        rm.addSong(song("aaaaaaaaaaa"))
        rm.setQrVisible(false)
        val failed = rm.markCurrentSongFailed()
        assertTrue(failed.playbackFailed)
        assertFalse(failed.qrVisible)
    }
}
