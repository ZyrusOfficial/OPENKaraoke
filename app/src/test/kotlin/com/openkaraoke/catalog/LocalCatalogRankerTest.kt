package com.openkaraoke.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden cases from docs/CATALOG_INTEGRATION_PLAN.md section 2: the tiered
 * ordering (exact > prefix > word-start > contains > fuzzy), the length-scaled
 * typo budget, short-query safety, and no-false-positive traps.
 */
class LocalCatalogRankerTest {

    private val index: CatalogIndex = CatalogIndex.parse(
        (
            """{"v":1,"m":"bundled","importedAt":"2026-12-17",""" +
                """"b":["https://example.org/01_Opm-part01.zip","https://example.org/02_International-part01.zip"],""" +
                """"s":[["Takipsilim","Tarkan",1,1000,"mid"],["Taki Psilim","Some Cover Band",1,900,"mid"],""" +
                """["Bohemian Rhapsody","Queen",1,2000,"mid"],["Bohemian","Queen",1,700,"mid"],""" +
                """["My Heart Will Go On","Celine Dion",1,1500,"mid"],["Yellow","Coldplay",1,800,"mid"],""" +
                """["Takip","Nobody",1,600,"mid"],["Bohemian Nights","Queen",1,500,"mid"]]}"""
            ).toByteArray()
    )

    private fun titles(query: String, limit: Int = LocalCatalogRanker.DEFAULT_LIMIT): List<String> =
        index.search(query, limit).map { it.title }

    @Test
    fun goldenExactTitleBeatsEverything() {
        // Plan golden #1: takipsilm -> Takipsilim at rank 1 (fuzzy rescue at worst).
        val hits = titles("takipsilm")
        assertTrue("expected a hit for takipsilm, got $hits", hits.isNotEmpty())
        assertEquals("Takipsilim", hits[0])
    }

    @Test
    fun goldenExactQueryFirst() {
        assertEquals("Takipsilim", titles("takipsilim")[0])
        // The cover-band row is a different string - it must not outrank exact.
        val all = titles("takipsilim")
        assertTrue(all.indexOf("Takipsilim") < all.indexOf("Taki Psilim").let {
            if (it < 0) Int.MAX_VALUE else it
        })
    }

    @Test
    fun shortQueryUsesPrefixOnlyNeverFuzzy() {
        // <=4 chars: typo budget 0. "ye" prefix-matches Yellow, nothing else.
        assertEquals(listOf("Yellow"), titles("ye"))
        // "boh" prefix-matches three Bohemian rows, and only those.
        val hits = titles("boh")
        assertEquals(3, hits.size)
        assertTrue(hits.all { it.startsWith("Bohemian") })
    }

    @Test
    fun goldenArtistQueryFindsByArtist() {
        val hits = titles("queen")
        assertTrue(hits.isNotEmpty())
        // Both Queen rows rank; the longer canonical title wins the tie (index order).
        assertEquals("Bohemian Rhapsody", hits[0])
        assertTrue(hits.contains("Bohemian"))
    }

    @Test
    fun twoTokenQueryMatchesAcrossTitleAndArtist() {
        val hits = titles("bohemian queen")
        // The three Bohemian rows must all be here: both tokens land in title|artist.
        // "Bohemian" (8 chars) gets the short-title bonus, so it leads.
        assertEquals("hits=$hits", "Bohemian", hits.firstOrNull())
        assertTrue("missing rows in $hits", hits.containsAll(listOf("Bohemian Rhapsody", "Bohemian Nights")))
        // My Heart Will Go On must not appear: it matches neither token.
        assertTrue("unexpected row in $hits", !hits.contains("My Heart Will Go On"))
    }

    @Test
    fun typoRescueWithinBudget() {
        // 10 chars -> budget 2: one substitution stays a hit (tier 4, but a hit).
        val hits = titles("takipsilmi")
        assertTrue("expected fuzzy rescue, got $hits", hits.isNotEmpty())
        assertEquals("Takipsilim", hits[0])
        // Three edits away (xyz vs im tail) is out of the budget of 2.
        assertTrue(titles("takipsilxyz").isEmpty())
    }

    @Test
    fun transpositionCountsAsOneEdit() {
        // taikpsilim vs takipsilim: adjacent swap = 1 edit, budget 2 at 10 chars.
        assertEquals(
            1,
            LocalCatalogRanker.damerauLevenshtein("taikpsilim", "takipsilim", 2)
        )
        assertEquals(
            1,
            LocalCatalogRanker.damerauLevenshtein("takipsilim", "taikpsilim", 2)
        )
    }

    @Test
    fun typoBudgetScalesWithLength() {
        assertEquals(0, LocalCatalogRanker.typoBudget(4))
        assertEquals(0, LocalCatalogRanker.typoBudget(1))
        assertEquals(1, LocalCatalogRanker.typoBudget(5))
        assertEquals(1, LocalCatalogRanker.typoBudget(7))
        assertEquals(2, LocalCatalogRanker.typoBudget(8))
        assertEquals(2, LocalCatalogRanker.typoBudget(40))
    }

    @Test
    fun nonsenseQueryReturnsNothing() {
        assertTrue(titles("qwertyuiop").isEmpty())
        assertTrue(titles("   ").isEmpty())
        assertTrue(titles("").isEmpty())
    }

