package com.openkaraoke.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Drives the adaptive mic ladder with a fake clock: congestion steps the wire
 * down to ADPCM, a clean link steps it back, an old host pins it to PCM16,
 * and dwell times stop it from flapping.
 *
 * Counters are cumulative (as [com.openkaraoke.network.EdgeTransport] reports
 * them): each [window] adds its frames to the running totals.
 */
class MicLinkControllerTest {

    private var now = 10_000L
    private val clock: () -> Long = { now }
    private var sent = 0L
    private var conf = 0L

    private fun controller(version: Int = MicLinkController.COMPRESSED_MIN_HOST_VERSION): MicLinkController =
        MicLinkController(clock).also { it.hostProtocolVersion = version }

    /** Advance one evaluation window, adding [addSent]/[addConf] frames. */
    private fun window(c: MicLinkController, addSent: Long, addConf: Long): MicCodec.Codec {
        sent += addSent
        conf += addConf
        now += MicLinkController.WINDOW_MS
        return c.chooseCodec(sent, conf)
    }

    @Test
    fun oldHostIsPinnedToPcm16UnderAnyCongestion() {
        val c = controller(version = MicLinkController.OLD_HOST_VERSION)
        c.chooseCodec(0, 0)
        repeat(5) {
            // 50% conflation: a hopeless link, but the host cannot decode ADPCM.
            assertEquals(MicCodec.Codec.PCM16, window(c, addSent = 100, addConf = 50))
        }
    }

    @Test
    fun sustainedCongestionDowngradesToAdpcm() {
        val c = controller()
        assertEquals(MicCodec.Codec.PCM16, c.chooseCodec(0, 0)) // baseline
        // 10% conflation in the first full window: above the 5% threshold.
        assertEquals(MicCodec.Codec.ADPCM, window(c, addSent = 100, addConf = 10))
    }

    @Test
    fun cleanLinkStaysPcm16() {
        val c = controller()
        c.chooseCodec(0, 0)
        repeat(5) {
            assertEquals(MicCodec.Codec.PCM16, window(c, addSent = 100, addConf = 0))
        }
    }

    @Test
    fun cleanLinkUpgradesBackAfterTheGracePeriod() {
        val c = controller()
        c.chooseCodec(0, 0)
        assertEquals(MicCodec.Codec.ADPCM, window(c, addSent = 100, addConf = 10))
        val congestedAt = now

        // Clean, but inside the grace period: keep the compression.
        repeat(3) {
            assertEquals(MicCodec.Codec.ADPCM, window(c, addSent = 100, addConf = 0))
        }
        assertTrue(now < congestedAt + MicLinkController.CLEAN_UPGRADE_MS)

        // Past both the clean window and the dwell since the switch.
        now = congestedAt + MicLinkController.CLEAN_UPGRADE_MS + 1
        assertEquals(MicCodec.Codec.PCM16, c.chooseCodec(sent, conf))
    }

    @Test
    fun downgradeRespectsTheDwellAfterAnUpgrade() {
        val c = controller()
        c.chooseCodec(0, 0)
        assertEquals(MicCodec.Codec.ADPCM, window(c, addSent = 100, addConf = 10))
        val downgradedAt = now

        // Clean long enough to climb back.
        now = downgradedAt + MicLinkController.CLEAN_UPGRADE_MS + 1
        assertEquals(MicCodec.Codec.PCM16, c.chooseCodec(sent, conf))

        // Congestion returns immediately: the dwell must hold the line.
        assertEquals(MicCodec.Codec.PCM16, window(c, addSent = 100, addConf = 50))

        // ...until the dwell since the last switch has passed.
        now += MicLinkController.DOWNGRADE_DWELL_MS + MicLinkController.WINDOW_MS
        assertEquals(MicCodec.Codec.ADPCM, window(c, addSent = 100, addConf = 50))
    }

    @Test
    fun hostVersionDropMidStreamForcesRaw() {
        val c = controller()
        c.chooseCodec(0, 0)
        assertEquals(MicCodec.Codec.ADPCM, window(c, addSent = 100, addConf = 10))

        // The room tells us it is an old host after all.
        c.hostProtocolVersion = MicLinkController.OLD_HOST_VERSION
        repeat(3) {
            assertEquals(MicCodec.Codec.PCM16, window(c, addSent = 100, addConf = 10))
        }
    }

    @Test
    fun congestionBelowTheThresholdNeverDowngrades() {
        val c = controller()
        c.chooseCodec(0, 0)
        // 4% conflation: under the 5% ratio, stay uncompressed.
        repeat(5) {
            assertEquals(MicCodec.Codec.PCM16, window(c, addSent = 100, addConf = 4))
        }
    }

    @Test
    fun resetForgetsHistoryAndStartsRaw() {
        val c = controller()
        c.chooseCodec(0, 0)
        assertEquals(MicCodec.Codec.ADPCM, window(c, addSent = 100, addConf = 10))

        c.reset()
        assertEquals(MicCodec.Codec.PCM16, c.codec)
        // The first evaluation after a reset only re-baselines the counters.
        assertEquals(MicCodec.Codec.PCM16, c.chooseCodec(500, 500))
    }

    @Test
    fun defaultVersionIsThePreCompressionHost() {
        val fresh = MicLinkController(clock)
        assertEquals(MicLinkController.OLD_HOST_VERSION, fresh.hostProtocolVersion)
        assertEquals(MicCodec.Codec.PCM16, fresh.codec)
        assertTrue(
            "the default must sit below the compression threshold",
            fresh.hostProtocolVersion < MicLinkController.COMPRESSED_MIN_HOST_VERSION,
        )
    }
}
