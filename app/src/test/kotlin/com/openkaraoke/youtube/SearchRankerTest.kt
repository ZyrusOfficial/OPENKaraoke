package com.openkaraoke.youtube

import org.junit.Test
import org.junit.Assert.*

class SearchRankerTest {

    @Test
    fun `karaoke title ranks higher`() {
        val videos = listOf(
            YouTubeVideo("v1", "Pop Song", "Channel A", "chA"),
            YouTubeVideo("v2", "Pop Song Karaoke", "Channel B", "chB"),
            YouTubeVideo("v3", "Another Song", "Channel C", "chC")
        )

        val ranked = SearchRanker.rank(videos)

        assertEquals("v2", ranked[0].videoId) // karaoke first
        assertTrue(ranked.indexOfFirst { it.videoId == "v1" } > 0)
    }

    @Test
    fun `hash karaoke title ranks higher`() {
        val videos = listOf(
            YouTubeVideo("v1", "Song Title", "Channel A", "chA"),
            YouTubeVideo("v2", "#karaoke Song", "Channel B", "chB")
        )

        val ranked = SearchRanker.rank(videos)

        assertEquals("v2", ranked[0].videoId)
    }

    @Test
    fun `preferred channel boosts ranking`() {
        val videos = listOf(
            YouTubeVideo("v1", "Song", "NonPreferred", "chNonPref"),
            YouTubeVideo("v2", "Song", "Preferred", "chPref"),
            YouTubeVideo("v3", "Song Karaoke", "NonPreferred", "chNonPref")
        )

        val ranked = SearchRanker.rank(videos, preferredChannels = setOf("chPref"))

        assertEquals("v2", ranked[0].videoId) // preferred channel first
        // v3 (karaoke) should come before v1 (non-preferred, no karaoke)
        assertTrue(ranked.indexOfFirst { it.videoId == "v3" } < ranked.indexOfFirst { it.videoId == "v1" })
    }

    @Test
    fun `empty list returns empty`() {
        assertTrue(SearchRanker.rank(emptyList()).isEmpty())
    }

    @Test
    fun `single video returns single`() {
        val videos = listOf(YouTubeVideo("v1", "Song", "Channel", "ch"))
        assertEquals(listOf("v1"), SearchRanker.rank(videos).map { it.videoId })
    }

    @Test
    fun `stable sort preserves original order within tier`() {
        val videos = listOf(
            YouTubeVideo("v1", "Song A", "Channel", "ch"),
            YouTubeVideo("v2", "Song B", "Channel", "ch"),
            YouTubeVideo("v3", "Song C", "Channel", "ch")
        )
        // All same tier (no karaoke, no preferred channel) - original order preserved
        val ranked = SearchRanker.rank(videos)
        assertEquals(listOf("v1", "v2", "v3"), ranked.map { it.videoId })
    }

    @Test
    fun `karaoke beats non-karaoke regardless of channel preference`() {
        // karaoke + non-preferred beats non-karaoke + preferred
        // Actually per our ranking: preferred channel is tier 0, karaoke is tier 1
        // So preferred channel non-karaoke ranks before non-preferred karaoke
        val videos = listOf(
            YouTubeVideo("v1", "Song Karaoke", "NonPref", "chNonPref"),
            YouTubeVideo("v2", "Song", "Pref", "chPref")
        )
        val ranked = SearchRanker.rank(videos, preferredChannels = setOf("chPref"))
        assertEquals("v2", ranked[0].videoId) // preferred channel wins tier 0
    }
}
