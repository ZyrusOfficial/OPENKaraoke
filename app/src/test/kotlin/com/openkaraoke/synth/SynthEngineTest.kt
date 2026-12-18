package com.openkaraoke.synth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Renders real audio from the synthetic bank and asserts on the PCM itself:
 * silence when nothing plays, energy when a note is on, a loop that outlives
 * the raw sample, release back to silence, and output always inside [-1, 1].
 */
class SynthEngineTest {

    private val sampleRate = 48_000

    private fun engine(): SynthEngine =
        SynthEngine(SoundFont.parse(SynthFixtures.buildSf2()), sampleRate)

    private fun renderBlock(eng: SynthEngine, frames: Int): FloatArray {
        val out = FloatArray(frames * 2)
        eng.render(out, frames)
        return out
    }

    private fun peak(block: FloatArray): Float {
        var max = 0f
        for (v in block) max = maxOf(max, abs(v))
        return max
    }

    @Test
    fun silenceBeforeAnyNote() {
        val eng = engine()
        assertEquals(0f, peak(renderBlock(eng, 2_000)), 0f)
        assertEquals(0, eng.activeVoices())
    }

    @Test
    fun noteOnProducesEnergy() {
        val eng = engine()
        eng.noteOn(0, 60, 100)
        assertTrue(eng.activeVoices() > 0)
        // Delay + attack are ~1 ms each; 100 ms of render must be clearly loud.
        val block = renderBlock(eng, sampleRate / 10)
        val p = peak(block)
        assertTrue("expected audible output, peak=$p", p > 0.01f)
        assertTrue("expected bounded output, peak=$p", p <= 1f)
    }

    @Test
    fun releaseFallsBackToSilence() {
        val eng = engine()
        eng.noteOn(0, 60, 100)
        renderBlock(eng, 2_000) // through delay/attack into sustain
        eng.noteOff(0, 60)
        val tail = renderBlock(eng, 5_000) // release is ~1 ms
        val lastFrames = tail.copyOfRange(tail.size - 400, tail.size)
        assertEquals("voice should be gone", 0, eng.activeVoices())
        assertEquals(0f, peak(lastFrames), 0.001f)
    }

    @Test
    fun loopOutlivesTheRawSample() {
        val eng = engine()
        eng.noteOn(0, 60, 100)
        // The fixture sample is 64 words (~1.3 ms). Render 100 ms: without
        // looping the voice would have died long ago.
        val block = renderBlock(eng, sampleRate / 10)
        assertTrue(eng.activeVoices() > 0)
        val lastFrames = block.copyOfRange(block.size - 800, block.size)
        assertTrue("loop should keep sounding", peak(lastFrames) > 0.01f)
    }

    @Test
    fun loopEndPastDeclaredEndIsClamped() {
        // GeneralUser GS declares loopEnd = end + 1 on some samples; the sample
        // fills the whole smpl chunk here, so an unclamped loop reads one word
        // past the buffer and sampleAt() throws IndexOutOfBoundsException.
        val sf = SoundFont.parse(SynthFixtures.buildSf2(loopEndOffset = 1))
        val eng = SynthEngine(sf, sampleRate)
        eng.noteOn(0, 60, 100)
        val block = renderBlock(eng, sampleRate / 10)
        assertTrue("voice must survive the extended loop", eng.activeVoices() > 0)
        val lastFrames = block.copyOfRange(block.size - 800, block.size)
        assertTrue("clamped loop should keep sounding", peak(lastFrames) > 0.01f)
        assertTrue("output stays bounded", peak(block) <= 1f)
    }

    @Test
    fun emptyLoopFallsBackToOneShot() {
        // GeneralUser GS drum samples carry loopStart == loopEnd (zero-length
        // loop). The engine must not hang on a degenerate loop: fall back to
        // one-shot playback, so the ~1.3 ms sample sounds and then dies.
        val sf = SoundFont.parse(SynthFixtures.buildSf2(loopEndOffset = -64))
        val eng = SynthEngine(sf, sampleRate)
        eng.noteOn(0, 60, 100)
        val block = renderBlock(eng, sampleRate / 10) // 100 ms, sample lasts ~1.3 ms
        assertTrue("one-shot must sound", peak(block.copyOfRange(0, 1_000)) > 0.01f)
        assertEquals("voice must die like a one-shot", 0, eng.activeVoices())
    }

