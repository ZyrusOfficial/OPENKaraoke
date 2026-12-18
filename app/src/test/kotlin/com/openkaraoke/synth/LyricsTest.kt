package com.openkaraoke.synth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Goldens for the lyric wipe. Ticks equal milliseconds here (identity tempo)
 * so every expected number is readable; the tempo conversion itself is
 * covered by [MidiSequenceTest.tickToMsUsesTempoMap].
 */
class LyricsTest {

    private val idTempo: (Long) -> Long = { it }

    private fun ev(tick: Long, text: String) = LyricEvent(tick, text)

    private fun line(
        startMs: Long = 1000,
        endMs: Long = 5000,
        text: String = "Bakit ",
        syllables: List<LyricSyllable>,
    ): LyricLine {
        val starts = ArrayList<Int>(syllables.size)
        var n = 0
        for (s in syllables) {
            starts.add(n)
            n += s.text.length
        }
        return LyricLine(startMs, endMs, text, syllables, starts)
    }

    private val sampleLine = line(
        // Mirrors splitsLinesOnCarriageReturn: the next line starts at 1200.
        endMs = 1200,
        syllables = listOf(LyricSyllable(1000, "Ba"), LyricSyllable(1100, "kit ")),
    )

    private fun sampleTimeline() = LyricsTimeline(listOf(sampleLine), durationMs = 5000)

    // -------------------------------------------------------------- building

    @Test
    fun splitsLinesOnCarriageReturn() {
        val tl = Lyrics.build(
            listOf(
                ev(1000, "Ba"),
                ev(1100, "kit "),
                ev(1200, "\r"),
                ev(1200, "Tu"),
                ev(1300, "li"),
            ),
            idTempo,
            durationMs = 5000,
        )
        assertEquals(2, tl.lines.size)
        val l0 = tl.lines[0]
        assertEquals("Bakit ", l0.text)
        assertEquals(1000L, l0.startMs)
        assertEquals(1200L, l0.endMs) // vacated when line 1 starts
        assertEquals(listOf(0, 2), l0.charStarts)
        val l1 = tl.lines[1]
        assertEquals("Tuli", l1.text)
        assertEquals(1200L, l1.startMs)
        assertEquals(5000L, l1.endMs) // last line runs to the song's end
    }

    @Test
    fun sameTickBreakAndSyllableYieldNoEmptyLine() {
        // The catalog's actual pattern: "\r" and the next syllable share a tick.
        val tl = Lyrics.build(listOf(ev(3180, "\r"), ev(3180, "Tu")), idTempo, 5000)
        assertEquals(1, tl.lines.size)
        assertEquals("Tu", tl.lines[0].text)
        assertEquals(3180L, tl.lines[0].startMs)
    }

    @Test
    fun emptyBreaksAreDropped() {
        val tl = Lyrics.build(listOf(ev(0, "\r"), ev(0, "\r"), ev(100, "Hi")), idTempo, 1000)
        assertEquals(1, tl.lines.size)
        assertEquals("Hi", tl.lines[0].text)
        assertEquals(100L, tl.lines[0].startMs)
    }

    @Test
    fun slashAndPipeAreNotBreaks() {
        // Real lyric text contains both; only CR/LF/backslash break a line.
        val tl = Lyrics.build(listOf(ev(0, "and/or|wait")), idTempo, 1000)
        assertEquals(1, tl.lines.size)
        assertEquals("and/or|wait", tl.lines[0].text)
    }

    @Test
    fun backslashBreaksLines() {
        val tl = Lyrics.build(listOf(ev(0, "a\\"), ev(50, "b")), idTempo, 1000)
        assertEquals(2, tl.lines.size)
        assertEquals("a", tl.lines[0].text)
        assertEquals("b", tl.lines[1].text)
    }

    @Test
    fun emptyEventsYieldEmptyTimeline() {
        val tl = Lyrics.build(emptyList(), idTempo, 1000)
        assertEquals(0, tl.lines.size)
        assertEquals(-1, tl.lineIndexAt(0))
        assertNull(tl.lineAt(500))
    }

