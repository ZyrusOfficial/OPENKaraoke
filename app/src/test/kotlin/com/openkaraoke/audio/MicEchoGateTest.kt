package com.openkaraoke.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gate is the only thing standing between a karaoke room and a howl, so its rules
 * are pinned here: bleed is rejected, voice is passed, silence toggles nothing.
 */
class MicEchoGateTest {

    private fun gate() = MicEchoGate()

    /** Warm the gate so the bleed learner has seen enough frames. */
    private fun MicEchoGate.warm(hostLevel: Float, micLevel: Float, frames: Int = 60) {
        repeat(frames) { shouldPass(micLevel, hostLevel, nowMs = it * 20L) }
    }

    @Test
    fun `speaker bleed is rejected when the host is loud`() {
        val gate = gate()
        gate.warm(hostLevel = 0.8f, micLevel = 0.22f)
        // 0.22 is ~27% of the host level: exactly the bleed ratio we learn.
        assertFalse(gate.shouldPass(micLevel = 0.22f, hostLevel = 0.8f, nowMs = 2_000))
    }

    @Test
    fun `a singer louder than the bleed is passed`() {
        val gate = gate()
        gate.warm(hostLevel = 0.8f, micLevel = 0.2f)
        assertTrue(gate.shouldPass(micLevel = 0.55f, hostLevel = 0.8f, nowMs = 2_000))
    }

    @Test
    fun `a silent host opens the gate completely`() {
        val gate = gate()
        gate.warm(hostLevel = 0.8f, micLevel = 0.22f)
        gate.shouldPass(micLevel = 0.22f, hostLevel = 0.8f, nowMs = 500)
        // Between songs the room is quiet: talking must get through immediately.
        assertTrue(gate.shouldPass(micLevel = 0.03f, hostLevel = 0f, nowMs = 1_000))
    }

    @Test
    fun `host mute bypasses the gate`() {
        val gate = gate()
        gate.close()
        assertTrue(gate.shouldPass(micLevel = 0.5f, hostLevel = 0.9f, hostingMuted = true))
    }

    @Test
    fun `clip level is never passed`() {
        val gate = gate()
        assertFalse(gate.shouldPass(micLevel = 1.0f, hostLevel = 0.2f))
    }

    @Test
    fun `bleed ratio is learned from the room, not hardcoded`() {
        val quietRoom = gate().apply { warm(hostLevel = 0.9f, micLevel = 0.1f, frames = 400) }
        val loudRoom = gate().apply { warm(hostLevel = 0.9f, micLevel = 0.4f, frames = 400) }
        assertTrue(
            "a room with more leakage must learn a higher ratio",
            loudRoom.bleedRatio > quietRoom.bleedRatio
        )
    }

    @Test
    fun `gate does not chatter on a sustained note`() {
        val gate = gate()
        gate.warm(hostLevel = 0.8f, micLevel = 0.2f)
        // A note that hovers just above the expectation for many frames stays open.
        val passes = (0 until 40).map { i ->
            gate.shouldPass(micLevel = 0.26f, hostLevel = 0.8f, nowMs = 2_000L + i * 20)
        }
        assertTrue("note should open", passes.takeLast(20).any { it })
        assertTrue("note should stay open once started", passes.count { it } >= 20)
    }

    @Test
    fun `rms of silence is zero`() {
        assertEquals(0f, MicEchoGate.rms(ByteArray(2048)), 0.0001f)
    }

    @Test
    fun `rms of full scale is close to one`() {
        // 2048 bytes of alternating +/-32767 samples.
        val pcm = ByteArray(2048) { i -> if (i % 2 == 0) 0xFF.toByte() else 0x7F }
        val level = MicEchoGate.rms(pcm)
        assertTrue("level was $level", level in 0.9f..1.0f)
    }

    @Test
    fun `rms of a quiet signal is small but nonzero`() {
        val pcm = ByteArray(2048)
        for (i in 0 until pcm.size step 2) {
            val sample = 600 // ~1.8% of full scale
            pcm[i] = (sample and 0xFF).toByte()
            pcm[i + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        val level = MicEchoGate.rms(pcm)
        assertTrue("level was $level", level in 0.005f..0.05f)
    }

    @Test
    fun `a cold start with steady bleed never latches open`() {
        // Regression: the first version compared against a band and could latch open
        // while the host-level estimate was still ramping, which is precisely a howl.
        val gate = gate()
        val passes = (0 until 200).map { gate.shouldPass(micLevel = 0.22f, hostLevel = 0.8f, nowMs = it * 20L) }
        assertFalse("bleed must not be transmitted after warm-up", passes.drop(60).any { it })
    }

    @Test
    fun `the gate closes again when the singer stops`() {
        val gate = gate()
        gate.warm(hostLevel = 0.8f, micLevel = 0.2f)
        assertTrue(gate.shouldPass(micLevel = 0.6f, hostLevel = 0.8f, nowMs = 5_000))
        val after = (0 until 6).map { gate.shouldPass(micLevel = 0.2f, hostLevel = 0.8f, nowMs = 5_100L + it) }
        assertFalse("back to bleed levels, the gate must shut", after.last())
    }

    @Test
    fun `a sustained note is not learned away`() {
        // Regression: a long note used to be averaged into the bleed estimate, after which
        // the gate closed on the singer mid-phrase.
        val gate = gate()
        gate.warm(hostLevel = 0.8f, micLevel = 0.2f)
        val passes = (0 until 120).map { i ->
            gate.shouldPass(micLevel = 0.5f, hostLevel = 0.8f, nowMs = 10_000L + i * 20)
        }
        assertTrue("a held note must stay open", passes.takeLast(60).all { it })
    }
}
