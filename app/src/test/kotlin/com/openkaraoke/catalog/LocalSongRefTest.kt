package com.openkaraoke.catalog

import com.openkaraoke.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSongRefTest {

    @Test
    fun roundTripKeepsUrlAndMemberIntact() {
        val url = "https://github.com/ZyrusOfficial/OPENKaraoke/releases/download/catalog/01_Opm-part01.zip"
        val member = "Takipsilim - Artist With Spaces.mid"
        val videoId = LocalSongRef.encode(url, member)
        val ref = LocalSongRef.decode(videoId)
        assertNotNull(ref)
        assertEquals(url, ref!!.bundleUrl)
        assertEquals(member, ref.member)
    }

    @Test
    fun roundTripHandlesPipesAndUnicode() {
        val url = "https://example.org/a|b.zip?x=1&y=2"
        val member = "Aña - Canción (feat. Niño).mid"
        val ref = LocalSongRef.decode(LocalSongRef.encode(url, member))
        assertNotNull(ref)
        assertEquals(url, ref!!.bundleUrl)
        assertEquals(member, ref.member)
    }

    @Test
    fun isLocalOnlyForPrefixedIds() {
        assertTrue(LocalSongRef.isLocal("local:abc|def"))
        assertFalse(LocalSongRef.isLocal("dQw4w9WgXcQ"))
        assertFalse(LocalSongRef.isLocal(""))
        assertFalse(LocalSongRef.isLocal("LOCAL:abc|def")) // prefix is case-sensitive
    }

    @Test
    fun decodeRejectsMalformedIds() {
        assertNull(LocalSongRef.decode("local:"))
        assertNull(LocalSongRef.decode("local:onlyurl"))
        assertNull(LocalSongRef.decode("local:|member"))
        assertNull(LocalSongRef.decode("local:url|"))
        assertNull(LocalSongRef.decode("local:%zz|%yy")) // broken percent-encoding
        assertNull(LocalSongRef.decode("dQw4w9WgXcQ"))
    }

    @Test
    fun songExtensionMirrorsIsLocal() {
        val local = Song(
            videoId = LocalSongRef.encode("https://e.org/x.zip", "a.mid"),
            title = "A",
            channel = "",
            thumbnailUrl = "",
        )
        val remote = Song(videoId = "dQw4w9WgXcQ", title = "B", channel = "", thumbnailUrl = "")
        assertTrue(local.isLocalCatalogSong())
        assertFalse(remote.isLocalCatalogSong())
    }

    @Test
    fun catalogRowMapsToSongWithLocalVideoId() {
        val index = CatalogIndex.parse(
            (
                """{"v":1,"m":"bundled","importedAt":"2026-12-17",""" +
                    """"b":["https://example.org/02_International-part01.zip"],""" +
                    """"s":[["Bohemian Rhapsody","Queen",0,12345,"mid"]]}"""
                ).toByteArray()
        )
        val song = index.toSong(index.songs[0])
        assertTrue(song.videoId.startsWith(LocalSongRef.PREFIX))
        assertEquals("Bohemian Rhapsody", song.title)
        assertEquals("International", song.channel) // category derived from bundle name
        assertEquals("", song.thumbnailUrl)        // rows render the catalog icon, not a thumb
        val ref = LocalSongRef.decode(song.videoId)
        assertNotNull(ref)
        assertEquals("Queen - Bohemian Rhapsody.mid", ref!!.member)
        assertEquals("https://example.org/02_International-part01.zip", ref.bundleUrl)
    }
}