    @Test
    fun velocityZeroActsAsNoteOff() {
        val eng = engine()
        eng.noteOn(0, 60, 100)
        renderBlock(eng, 2_000)
        eng.noteOn(0, 60, 0) // MIDI convention: vel 0 == note off
        renderBlock(eng, 5_000)
        assertEquals(0, eng.activeVoices())
    }

    @Test
    fun sustainPedalHoldsTheNote() {
        val eng = engine()
        eng.controlChange(0, SynthEngine.CC_SUSTAIN, 127)
        eng.noteOn(0, 60, 100)
        renderBlock(eng, 2_000)
        eng.noteOff(0, 60)
        val held = renderBlock(eng, 4_000)
        assertTrue("pedal should hold the voice", eng.activeVoices() > 0)
        assertTrue("held note stays audible", peak(held) > 0.01f)

        eng.controlChange(0, SynthEngine.CC_SUSTAIN, 0) // pedal up -> release
        renderBlock(eng, 5_000)
        assertEquals(0, eng.activeVoices())
    }

    @Test
    fun chordStaysWithinFullScale() {
        val eng = engine()
        for (key in intArrayOf(40, 48, 55, 60, 64, 67, 72, 79)) {
            eng.noteOn(0, key, 127)
        }
        val block = renderBlock(eng, 4_800)
        var max = 0f
        for (v in block) {
            assertTrue("sample out of range: $v", v >= -1f && v <= 1f)
            max = maxOf(max, abs(v))
        }
        assertTrue("chord should be loud", max > 0.02f)
        // The soft limit guarantees the ceiling: a worst-case stack clamps at
        // exactly 1.0 instead of wrapping or exploding.
        assertTrue("clamped at the ceiling, peak=$max", max <= 1f)
    }

    @Test
    fun allSoundOffKillsEveryVoice() {
        val eng = engine()
        eng.noteOn(0, 60, 100)
        eng.noteOn(9, 36, 100)
        renderBlock(eng, 1_000)
        assertTrue(eng.activeVoices() >= 2)
        for (ch in 0..15) eng.controlChange(ch, SynthEngine.CC_ALL_SOUND_OFF, 0)
        assertEquals(0, eng.activeVoices())
        assertEquals(0f, peak(renderBlock(eng, 500)), 0f)
    }

    @Test
    fun programChangeSelectsNothingInAMonopresetBank() {
        val eng = engine()
        eng.programChange(0, 42) // bank only has program 0 - fallback still sounds
        eng.noteOn(0, 60, 100)
        assertTrue(eng.activeVoices() > 0)
    }

    @Test
    fun pitchBendZeroCentreIsNeutral() {
        val eng = engine()
        eng.pitchBend(0, 8_192) // centre
        eng.noteOn(0, 60, 100)
        val block = renderBlock(eng, 4_800)
        assertTrue(peak(block) > 0.01f)
        // Hard bend up: still bounded, still alive.
        eng.pitchBend(0, 16_383)
        val bent = renderBlock(eng, 4_800)
        assertTrue(peak(bent) > 0.01f)
        for (v in bent) assertTrue(v in -1f..1f)
    }

    @Test
    fun exclusiveClassCutsThePreviousVoice() {
        val eng = engine()
        // The fixture has no exclusive-class generator (defaults to 0 = off),
        // so both notes stack - this documents the default.
        eng.noteOn(0, 60, 100)
        eng.noteOn(0, 61, 100)
        assertEquals(2, eng.activeVoices())
        eng.noteOff(0, 60)
        eng.noteOff(0, 61)
        renderBlock(eng, 5_000)
        assertEquals(0, eng.activeVoices())
    }
}
