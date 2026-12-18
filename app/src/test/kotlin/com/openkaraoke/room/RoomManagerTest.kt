package com.openkaraoke.room

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stage-message bookkeeping: show, cap, blank-ignore, and the stale-clear
 * rule (a delayed clear for an old message must not blank a newer one).
 */
class RoomManagerTest {

    @Test
    fun showPostsTrimmedMessage() {
        val rm = RoomManager(roomId = "T", hostName = "H")
        val state = rm.showStageMessage("  Happy birthday!  ")
        assertEquals("Happy birthday!", state.stageMessage)
        assertTrue(state.stageMessageAtMs > 0L)
        assertEquals(state.stageMessage, rm.state.value.stageMessage)
    }

    @Test
    fun blankMessageIsIgnored() {
        val rm = RoomManager(roomId = "T", hostName = "H")
        val before = rm.state.value
        val after = rm.showStageMessage("   \n  ")
        assertEquals(before.stageMessage, after.stageMessage)
        assertEquals(0L, after.stageMessageAtMs)
        assertEquals(before.updatedAt, after.updatedAt) // no state churn at all
    }

    @Test
    fun messageIsCapped() {
        val rm = RoomManager(roomId = "T", hostName = "H")
        val state = rm.showStageMessage("x".repeat(500))
        assertEquals(RoomManager.STAGE_MESSAGE_MAX_CHARS, state.stageMessage.length)
    }

    @Test
    fun clearRemovesTheMessageItWasScheduledFor() {
        val rm = RoomManager(roomId = "T", hostName = "H")
        val posted = rm.showStageMessage("first")
        val cleared = rm.clearStageMessage(posted.stageMessageAtMs)
        assertEquals("", cleared.stageMessage)
        assertEquals(0L, cleared.stageMessageAtMs)
    }

    @Test
    fun staleClearDoesNotBlankANewerMessage() {
        val rm = RoomManager(roomId = "T", hostName = "H")
        val first = rm.showStageMessage("first")
        val second = rm.showStageMessage("second")
        // The delayed clear for "first" fires after "second" was posted.
        val afterStale = rm.clearStageMessage(first.stageMessageAtMs)
        assertEquals("second", afterStale.stageMessage)
        assertEquals(second.stageMessageAtMs, afterStale.stageMessageAtMs)
        // ...and the clear scheduled for "second" still works.
        val afterReal = rm.clearStageMessage(second.stageMessageAtMs)
        assertEquals("", afterReal.stageMessage)
    }
}
