package com.openkaraoke.synth

/**
 * One lyric meta event exactly as written in the file (absolute tick).
 *
 * The catalog's .kar/.mid files carry lyrics as SMF meta events: 0x05 (Lyric)
 * everywhere, plus 0x01 (Text) from tick 1 on - 0x01 at tick 0 is the sequence
 * name, not a lyric. Line breaks arrive as standalone "\r" events, often at the
 * same tick as the first syllable of the next line.
 */
data class LyricEvent(val tick: Long, val text: String)

/** One displayable fragment of a line with its absolute start time in ms. */
data class LyricSyllable(val startMs: Long, val text: String)

/**
 * One rendered lyric line. [charStarts][i] is the offset of syllable i inside
 * [text]; [endMs] is when the stage moves on to the next line (the next line's
 * start, or the song's end for the last line).
 */
data class LyricLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val syllables: List<LyricSyllable>,
    val charStarts: List<Int>,
)

/**
 * Lyrics grouped into lines and converted to the millisecond domain.
 *
 * The wipe model is per character with three states, so a render is exactly
 * three spans over [LyricLine.text]:
 *  - white  - fully sung                     `[0, sungEnd)`
 *  - yellow - inside the actively sung syllable `[sungEnd, wipeEnd)`
 *  - grey   - not reached yet                `[wipeEnd, text.length)`
 *
 * Both boundaries are monotonic in [posMs], which is what makes the stage a
 * pure function of the playback clock (no animation state, no drift).
 */
class LyricsTimeline(
    val lines: List<LyricLine>,
    val durationMs: Long,
) {
    /** Index of the line on screen at [posMs]; -1 during intro/outro. */
    fun lineIndexAt(posMs: Long): Int {
        if (lines.isEmpty() || posMs < 0 || posMs >= durationMs) return -1
        var idx = -1
        for (i in lines.indices) {
            if (lines[i].startMs <= posMs) idx = i else break
        }
        return idx
    }

    fun lineAt(posMs: Long): LyricLine? = lineIndexAt(posMs).takeIf { it >= 0 }?.let { lines[it] }

    /** End of the white region: characters of syllables whose end has passed. */
    fun sungEnd(line: LyricLine, posMs: Long): Int {
        var end = 0
        for (i in line.syllables.indices) {
            if (syllableEndMs(line, i) <= posMs) end = charEnd(line, i)
        }
        return end
    }

    /** End of the yellow region: [sungEnd] plus the active syllable's partial wipe. */
    fun wipeEnd(line: LyricLine, posMs: Long): Int {
        val sung = sungEnd(line, posMs)
        for (i in line.syllables.indices) {
            val s = line.syllables[i].startMs
            val e = syllableEndMs(line, i)
            if (s <= posMs && posMs < e) {
                val len = charEnd(line, i) - line.charStarts[i]
                val frac = (posMs - s).toDouble() / (e - s)
                return sung + (len * frac).toInt()
            }
        }
        return sung
    }

    private fun charEnd(line: LyricLine, i: Int): Int =
        if (i + 1 < line.syllables.size) line.charStarts[i + 1] else line.text.length

    /**
     * Syllable i ends when the next one starts. The last syllable of a line is
     * capped so a long instrumental tail cannot leave it yellow forever.
     */
    private fun syllableEndMs(line: LyricLine, i: Int): Long {
        if (i + 1 < line.syllables.size) return line.syllables[i + 1].startMs
        return minOf(line.endMs, line.syllables[i].startMs + LAST_SYLLABLE_MS)
    }

    companion object {
        /** How long the final syllable of a line may stay "active" (yellow). */
        const val LAST_SYLLABLE_MS = 800L
    }
}

/** Turns raw [LyricEvent]s into a renderable [LyricsTimeline]. */
object Lyrics {

    /**
     * Line breaks as written by .kar exporters: CR, LF and backslash. Slash
     * and pipe are deliberately NOT breaks - they occur inside real lyric
     * text ("and/or", "AC/DC") and would shatter lines into pieces.
     */
    private fun isBreak(c: Char) = c == '\r' || c == '\n' || c == '\\'

    /**
     * Group [events] (absolute ticks, ascending) into lines and convert them
     * to milliseconds with [tickToMs]. A break flushes the current line;
     * breaks with nothing on either side are dropped, so the common
     * `"\r"` + syllable-at-the-same-tick pattern never yields an empty line.
     */
    fun build(
        events: List<LyricEvent>,
        tickToMs: (Long) -> Long,
        durationMs: Long,
    ): LyricsTimeline {
        val lines = ArrayList<LyricLine>()
        var syllables = ArrayList<LyricSyllable>()
        var charStarts = ArrayList<Int>()
        val text = StringBuilder()

        fun flush() {
            if (syllables.isNotEmpty()) {
                lines.add(
                    LyricLine(
                        startMs = syllables.first().startMs,
                        endMs = durationMs, // patched: next line's start, or the song end
                        text = text.toString(),
                        syllables = syllables.toList(),
                        charStarts = charStarts.toList(),
                    )
                )
                syllables = ArrayList()
                charStarts = ArrayList()
                text.setLength(0)
            }
        }

        for (ev in events) {
            fun emit(part: String) {
                if (part.isEmpty()) return
                charStarts.add(text.length)
                syllables.add(LyricSyllable(tickToMs(ev.tick), part))
                text.append(part)
            }
            var seg = 0
            for (i in ev.text.indices) {
                if (isBreak(ev.text[i])) {
                    emit(ev.text.substring(seg, i))
                    seg = i + 1
                    flush()
                }
            }
            emit(ev.text.substring(seg))
        }
        flush()

        // endMs: the next line's start (the last line keeps the song's end).
        val timed = ArrayList<LyricLine>(lines.size)
        for (i in lines.indices) {
            val end = if (i + 1 < lines.size) lines[i + 1].startMs else durationMs
            timed.add(lines[i].copy(endMs = maxOf(lines[i].startMs, end)))
        }
        return LyricsTimeline(timed, durationMs)
    }
}