    @Test
    fun limitIsRespected() {
        val hits = titles("boh", limit = 2)
        assertEquals(2, hits.size)
    }

    @Test
    fun wordStartsMatchesAtBoundariesOnly() {
        assertTrue(LocalCatalogRanker.wordStarts("my heart will go on", "heart"))
        assertTrue(LocalCatalogRanker.wordStarts("heart of gold", "heart"))
        // Mid-word: "art" inside "heart" is not a word start.
        assertTrue(!LocalCatalogRanker.wordStarts("heart of gold", "art"))
        assertTrue(!LocalCatalogRanker.wordStarts("yellow", "low"))
    }

    @Test
    fun diacriticsFoldToTheSameRow() {
        // nino must find a Nino row through the shared normalise pipeline.
        val idx = CatalogIndex.parse(
            (
                """{"v":1,"m":"bundled","importedAt":"x",""" +
                    """"b":["https://example.org/01_Opm-part01.zip"],""" +
                    """"s":[["Nino","Bamboo",0,1000,"mid"]]}"""
                ).toByteArray()
        )
        assertEquals("Nino", idx.search("nino")[0].title)
        assertEquals("Nino", idx.search("niño")[0].title)
        assertEquals("Nino", idx.search("NIÑO")[0].title)
    }

    @Test
    fun referencePass1MatchesTheFastPath() {
        // The fast-path early returns must be a pure speed-up: diff every row
        // against a straight transcription of the original consider() loop.
        val rows = listOf(
            CatalogSong("Takipsilim", "Tarkan", 0, 1000, "mid"),
            CatalogSong("Bohemian Rhapsody", "Queen", 0, 1000, "mid"),
            CatalogSong("Bohemian", "Queen", 0, 1000, "mid"),
            CatalogSong("Yellow", "Coldplay", 0, 1000, "mid"),
            CatalogSong("Yellow Submarine", "The Beatles", 0, 1000, "mid"),
            CatalogSong("My Heart Will Go On", "Celine Dion", 0, 1000, "mid"),
            CatalogSong("heart of gold", "Neil Young", 0, 1000, "mid"),
            CatalogSong("Hey There Delilah", "Plain White T's", 0, 1000, "mid"),
            CatalogSong("Don't Stop Believin'", "Journey", 0, 1000, "mid"),
            CatalogSong("a", "", 0, 1000, "mid"),
            CatalogSong("", "Various Artists", 0, 1000, "mid"),
            CatalogSong("Nino", "Bamboo", 0, 1000, "mid"),
        )
        val queries = listOf(
            "takipsilim", "queen", "yellow", "bohemian queen", "heart go",
            "delilah", "plain white", "nino", "submarine", "gold", "a",
            "yellow submarine", "don't stop", "my heart", "celine dion",
            "the beatles", "zzz no match", "bohem", "neil young heart", "",
        )
        for (raw in queries) {
            val query = com.openkaraoke.youtube.SearchRanker.normalise(raw)
            val tokens = query.split(' ').filter { it.isNotEmpty() }
            for (row in rows) {
                assertEquals(
                    "query='$raw' title='${row.title}' artist='${row.artist}'",
                    referencePass1(query, tokens, row.title, row.artist, row),
                    LocalCatalogRanker.scorePass1(query, tokens, row.title, row.artist, row),
                )
            }
        }
    }

    @Test
    fun multiTokenSpreadMatchesWithoutTheFullPhrase() {
        // "heart go" never appears as a substring ("heart will go"), so only the
        // token tier can match — the fast path must not over-reject it.
        val hits = titles("heart go")
        assertTrue("expected My Heart Will Go On in $hits", hits.contains("My Heart Will Go On"))
    }

    @Test
    fun artistPrefixStillRanks() {
        // celine -> "Celine Dion" startsWith at tier 3 even though every title misses.
        val hits = titles("celine")
        assertEquals("My Heart Will Go On", hits.firstOrNull())
    }

    /** Verbatim transcription of the pre-optimization pass-1 loop. */
    private fun referencePass1(
        query: String,
        tokens: List<String>,
        title: String,
        artist: String,
        song: CatalogSong,
    ): Pair<Int, Int> {
        var tier = Int.MAX_VALUE
        var score = 0
        fun consider(t: Int, s: Int) {
            if (t < tier || (t == tier && s > score)) { tier = t; score = s }
        }
        if (title == query) consider(0, 1000)
        if (artist == query) consider(0, 600)
        if (title.startsWith(query)) consider(1, 400 + if (title.length == query.length) 50 else 0)
        if (LocalCatalogRanker.wordStarts(title, query)) consider(2, 300)
        if (title.contains(query)) consider(3, 200)
        if (artist.startsWith(query)) consider(3, 150)
        if (artist.contains(query)) consider(3, 75)
        if (tokens.isNotEmpty() && tokens.all { title.contains(it) || artist.contains(it) }) {
            var hits = 0
            for (t in tokens) if (title.contains(t)) hits++
            val both = title.contains(tokens[0]) && artist.contains(tokens[0])
            var s = 100 + 40 * (tokens.size - 1) + 10 * hits
            if (song.title.length <= 12) s += 5
            if (both) s = s * 3 / 2
            consider(3, s)
        }
        return if (tier == Int.MAX_VALUE) (-1 to 0) else (tier to score)
    }
}
