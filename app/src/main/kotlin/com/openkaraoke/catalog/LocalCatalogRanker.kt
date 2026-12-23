package com.openkaraoke.catalog

import com.openkaraoke.youtube.SearchRanker
import kotlin.math.abs

/**
 * Ranks the local catalog for a query - the "actually leads to the song" gate.
 *
 * Design follows the researched layering in docs/CATALOG_INTEGRATION_PLAN.md section 2:
 *
 *  - **Tiers, not one score**: exact (0) > prefix (1) > word-start (2) >
 *    contains/tokens (3) > fuzzy (4). A typo'd result can never outrank an exact
 *    one, because the tier orders before the score does.
 *  - **Fuzzy only as a rescue**: the second pass runs only when fewer than five
 *    non-fuzzy rows matched, and only for query tokens of length >= 5.
 *  - **Length-scaled typo budget** (Meilisearch policy): tokens 5-7 chars allow
 *    1 edit, 8+ allow 2; transpositions count as one edit (Damerau-Levenshtein).
 *  - Normalization is *the same pipeline YouTube results use*
 *    ([SearchRanker.normalise]), so `nino` finds *Nino* in both corpora.
 *
 * Performance: pass 1 is a single O(n) scan over titles/artists already folded by
 * the caller; pass 2 is bounded per token by the edit budget with early exit.
 * Runs on Dispatchers.Default, never the main thread.
 */
object LocalCatalogRanker {

    /** Non-fuzzy tiers must reach this many rows before fuzzy rescue is skipped. */
    const val FUZZY_THRESHOLD = 5

    /** Result cap for a search-as-you-type list. */
    const val DEFAULT_LIMIT = 25

    /**
     * Hard ceiling on fuzzy-rescue rows. The rescue pass can scan the whole 47k
     * corpus on a miss; stopping once this many fuzzy rows exist bounds that work
     * on slow phones. Ranking is unaffected — the list caps at [DEFAULT_LIMIT] anyway.
     */
    const val FUZZY_CAP = 64

    private class Row(val tier: Int, val score: Int, val idx: Int)

    fun rank(index: CatalogIndex, rawQuery: String, limit: Int = DEFAULT_LIMIT): List<CatalogSong> {
        val query = SearchRanker.normalise(rawQuery)
        if (query.isEmpty()) return emptyList()
        val tokens = query.split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()

        val titles = index.foldedTitles()
        val artists = index.foldedArtists()

        // Pass 1: exact/prefix/word-start/contains + whole-token matching.
        val matched = ArrayList<Row>(64)
        for (i in titles.indices) {
            val (tier, score) = scorePass1(query, tokens, titles[i], artists[i], index.songs[i])
            if (tier >= 0) matched.add(Row(tier, score, i))
        }

        // Pass 2 - fuzzy rescue, only when exact retrieval found almost nothing,
        // and only over rows pass 1 already rejected.
        if (matched.size < FUZZY_THRESHOLD) {
            val seen = BooleanArray(titles.size)
            for (r in matched) seen[r.idx] = true
            for (i in titles.indices) {
                if (matched.size >= FUZZY_CAP) break
                if (seen[i]) continue
                val (tier, score) = scoreFuzzy(tokens, titles[i], artists[i])
                if (tier >= 0) matched.add(Row(tier, score, i))
            }
        }

        matched.sortWith(compareBy<Row> { it.tier }.thenByDescending { it.score }.thenBy { it.idx })
        return matched.asSequence().take(limit).map { index.songs[it.idx] }.toList()
    }