    // ------------------------------------------------------------ navigation

    @Test
    fun lineIndexCoversIntroAndOutro() {
        val tl = Lyrics.build(listOf(ev(1000, "Ba"), ev(1500, "\r"), ev(1500, "Go")), idTempo, 5000)
        assertEquals(-1, tl.lineIndexAt(0))       // intro
        assertEquals(-1, tl.lineIndexAt(999))     // still intro
        assertEquals(0, tl.lineIndexAt(1000))     // first line starts
        assertEquals(0, tl.lineIndexAt(1499))     // gap still belongs to line 0
        assertEquals(1, tl.lineIndexAt(1500))     // second line takes over
        assertEquals(1, tl.lineIndexAt(4999))     // last line until the end
        assertEquals(-1, tl.lineIndexAt(5000))    // outro
        assertEquals(-1, tl.lineIndexAt(-5))
    }

    // ----------------------------------------------------------------- wipe

    @Test
    fun wipeProgressionAcrossSyllables() {
        val tl = sampleTimeline()
        val l = sampleLine
        // Syllable ends: "Ba" ends at 1100 (next start); "kit " at min(5000, 1900).
        assertEquals(0, tl.sungEnd(l, 1050))   // nothing fully sung yet
        assertEquals(0, tl.wipeEnd(l, 1000))   // exact start: grey, wipe begins next ms
        assertEquals(1, tl.wipeEnd(l, 1050))   // half of "Ba" is yellow
        assertEquals(2, tl.sungEnd(l, 1100))   // "Ba" done -> white
        assertEquals(2, tl.wipeEnd(l, 1100))   // next syllable just starting: no head yet
        assertEquals(4, tl.wipeEnd(l, 1150))   // half of "kit " yellow
        assertEquals(6, tl.sungEnd(l, 1200))   // line fully sung
        assertEquals(6, tl.wipeEnd(l, 1200))
        // Monotonicity - the render is three ordered spans at every position.
        var prevSung = -1
        var prevWipe = -1
        for (pos in 0L..2500L step 25) {
            val s = tl.sungEnd(l, pos)
            val w = tl.wipeEnd(l, pos)
            assert(s >= prevSung) { "sung went backwards at $pos" }
            assert(w >= s) { "wipe ($w) before sung ($s) at $pos" }
            prevSung = s
            prevWipe = w
        }
        assertEquals(prevWipe, tl.wipeEnd(l, 2500))
    }

    @Test
    fun lastSyllableCannotStickYellowThroughTheGap() {
        // One syllable, then a long instrumental tail before the song ends.
        val tl = LyricsTimeline(
            listOf(line(text = "Yo", syllables = listOf(LyricSyllable(1000, "Yo")))),
            durationMs = 5000,
        )
        val l = tl.lines[0]
        // Capped at start + LAST_SYLLABLE_MS (1800), not at endMs (5000).
        assertEquals(2, tl.sungEnd(l, 2000))
        assertEquals(2, tl.wipeEnd(l, 2000))
        assertEquals(0, tl.sungEnd(l, 1799))
        assertEquals(1, tl.wipeEnd(l, 1799))  // 799/800 through -> 1 of 2 chars yellow
        assertEquals(2, tl.sungEnd(l, 1800))  // done exactly at the cap
        assertEquals(2, tl.wipeEnd(l, 1800))
    }

    @Test
    fun introPreviewRendersFirstLineAllGrey() {
        val tl = Lyrics.build(listOf(ev(1000, "Ba")), idTempo, 5000)
        val idx = tl.lineIndexAt(400) // intro
        assertEquals(-1, idx)
        val preview = tl.lines.firstOrNull()
        assertEquals(0, tl.sungEnd(preview!!, 400))
        assertEquals(0, tl.wipeEnd(preview, 400))
    }
}
