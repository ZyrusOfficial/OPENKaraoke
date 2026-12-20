package com.openkaraoke.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogCacheLruTest {

    // ------------------------------------------------------------- safeName

    @Test
    fun safeNameKeepsPlainNamesReadable() {
        assertEquals(
            "Artist_-_Title.mid",
            CatalogCache.safeName("Artist - Title.mid")
        )
        assertEquals("plain.mp3", CatalogCache.safeName("plain.mp3"))
    }

    @Test
    fun safeNameStripsPathAndOddCharacters() {
        assertEquals("a_b_c.mid", CatalogCache.safeName("a/b\\c.mid"))
        assertEquals("name_with_spaces.mid", CatalogCache.safeName("name with spaces.mid"))
        // Slashes and NUL can never escape the cache directory.
        assertTrue(!CatalogCache.safeName("../../etc/passwd").contains("/"))
        assertTrue(!CatalogCache.safeName("..\\..\\win").contains("\\"))
    }

    @Test
    fun safeNameTruncatesAbsurdMembers() {
        val long = "x".repeat(500) + ".mid"
        assertTrue(CatalogCache.safeName(long).length <= 180)
        assertEquals("song.bin", CatalogCache.safeName(""))
        // Separators become underscores (still confined to the cache directory).
        assertEquals("___", CatalogCache.safeName("///"))
    }

    // ------------------------------------------------------- selectForEviction

    private fun file(name: String, mtime: Long, size: Long) = Triple(name, mtime, size)

    @Test
    fun underCapEvictsNothing() {
        val files = listOf(
            file("a.zip", 100L, 10L),
            file("b.zip", 200L, 10L),
        )
        assertEquals(
            emptyList<String>(),
            CatalogCache.selectForEviction(files, capBytes = 1_000L, exceptName = null)
        )
    }

    @Test
    fun evictsOldestFirstUntilUnderCap() {
        val files = listOf(
            file("new.zip", 300L, 400L),
            file("old.zip", 100L, 400L),
            file("mid.zip", 200L, 400L),
        )
        // total 1200, cap 800 -> delete oldest (old.zip) -> 800 fits exactly.
        assertEquals(
            listOf("old.zip"),
            CatalogCache.selectForEviction(files, capBytes = 800L, exceptName = null)
        )
    }

    @Test
    fun neverEvictsTheJustDownloadedBundle() {
        val files = listOf(
            file("keep.zip", 100L, 900L), // oldest, but it is the one we just fetched
            file("other.zip", 200L, 900L),
        )
        val victims = CatalogCache.selectForEviction(files, capBytes = 500L, exceptName = "keep.zip")
        assertEquals(listOf("other.zip"), victims)
        // The excepted file is still over cap afterwards, but nothing else remains.
        assertEquals(1, victims.size)
    }

    @Test
    fun exactFitEvictsNothing() {
        val files = listOf(
            file("a.zip", 1L, 500L),
            file("b.zip", 2L, 500L),
        )
        assertEquals(
            emptyList<String>(),
            CatalogCache.selectForEviction(files, capBytes = 1_000L, exceptName = null)
        )
    }

    @Test
    fun largeOverageDrainsInAgeOrder() {
        val files = listOf(
            file("c.zip", 3L, 100L),
            file("a.zip", 1L, 100L),
            file("b.zip", 2L, 100L),
            file("d.zip", 4L, 100L),
        )
        // 400 total, cap 150 -> need to drop 3 (oldest first: a, b, c).
        assertEquals(
            listOf("a.zip", "b.zip", "c.zip"),
            CatalogCache.selectForEviction(files, capBytes = 150L, exceptName = null)
        )
    }
}
