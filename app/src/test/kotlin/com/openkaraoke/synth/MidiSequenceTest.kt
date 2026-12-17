package com.openkaraoke.synth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MidiSequenceTest {

    // ------------------------------------------------------------ fixtures

    /** Big-endian helpers for SMF wire bytes. */
    private fun u16(v: Int) = byteArrayOf(((v shr 8) and 0xFF).toByte(), (v and 0xFF).toByte())
    private fun u32(v: Int) = byteArrayOf(
        ((v shr 24) and 0xFF).toByte(), ((v shr 16) and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(), (v and 0xFF).toByte(),
    )

    private fun varint(v: Int): ByteArray {
        val out = ArrayList<Byte>(4)
        var value = v
        out.add((value and 0x7F).toByte())
        value = value shr 7
        while (value > 0) {
            out.add(((value and 0x7F) or 0x80).toByte())
            value = value shr 7
        }
        return out.reversed().toByteArray()
    }

    private fun track(vararg bytes: Int): ByteArray {
        val body = bytes.map { it.toByte() }.toByteArray()
        return "MTrk".toByteArray(Charsets.US_ASCII) + u32(body.size) + body
    }

    private fun smf(vararg tracks: ByteArray, division: Int = 480, format: Int = 0): ByteArray {
        val header = "MThd".toByteArray(Charsets.US_ASCII) +
            u32(6) + u16(format) + u16(tracks.size) + u16(division)
        return header + tracks.fold(byteArrayOf()) { acc, t -> acc + t }
    }

    /** A meta event: delta + 0xFF + type + length + UTF-8 payload. */
    private fun meta(delta: Int, type: Int, text: String): ByteArray {
        val payload = text.toByteArray(Charsets.UTF_8)
        return varint(delta) + byteArrayOf(0xFF.toByte(), type.toByte()) +
            varint(payload.size) + payload
    }

    private fun rawTrack(body: ByteArray): ByteArray =
        "MTrk".toByteArray(Charsets.US_ASCII) + u32(body.size) + body

    // -------------------------------------------------------------- tests

    @Test
    fun parsesBasicNoteOnOff() {
        val bytes = smf(
            track(
                *varint(0).map { it.toInt() }.toIntArray(),
                0x90, 60, 100,             // note on ch0 key60 vel100
                *varint(480).map { it.toInt() }.toIntArray(),
                0x80, 60, 0,               // note off
                *varint(0).map { it.toInt() }.toIntArray(),
                0xFF, 0x2F, 0x00,          // end of track
            )
        )
        val seq = MidiSequence.parse(bytes)
        assertEquals(1, seq.trackCount)
        assertEquals(480, seq.ppq)
        // End-of-track meta carries no event of its own: exactly on + off.
        assertEquals("events=${seq.events.map { it.type to it.tick }}", 2, seq.events.size)
        val on = seq.events[0]
        assertEquals(MidiEvent.TYPE_NOTE_ON, on.type)
        assertEquals(0, on.channel)
        assertEquals(60, on.data1)
        assertEquals(100, on.data2)
        assertEquals(0L, on.tick)
        val off = seq.events[1]
        assertEquals(MidiEvent.TYPE_NOTE_OFF, off.type)
        assertEquals(480L, off.tick)
    }

    @Test
    fun tickToMsUsesTempoMap() {
        // Default tempo: 480 ticks at ppq 480 = one quarter = 500_000 us = 500 ms.
        val defaultTempo = smf(
            track(
                *varint(0).map { it.toInt() }.toIntArray(),
                0x90, 60, 100,
                *varint(480).map { it.toInt() }.toIntArray(),
                0x80, 60, 0,
            )
        )
        val dseq = MidiSequence.parse(defaultTempo)
        assertEquals("default@480", 500L, dseq.tickToMs(480))
        assertEquals("default@0", 0L, dseq.tickToMs(0))
        assertEquals("default duration", 500L, dseq.durationMs())

        // 60 BPM set at tick 0: a quarter takes 1_000_000 us = 1000 ms.
        val slow = smf(
            track(
                *varint(0).map { it.toInt() }.toIntArray(),
                0xFF, 0x51, 0x03, 0x0F, 0x42, 0x40, // 1_000_000 us per quarter
                *varint(480).map { it.toInt() }.toIntArray(),
                0x90, 60, 100,
                *varint(480).map { it.toInt() }.toIntArray(),
                0x80, 60, 0,
            )
        )
        val slowSeq = MidiSequence.parse(slow)
        assertEquals("slow@480", 1000L, slowSeq.tickToMs(480))
        assertEquals("slow duration", 2000L, slowSeq.durationMs())
    }

    @Test
    fun runningStatusSurvivesMetaEvents() {
        // After a note-on, data bytes reuse 0x90; a meta event must NOT cancel that.
        val bytes = smf(
            track(
                *varint(0).map { it.toInt() }.toIntArray(),
                0x90, 60, 100,                      // running status armed: 0x90
                *varint(10).map { it.toInt() }.toIntArray(),
                62, 90,                             // running: note on key62
                *varint(10).map { it.toInt() }.toIntArray(),
                0xFF, 0x51, 0x03, 0x07, 0xA1, 0x20, // tempo meta (must not cancel)
                *varint(10).map { it.toInt() }.toIntArray(),
                60, 0,                              // running: note on vel0 == note off
            )
        )
        val seq = MidiSequence.parse(bytes)
        val shape = seq.events.map { "${it.type}@${it.tick}" }
        assertEquals("events=$shape", 4, seq.events.size)
        assertEquals(MidiEvent.TYPE_NOTE_ON, seq.events[0].type)
        assertEquals(MidiEvent.TYPE_NOTE_ON, seq.events[1].type)
        assertEquals(62, seq.events[1].data1)
        assertEquals(90, seq.events[1].data2)
        assertEquals(MidiEvent.TYPE_TEMPO, seq.events[2].type)
        // Velocity-0 note-on is rewritten to a real note-off.
        assertEquals(MidiEvent.TYPE_NOTE_OFF, seq.events[3].type)
        assertEquals(60, seq.events[3].data1)
    }

    @Test
    fun formatOneHeaderParsesMultipleTracks() {
        val bytes = smf(
            track(
                *varint(0).map { it.toInt() }.toIntArray(),
                0xFF, 0x51, 0x03, 0x07, 0xA1, 0x20,
                *varint(0).map { it.toInt() }.toIntArray(),
                0xFF, 0x2F, 0x00,
            ),
            track(
                *varint(0).map { it.toInt() }.toIntArray(),
                0x91, 64, 80, // ch1 note on
                *varint(120).map { it.toInt() }.toIntArray(),
                0x81, 64, 0,
            ),
            format = 1,
        )
        val seq = MidiSequence.parse(bytes)
        assertEquals(2, seq.trackCount)
        assertTrue(seq.events.any { it.channel == 1 && it.type == MidiEvent.TYPE_NOTE_ON })
        // Tempo 500,000 µs per quarter = 120 BPM: 120/480 quarter * 500 ms = 125 ms.
        assertEquals("fmt1@120", 125L, seq.tickToMs(120))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonMidiBytes() {
        MidiSequence.parse("definitely not midi".toByteArray())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsSmpteDivision() {
        MidiSequence.parse(smf(track(0xFF, 0x2F, 0x00), division = 0xE728))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsFormatTwo() {
        MidiSequence.parse(smf(track(0xFF, 0x2F, 0x00), format = 2))
    }

    @Test
    fun emptyTrackStillParses() {
        val empty = track(*varint(0).map { it.toInt() }.toIntArray(), 0xFF, 0x2F, 0x00)
        val seq = MidiSequence.parse(smf(empty))
        assertEquals(0, seq.events.size)
        assertEquals(0L, seq.durationMs())
    }

    @Test
    fun extractsLyricEvents() {
        // Track/sequence names are not lyrics: 0x03 never counts, and 0x01 at
        // tick 0 is the sequence name. From tick 1 on, 0x01 is lyric text
        // (some .kar writers use it alongside the dedicated 0x05 meta).
        val body = meta(0, 0x03, "Name") +
            meta(0, 0x01, "SeqN") +
            meta(100, 0x05, "Ba") +
            meta(50, 0x05, "\r") +           // line break (the catalog's convention)
            meta(0, 0x05, "Tu") +            // same tick as the break
            meta(50, 0x01, "note ") +        // text meta after tick 0: kept, spaces kept
            meta(50, 0x05, "x\u0000") +      // writers pad with NULs: stripped
            meta(50, 0x05, "") +             // empty payload: dropped
            varint(0) + byteArrayOf(0xFF.toByte(), 0x2F, 0x00) // end of track
        val seq = MidiSequence.parse(smf(rawTrack(body)))
        assertEquals(
            listOf(
                LyricEvent(100, "Ba"),
                LyricEvent(150, "\r"),
                LyricEvent(150, "Tu"),
                LyricEvent(200, "note "),
                LyricEvent(250, "x"),
            ),
            seq.lyrics,
        )
        // Lyric metas must not leak into the synth's note stream.
        assertEquals(0, seq.events.size)
    }
}
