package com.openkaraoke.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The guest-side suppressor decides what the network ever sees. Its contract:
 * a steady bed of room sound is not transmitted, a singer is.
 */
class EchoSuppressorTest {

    private fun warm(suppressor: EchoSuppressor, level: Float, frames: Int = 40) {
        repeat(frames) { suppressor.shouldTransmit(level) }
    }

    @Test
    fun `the first frames define the room and are not transmitted`() {
        val suppressor = EchoSuppressor()
        val sent = (0 until 10).map { suppressor.shouldTransmit(0.3f) }
        assertTrue("nothing should go out before the floor is known", sent.none { it })
    }

    @Test
    fun `steady speaker bleed is suppressed`() {
        val suppressor = EchoSuppressor()
        warm(suppressor, 0.3f)
        // Keep the bed going for a while; none of it is the singer.
        val sent = (0 until 100).map { suppressor.shouldTransmit(0.31f) }
        assertFalse("bleed must never be transmitted", sent.drop(20).any { it })
    }

    @Test
    fun `singing above the bed is transmitted`() {
        val suppressor = EchoSuppressor()
        warm(suppressor, 0.2f)
        assertTrue(suppressor.shouldTransmit(0.75f))
    }

    @Test
    fun `release keeps short gaps so words are not chopped`() {
        val suppressor = EchoSuppressor()
        warm(suppressor, 0.2f)
        assertTrue(suppressor.shouldTransmit(0.7f))
        // A single quiet frame between syllables should still pass.
        assertTrue(suppressor.shouldTransmit(0.2f))
    }

    @Test
    fun `a silent room does not open on a whisper`() {
        val suppressor = EchoSuppressor()
        warm(suppressor, 0f)
        assertFalse(suppressor.shouldTransmit(0.004f))
    }

    @Test
    fun `reset forgets the room`() {
        val suppressor = EchoSuppressor()
        warm(suppressor, 0.4f)
        suppressor.reset()
        // After a reset the first frames are calibration again.
        assertFalse(suppressor.shouldTransmit(0.9f))
    }

    @Test
    fun `a louder room raises the floor instead of pinning the gate open`() {
        val suppressor = EchoSuppressor()
        warm(suppressor, 0.15f)
        warm(suppressor, 0.5f, frames = 80)
        // Now the bed is 0.5; a 0.4 frame is still just the room.
        assertFalse(suppressor.shouldTransmit(0.4f))
    }
}
