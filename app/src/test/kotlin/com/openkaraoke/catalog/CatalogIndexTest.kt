package com.openkaraoke.catalog

import com.openkaraoke.youtube.SearchRanker
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogIndexTest {

    private fun indexJson(): String =
        """{"v":1,"m":"bundled","importedAt":"2026-12-17T00:00:00Z",""" +
            """"b":["https://example.org/01_Opm-part01.zip","https://example.org/02_International-part03.zip"],""" +
            """"s":[["Takipsilim","Tarkan",1,1000,"mid"],["Bohemian Rhapsody","Queen",0,2000,"mid"],""" +
            """["Solo Title","",0,3000,"mp3"]]}"""

    @Test
    fun parsesV1Shape() {
        val idx = CatalogIndex.parse(indexJson().toByteArray())
        assertEquals("bundled", idx.mode)
        assertEquals("2026-12-17T00:00:00Z", idx.importedAt)
        assertEquals(2, idx.bundles.size)
        assertEquals(3, idx.songs.size)
        assertEquals("Takipsilim", idx.songs[0].title)
        assertEquals(1000L, idx.songs[0].size)
        assertEquals("mid", idx.songs[0].ext)
    }

    @Test
    fun memberOfIsExactInverseOfPublisherParseName() {
        val idx = CatalogIndex.parse(indexJson().toByteArray())
        assertEquals("Tarkan - Takipsilim.mid", idx.memberOf(idx.songs[0]))
        // Empty artist falls back to the bare title, still with the extension.
        assertEquals("Solo Title.mp3", idx.memberOf(idx.songs[2]))
    }

    @Test
    fun categoryOfStripsPartAndIndexPrefix() {
        val idx = CatalogIndex.parse(indexJson().toByteArray())
        assertEquals("International", idx.categoryOf(idx.songs[0])) // 02_International-part03.zip
        assertEquals("Opm", idx.categoryOf(idx.songs[1]))           // 01_Opm-part01.zip
    }

    @Test
    fun urlOfMapsBundleIndex() {
        val idx = CatalogIndex.parse(indexJson().toByteArray())
        assertEquals(idx.bundles[1], idx.urlOf(idx.songs[0]))
        assertEquals(idx.bundles[0], idx.urlOf(idx.songs[1]))
    }

    @Test
    fun foldCachesAreComputedOnceAndMatchNormalise() {
        val idx = CatalogIndex.parse(indexJson().toByteArray())
        val titles = idx.foldedTitles()
        val artists = idx.foldedArtists()
        assertEquals(idx.songs.size, titles.size)
        assertEquals("takipsilim", titles[0])
        assertEquals("queen", artists[1])
        assertEquals("", artists[2])
        // Second call must hand back the same arrays (fold once per load).
        assertSame(titles, idx.foldedTitles())
        assertSame(artists, idx.foldedArtists())
        assertArrayEquals(
            arrayOf(SearchRanker.normalise("Takipsilim"), SearchRanker.normalise("Bohemian Rhapsody")),
            titles.copyOfRange(0, 2)
        )
    }

    @Test
    fun unknownTopLevelFieldsAreSkipped() {
        val json = """{"v":1,"future": {"a": [1,2,{"b": null}]}, "m":"flat","b":["u"],"s":[]}"""
        val idx = CatalogIndex.parse(json.toByteArray())
        assertEquals("flat", idx.mode)
        assertTrue(idx.bundles.isNotEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnsupportedVersion() {
        CatalogIndex.parse("""{"v":2,"m":"bundled","b":[],"s":[]}""".toByteArray())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBadMode() {
        CatalogIndex.parse("""{"v":1,"m":"weird","b":["u"],"s":[]}""".toByteArray())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsGarbage() {
        CatalogIndex.parse("not json at all".toByteArray())
    }

    @Test
    fun searchReturnsLocalSongsRanked() {
        val idx = CatalogIndex.parse(indexJson().toByteArray())
        val hits = idx.search("takipsilim")
        assertTrue(hits.isNotEmpty())
        assertEquals("Takipsilim", hits[0].title)
        assertTrue(hits[0].videoId.startsWith(LocalSongRef.PREFIX))
        assertTrue(idx.search("qwertyuiop").isEmpty()) // no false positives
    }
}