    /**
     * Pass-1 score for one row: exact (0) > prefix (1) > word-start (2) >
     * contains/token (3), or -1 for no match. Public so tests can diff it
     * against a straight transcription of the original consider() loop.
     *
     * The early returns are pure speed: an exact or prefix hit cannot be
     * outranked by any lower tier, wordStarts implies contains, and a row
     * that contains neither the full query nor - for a single-token query -
     * its only token has no remaining candidate: two indexOf calls reject
     * most of the 47k corpus instead of the original six to eight.
     */
    fun scorePass1(
        query: String,
        tokens: List<String>,
        title: String,
        artist: String,
        song: CatalogSong,
    ): Pair<Int, Int> {
        if (title == query) return 0 to 1000
        if (artist == query) return 0 to 600
        if (title.startsWith(query)) return 1 to (400 + if (title.length == query.length) 50 else 0)

        val inTitle = title.contains(query)
        if (inTitle && wordStarts(title, query)) return 2 to 300
        val inArtist = artist.contains(query)

        // Single-token query whose token IS the full query: the token tier
        // below collapses to the contains checks above, so a double miss is
        // final - no other candidate can exist.
        if (!inTitle && !inArtist && tokens.size == 1 && tokens[0] == query) return -1 to 0

        var tier = Int.MAX_VALUE
        var score = 0
        fun consider(t: Int, s: Int) {
            if (t < tier || (t == tier && s > score)) { tier = t; score = s }
        }

        if (inTitle) consider(3, 200)
        if (inArtist && artist.startsWith(query)) consider(3, 150)
        if (inArtist) consider(3, 75)

        if (tokens.isNotEmpty()) {
            val singleIsQuery = tokens.size == 1 && tokens[0] == query
            val allHit = singleIsQuery || tokens.all { title.contains(it) || artist.contains(it) }
            if (allHit) {
                var hits = 0
                for (t in tokens) if (title.contains(t)) hits++
                val both = title.contains(tokens[0]) && artist.contains(tokens[0])
                var s = 100 + 40 * (tokens.size - 1) + 10 * hits
                if (song.title.length <= 12) s += 5          // canonical short titles win ties
                if (both) s = s * 3 / 2                      // title AND artist hit
                consider(3, s)
            }
        }

        return if (tier == Int.MAX_VALUE) (-1 to 0) else (tier to score)
    }

    /** Fuzzy pass: every token must match exactly or within its length-scaled budget. */
    private fun scoreFuzzy(
        tokens: List<String>,
        title: String,
        artist: String,
    ): Pair<Int, Int> {
        val titleTokens = title.split(' ').filter { it.isNotEmpty() }
        val artistTokens = artist.split(' ').filter { it.isNotEmpty() }
        var score = 0
        for (tok in tokens) {
            val budget = typoBudget(tok.length)
            if (budget <= 0) return -1 to 0 // short tokens must match exactly (pass 1 had its chance)
            if (title.contains(tok) || artist.contains(tok)) { score += 100; continue }
            var best = Int.MAX_VALUE
            for (cand in titleTokens) {
                val d = damerauLevenshtein(tok, cand, budget)
                if (d in 1..budget && d < best) best = d
                if (best == 1) break
            }
            if (best == Int.MAX_VALUE) {
                for (cand in artistTokens) {
                    val d = damerauLevenshtein(tok, cand, budget)
                    if (d in 1..budget && d < best) best = d
                    if (best == 1) break
                }
            }
            if (best == Int.MAX_VALUE) return -1 to 0 // one token unmatched = not a candidate
            score += 120 - 40 * best
        }
        return if (title.length <= 12) (4 to score + 5) else (4 to score)
    }

    /** 1-4 chars: 0 typos; 5-7: 1; 8+: 2. */
    fun typoBudget(tokenLength: Int): Int = when {
        tokenLength <= 4 -> 0
        tokenLength <= 7 -> 1
        else -> 2
    }

    /** True when [query] starts at a word boundary inside [text]. */
    fun wordStarts(text: String, query: String): Boolean {
        var idx = text.indexOf(query)
        while (idx >= 0) {
            if (idx == 0 || text[idx - 1] == ' ') return true
            idx = text.indexOf(query, idx + 1)
        }
        return false
    }

    /**
     * Damerau-Levenshtein with early exit: returns the distance when <= [budget],
     * otherwise budget + 1. Adjacent transpositions cost 1 (the typo that plain
     * Levenshtein charges 2 for - `taikpsilim` vs `takipsilim`).
     */
    fun damerauLevenshtein(a: String, b: String, budget: Int): Int {
        if (a == b) return 0
        if (abs(a.length - b.length) > budget) return budget + 1
        if (a.isEmpty()) return b.length.coerceAtMost(budget + 1)
        if (b.isEmpty()) return a.length.coerceAtMost(budget + 1)

        var prevPrev = IntArray(b.length + 1)
        var prev = IntArray(b.length + 1)
        var cur = IntArray(b.length + 1)
        for (j in 0..b.length) prev[j] = j

        for (i in 1..a.length) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    v = minOf(v, prevPrev[j - 2] + 1)
                }
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > budget) return budget + 1 // no column can come back under budget
            val tmp = prevPrev; prevPrev = prev; prev = cur; cur = tmp
        }
        return if (prev[b.length] <= budget) prev[b.length] else budget + 1
    }
}
