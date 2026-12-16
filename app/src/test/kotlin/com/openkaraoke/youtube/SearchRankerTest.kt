package com.openkaraoke.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ranking rules, pinned. The previous ranker only looked for the word "karaoke" and had
 * no notion of the query, so a documentary could outrank a backing track and equal scores
 * depended on the API's ordering.
 */
class SearchRankerTest {

    private fun video(id: String, title: String, channel: String = "Some Channel", channelId: String = "ch-$id") =
        YouTubeVideo(id, title, channel, channelId)

    @Test
    fun `karaoke title beats the original track`() {
        val ranked = SearchRanker.rank(
            listOf(
                video("v1", "Bohemian Rhapsody (Official Video)"),
                video("v2", "Bohemian Rhapsody Karaoke Version")
            ),
            query = "bohemian rhapsody"
        )
        assertEquals("v2", ranked.first().videoId)
    }

    @Test
    fun `instrumental and backing track count as karaoke`() {
        val ranked = SearchRanker.rank(
            listOf(
                video("v1", "Bohemian Rhapsody"),
                video("v2", "Bohemian Rhapsody Instrumental"),
                video("v3", "Bohemian Rhapsody Backing Track")
            ),
            query = "bohemian rhapsody"
        )
        assertEquals("v1", ranked.last().videoId)
    }

    @Test
    fun `query relevance matters`() {
        val ranked = SearchRanker.rank(
            listOf(
                video("v1", "A Documentary About Queen"),
                video("v2", "Queen Bohemian Rhapsody Karaoke")
            ),
            query = "queen bohemian rhapsody"
        )
        assertEquals("v2", ranked.first().videoId)
    }

    @Test
    fun `noise is demoted`() {
        val ranked = SearchRanker.rank(
            listOf(
                video("v1", "Bohemian Rhapsody 8D Audio"),
                video("v2", "Bohemian Rhapsody Karaoke")
            ),
            query = "bohemian rhapsody"
        )
        assertEquals("v2", ranked.first().videoId)
        assertTrue(SearchRanker.score(video("v1", "Bohemian Rhapsody 8D Audio"), listOf("bohemian")) <
            SearchRanker.score(video("v2", "Bohemian Rhapsody Karaoke"), listOf("bohemian")))
    }

    @Test
    fun `reactions and tutorials sink`() {
        val reaction = video("v1", "Bohemian Rhapsody REACTION")
        val plain = video("v2", "Bohemian Rhapsody")
        assertTrue(
            SearchRanker.score(reaction, listOf("bohemian")) <
                SearchRanker.score(plain, listOf("bohemian"))
        )
    }

    @Test
    fun `a karaoke channel gets a nudge`() {
        val ranked = SearchRanker.rank(
            listOf(
                video("v1", "Yesterday", "Random Uploads"),
                video("v2", "Yesterday", "Sing King Karaoke")
            ),
            query = "yesterday"
        )
        assertEquals("v2", ranked.first().videoId)
    }

    @Test
    fun `preferred channel is trusted`() {
        val ranked = SearchRanker.rank(
            listOf(
                video("v1", "Yesterday Karaoke", "Other", "ch-other"),
                video("v2", "Yesterday", "Mine", "ch-mine")
            ),
            preferredChannels = setOf("ch-mine"),
            query = "yesterday"
        )
        assertEquals("v2", ranked.first().videoId)
    }

    @Test
    fun `equal scores keep the api order`() {
        val ranked = SearchRanker.rank(
            listOf(
                video("v1", "Song One"),
                video("v2", "Song Two"),
                video("v3", "Song Three")
            ),
            query = "song"
        )
        assertEquals(listOf("v1", "v2", "v3"), ranked.map { it.videoId })
    }

    @Test
    fun `empty input is handled`() {
        assertTrue(SearchRanker.rank(emptyList(), query = "anything").isEmpty())
    }

    @Test
    fun `ranking is deterministic across runs`() {
        val videos = (1..12).map { video("v$it", "Karaoke Song $it") }
        val first = SearchRanker.rank(videos, query = "karaoke song").map { it.videoId }
        repeat(5) {
            assertEquals(first, SearchRanker.rank(videos, query = "karaoke song").map { it.videoId })
        }
    }

    @Test
    fun `fold strips diacritics and case`() {
        assertEquals("nino", SearchRanker.fold("Niño"))
        assertEquals("nino sin ti", SearchRanker.fold("  NIÑO  Sin Ti "))
        assertEquals("cafe", SearchRanker.fold("Café"))
        assertEquals("abc", SearchRanker.fold("ÁbC"))
    }

    @Test
    fun `a typed nino ranks a nino title`() {
        val ranked = SearchRanker.rank(
            listOf(
                video("v1", "Some Unrelated Song"),
                video("v2", "Niño Sin Ti (Karaoke)")
            ),
            query = "nino"
        )
        assertEquals("v2", ranked.first().videoId)
    }

    @Test
    fun `a typed dont matches dont start now`() {
        val ranked = SearchRanker.rank(
            listOf(
                video("v1", "Dont Stop Me Now Karaoke"),
                video("v2", "Don't Start Now (Karaoke)")
            ),
            query = "dont start now"
        )
        assertEquals("v2", ranked.first().videoId)
        // The apostrophe is dropped, not turned into a word break: "dont" is one token.
        assertTrue(SearchRanker.score(video("v2", "Don't Start Now (Karaoke)"), listOf("dont")) >=
            SearchRanker.score(video("v1", "Unrelated"), listOf("dont")))
    }
}
