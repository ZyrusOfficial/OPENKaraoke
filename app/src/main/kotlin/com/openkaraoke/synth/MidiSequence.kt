package com.openkaraoke.synth

/**
 * A parsed Standard MIDI File (format 0 or 1, PPQ division).
 *
 * Events carry absolute ticks; time conversion goes through the tempo map so a
 * mid-song tempo change lands at the right wall-clock position. Channel events
 * are already resolved (running status applied, note-on vel 0 rewritten to
 * note-off) so the synth engine never looks at wire encoding again.
 *
 * [lyrics] carries the karaoke line/syllable metas (0x05, plus 0x01 from tick
 * 1 on) for the stage's colour-wiping display - see [Lyrics.build].
 *
 * Pure Kotlin - unit tested on the JVM with byte fixtures built in-test.
 */
class MidiSequence(
    val events: List<MidiEvent>,
    val ppq: Int,
    val trackCount: Int,
    val lyrics: List<LyricEvent> = emptyList(),
) {
    /** Highest event tick (end of musical content). */
    val lastTick: Long = events.maxOfOrNull { it.tick } ?: 0L

    private val tempoMap: List<TempoChange> = run {
        val raw = events.filter { it.type == MidiEvent.TYPE_TEMPO }
            .map { TempoChange(it.tick, it.data1) }
        if (raw.isEmpty() || raw[0].tick > 0) {
            listOf(TempoChange(0, DEFAULT_US_PER_QUARTER)) + raw
        } else raw
    }

    /** Wall-clock milliseconds for [tick], honouring tempo changes. */
    fun tickToMs(tick: Long): Long {
        var ms = 0L
        var lastTick = 0L
        var usPerQn = DEFAULT_US_PER_QUARTER
        for (t in tempoMap) {
            if (t.tick >= tick) break
            val segEnd = minOf(t.tick, tick)
            if (segEnd > lastTick) {
                ms += (segEnd - lastTick) * usPerQn / (ppq * 1000L)
                lastTick = segEnd
            }
            usPerQn = t.usPerQuarter
        }
        if (tick > lastTick) ms += (tick - lastTick) * usPerQn / (ppq * 1000L)
        return ms
    }

    /** Content duration in milliseconds (release tails are the engine's business). */
    fun durationMs(): Long = tickToMs(lastTick)

    private class TempoChange(val tick: Long, val usPerQuarter: Int)

    companion object {
        const val DEFAULT_US_PER_QUARTER = 500_000 // 120 BPM

        /**
         * Parses SMF bytes. Throws [IllegalArgumentException] on anything that is
         * not a format 0/1 PPQ MIDI file (SMPTE division is rejected - karaoke
         * files never use it).
         */
        fun parse(bytes: ByteArray): MidiSequence {
            val r = Reader(bytes)
            val magic = r.u32()
            if (magic != 0x4D546864) throw IllegalArgumentException(
                "not a MIDI file (no MThd): magic=0x" + Integer.toHexString(magic) +
                    " size=" + bytes.size
            )
            val hlen = r.u32()
            val format = r.u16()
            val ntrks = r.u16()
            val division = r.u16()
            if (format !in 0..1) throw IllegalArgumentException("unsupported MIDI format $format")
            if (division and 0x8000 != 0) throw IllegalArgumentException("SMPTE time division not supported")
            if (division == 0) throw IllegalArgumentException("MIDI time division is zero")
            r.skip(hlen - 6)

            val events = ArrayList<MidiEvent>(4096)
            val lyrics = ArrayList<LyricEvent>(1024)
            var tracksSeen = 0
            while (r.remaining() >= 8 && tracksSeen < ntrks) {
                val chunk = r.u32()
                val clen = r.u32()
                if (chunk == 0x4D54726B) { // MTrk
                    parseTrack(r, clen, events, lyrics)
                    tracksSeen++
                } else {
                    r.skip(clen) // unknown chunk, skip (spec allows)
                }
            }
            if (tracksSeen == 0) throw IllegalArgumentException("no MTrk chunks found")
            // Stable sort: same-tick events keep file order (note-off before note-on
            // on equal ticks is preserved as written by the sequencer). Lyric metas
            // rely on the same property: a "\r" break keeps its place before the
            // syllable written at the same tick.
            val sorted = events.sortedBy { it.tick }
            return MidiSequence(sorted, division, tracksSeen, lyrics.sortedBy { it.tick })
        }

        private fun parseTrack(
            r: Reader,
            length: Int,
            out: MutableList<MidiEvent>,
            lyrics: MutableList<LyricEvent>,
        ) {
            val end = r.pos + length
            var tick = 0L
            var running = 0
            while (r.pos < end) {
                tick += r.varint()
                var status = r.u8()
                if (status < 0x80) {
                    if (running == 0) throw IllegalArgumentException("data byte with no running status")
                    r.back()
                    status = running
                } else if (status in 0x80..0xEF) {
                    running = status
                } else if (status == 0xF0 || status == 0xF7) {
                    running = 0 // sysex cancels running status; meta events do not
                }
                when {
                    status == 0xFF -> {
                        val metaType = r.u8()
                        val len = r.varint().toInt() // meta/sysex lengths are Int-sized
                        when (metaType) {
                            0x51 -> { // tempo: microseconds per quarter note
                                if (len != 3) throw IllegalArgumentException("bad tempo meta length $len")
                                val us = (r.u8() shl 16) or (r.u8() shl 8) or r.u8()
                                out.add(MidiEvent(tick, MidiEvent.TYPE_TEMPO, 0, us, 0))
                            }
                            0x2F -> r.skip(len) // end of track
                            // Karaoke lyrics: 0x05 (Lyric) always; 0x01 (Text) only
                            // after tick 0 - at tick 0 it is the sequence name.
                            0x05 -> addLyric(lyrics, tick, r, len)
                            0x01 -> if (tick > 0) addLyric(lyrics, tick, r, len) else r.skip(len)
                            else -> r.skip(len)
                        }
                    }
                    status == 0xF0 || status == 0xF7 -> r.skip(r.varint().toInt()) // sysex
                    else -> {
                        val kind = status and 0xF0
                        val channel = status and 0x0F
                        when (kind) {
                            0x80 -> { val k = r.u8(); val v = r.u8(); out.add(MidiEvent(tick, MidiEvent.TYPE_NOTE_OFF, channel, k, v)) }
                            0x90 -> {
                                val k = r.u8(); val v = r.u8()
                                out.add(MidiEvent(tick, if (v == 0) MidiEvent.TYPE_NOTE_OFF else MidiEvent.TYPE_NOTE_ON, channel, k, v))
                            }
                            0xA0 -> r.skip(2) // poly pressure - ignored
                            0xB0 -> { val cc = r.u8(); val v = r.u8(); out.add(MidiEvent(tick, MidiEvent.TYPE_CONTROL, channel, cc, v)) }
                            0xC0 -> { val p = r.u8(); out.add(MidiEvent(tick, MidiEvent.TYPE_PROGRAM, channel, p, 0)) }
                            0xD0 -> r.skip(1) // channel pressure - ignored
                            0xE0 -> { val l = r.u8(); val h = r.u8(); out.add(MidiEvent(tick, MidiEvent.TYPE_PITCH_BEND, channel, (h shl 7) or l, 0)) }
                            else -> throw IllegalArgumentException("unknown MIDI status 0x" + Integer.toHexString(status))
                        }
                    }
                }
            }
            if (r.pos != end) throw IllegalArgumentException("track length mismatch")
        }

        /** Read a lyric meta payload, decode it, and keep it unless it is empty. */
        private fun addLyric(
            out: MutableList<LyricEvent>,
            tick: Long,
            r: Reader,
            len: Int,
        ) {
            val raw = ByteArray(len)
            for (i in 0 until len) raw[i] = r.u8().toByte()
            // Strip only NULs (writers pad with them); spaces are content - the
            // trailing space of a syllable is what separates words on screen.
            val text = String(raw, Charsets.UTF_8).trim('\u0000')
            if (text.isNotEmpty()) out.add(LyricEvent(tick, text))
        }
    }

    /** Bounds-checked byte cursor over the whole file. */
    private class Reader(private val b: ByteArray) {
        var pos = 0

        fun remaining(): Int = b.size - pos

        fun u8(): Int {
            if (pos >= b.size) throw IllegalArgumentException("MIDI truncated")
            val v = b[pos].toInt() and 0xFF
            pos++
            return v
        }

        fun back() { pos-- }

        // Explicit locals: the wire order is left-to-right by definition, and
        // reading it as four statements makes that unarguable.
        fun u16(): Int {
            val hi = u8()
            val lo = u8()
            return (hi shl 8) or lo
        }

        fun u32(): Int {
            val b1 = u8()
            val b2 = u8()
            val b3 = u8()
            val b4 = u8()
            return (b1 shl 24) or (b2 shl 16) or (b3 shl 8) or b4
        }

        fun skip(n: Int) {
            if (n < 0 || pos + n > b.size) throw IllegalArgumentException("MIDI skip out of bounds")
            pos += n
        }

        fun varint(): Long {
            var v = 0L
            while (true) {
                val c = u8()
                v = (v shl 7) or (c and 0x7F).toLong()
                if (c and 0x80 == 0) return v
            }
        }
    }
}

/** One resolved MIDI event at an absolute tick. */
class MidiEvent(
    val tick: Long,
    val type: Int,
    val channel: Int,
    val data1: Int,
    val data2: Int,
) {
    companion object {
        const val TYPE_NOTE_ON = 1
        const val TYPE_NOTE_OFF = 2
        const val TYPE_PROGRAM = 3
        const val TYPE_CONTROL = 4
        const val TYPE_PITCH_BEND = 5
        const val TYPE_TEMPO = 6
    }
}
