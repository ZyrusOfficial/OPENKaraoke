package com.openkaraoke.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fallback ladder is only as good as this decision, and the decision is easy to get
 * wrong in the *other* direction: filtering too eagerly leaves the party with nothing to
 * play, which is worse than one rejected video.
 */
class EmbeddableFilterTest {

    private fun video(id: String) = YouTubeVideo(videoId = id, title = "Song $id", channel = "K")

    private val list = listOf(video("aaa"), video("bbb"), video("ccc"))

    @Test
    fun `keeps only the videos YouTube says are embeddable`() {
        val kept = YouTubeApi.keepPlayable(
            list,
            mapOf("aaa" to false, "bbb" to true, "ccc" to true)
        )
        assertEquals(listOf("bbb", "ccc"), kept.map { it.videoId })
    }

    @Test
    fun `unknown is not blocked`() {
        // A failed lookup, a timeout or exhausted quota all report null. None of that is
        // evidence the video is blocked.
        val kept = YouTubeApi.keepPlayable(list, mapOf("aaa" to null, "bbb" to true))
        assertEquals(listOf("aaa", "bbb", "ccc"), kept.map { it.videoId })
    }

    @Test
    fun `an empty verdict map keeps everything`() {
        assertEquals(list, YouTubeApi.keepPlayable(list, emptyMap()))
    }

    @Test
    fun `all blocked returns the original list`() {
        val kept = YouTubeApi.keepPlayable(
            list,
            mapOf("aaa" to false, "bbb" to false, "ccc" to false)
        )
        assertEquals(
            "never hand the player an empty ladder",
            listOf("aaa", "bbb", "ccc"),
            kept.map { it.videoId }
        )
    }

    @Test
    fun `empty input stays empty`() {
        assertTrue(YouTubeApi.keepPlayable(emptyList(), emptyMap()).isEmpty())
    }
}
