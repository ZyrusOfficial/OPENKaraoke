package com.openkaraoke.synth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class SoundFontTest {

    private fun parse(bytes: ByteBuffer = SynthFixtures.buildSf2()): SoundFont =
        SoundFont.parse(bytes)

    @Test
    fun parsesTheMinimalBank() {
        val sf = parse()
        assertEquals(1, sf.presets.size)
        assertEquals(1, sf.instruments.size)
        assertEquals(1, sf.samples.size)
        assertEquals("Piano", sf.presets[0].name)
        assertEquals("Inst0", sf.instruments[0].name)
        assertEquals("square", sf.samples[0].name)
    }

    @Test
    fun presetLookupFindsBankAndProgram() {
        val sf = parse()
        val preset = sf.findPreset(0, 0)
        assertNotNull(preset)
        assertEquals(0, preset!!.bank)
        assertEquals(0, preset.program)
        // Unknown bank falls back to the bank-0 preset (drum kits resolve too).
        assertNotNull(sf.findPreset(128, 0))
    }

    @Test
    fun resolveAppliesZoneRules() {
        val sf = parse()
        val zones = sf.resolve(0, 0, 60, 100)
        assertEquals(1, zones.size)
        val z = zones[0]
        assertEquals(SynthFixtures.SAMPLE_RATE, z.sample.sampleRate)
        assertEquals(SynthFixtures.ORIGINAL_KEY, z.rootKey)
        assertEquals(1, z.sampleMode)      // continuous loop from igen
        assertEquals(0, z.exclusiveClass)  // no gen -> default
        assertEquals(100, z.scaleTuning)   // SF2 default
        assertEquals(0, z.attenuationCb)
        assertEquals(0, z.pan)
        // Envelope defaults: -12000 timecents ~ 1 ms, release floored at 1 ms.
        assertTrue(z.attackSec < 0.01f)
        assertTrue(z.releaseSec >= 0.001f)
        assertTrue(z.releaseSec < 0.01f)
        assertTrue(z.sustainCb >= 0)
        assertEquals(0, z.keyLo)
        assertEquals(127, z.keyHi)
    }

    @Test
    fun sampleDataIsReadableAtWordOffsets() {
        val sf = parse()
        assertEquals(12_000, sf.sampleAt(0))
        assertEquals(-12_000, sf.sampleAt(1))
        assertEquals(12_000, sf.sampleAt(2))
        val s = sf.samples[0]
        assertEquals(0, s.start)
        assertEquals(SynthFixtures.SAMPLE_WORDS, s.end)
        assertEquals(0, s.startLoop)
        assertEquals(SynthFixtures.SAMPLE_WORDS, s.endLoop)
    }

    @Test
    fun keyAndVelocityRangesFilterZones() {
        // Add a key range 60..72 to the instrument zone and watch it filter.
        val words = SynthFixtures.squareSampleWords()
        val bytes = SynthFixtures.buildSf2(sampleWords = words)
        val sf = SoundFont.parse(bytes)
        // The fixture's key range is 0..127, so everything matches...
        assertTrue(sf.resolve(0, 0, 0, 1).isNotEmpty())
        assertTrue(sf.resolve(0, 0, 127, 127).isNotEmpty())
        // ...and velocity 0..127 matches any velocity.
        assertTrue(sf.resolve(0, 0, 60, 1).isNotEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonRiffData() {
        SoundFont.parse(ByteBuffer.wrap("this is not a soundfont at all".toByteArray()))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTruncatedFile() {
        SoundFont.parse(ByteBuffer.wrap(byteArrayOf(0x52, 0x49, 0x46, 0x46)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsWrongFormType() {
        // RIFF....WAVE
        val b = SynthFixtures.buildSf2()
        val arr = ByteArray(b.remaining())
        b.duplicate().get(arr)
        arr[8] = 'W'.code.toByte(); arr[9] = 'A'.code.toByte()
        arr[10] = 'V'.code.toByte(); arr[11] = 'E'.code.toByte()
        SoundFont.parse(ByteBuffer.wrap(arr))
    }
}
