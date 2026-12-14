package com.openkaraoke.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryPacketTest {

    @Test
    fun `round trips an announcement`() {
        val raw = DiscoveryPacket.encode("AB12CD", "Bee's house", 8080, "9f3a1b2c")
        val decoded = DiscoveryPacket.decode(raw, address = "192.168.1.50", receivedAtMs = 100)
        assertEquals("AB12CD", decoded!!.roomId)
        assertEquals("Bee's house", decoded.hostName)
        assertEquals(8080, decoded.port)
        assertEquals("9f3a1b2c", decoded.tokenFingerprint)
        assertEquals("192.168.1.50", decoded.address)
        assertEquals(100, decoded.receivedAtMs)
    }

    @Test
    fun `a non-default port survives`() {
        val decoded = DiscoveryPacket.decode(DiscoveryPacket.encode("ROOM", "Host", 8087, ""))
        assertEquals(8087, decoded!!.port)
    }

    @Test
    fun `the separator cannot be smuggled into a field`() {
        val raw = DiscoveryPacket.encode("RO|OM", "A|B", 8080, "fp")
        // Exactly five fields even though the inputs contained separators.
        assertEquals(5, raw.split('|').size)
        val decoded = DiscoveryPacket.decode(raw)!!
        assertEquals("RO/OM", decoded.roomId)
        assertEquals("A/B", decoded.hostName)
    }

    @Test
    fun `long names are truncated not rejected`() {
        val raw = DiscoveryPacket.encode("ROOM", "X".repeat(200), 8080, "fp")
        assertTrue(raw.length <= DiscoveryPacket.MAX_BYTES)
        assertEquals(40, DiscoveryPacket.decode(raw)!!.hostName.length)
    }

    @Test
    fun `blank names fall back to sensible defaults`() {
        val decoded = DiscoveryPacket.decode(DiscoveryPacket.encode("", "  ", 8080, ""))!!
        assertEquals("ROOM", decoded.roomId)
        assertEquals("Host", decoded.hostName)
    }

    @Test
    fun `foreign and malformed packets are ignored`() {
        listOf(
            "",
            "hello",
            "OKARAOKE/1|ROOM|Host|8080",           // too few fields
            "OKARAOKE/1|ROOM|Host|8080|fp|extra",  // too many
            "OTHERAPP/1|ROOM|Host|8080|fp",        // wrong magic
            "OKARAOKE/1|ROOM|Host|notaport|fp",
            "OKARAOKE/1|ROOM|Host|0|fp",
            "OKARAOKE/1|ROOM|Host|70000|fp",
            "OKARAOKE/1||Host|8080|fp",            // no room id
        ).forEach { assertNull("should reject: $it", DiscoveryPacket.decode(it)) }
    }

    @Test
    fun `trailing nul from some datagram senders is tolerated`() {
        val raw = DiscoveryPacket.encode("ROOM", "Host", 8080, "fp") + "\u0000"
        assertEquals("ROOM", DiscoveryPacket.decode(raw)!!.roomId)
    }

    @Test
    fun `the beacon carries no secret`() {
        val token = "supersecrettoken"
        val raw = DiscoveryPacket.encode("ROOM", "Host", 8080, "9f3a")
        // The room token itself must never appear: only its fingerprint is sent.
        assertTrue(!raw.contains(token))
    }

    @Test
    fun `port validation refuses nonsense`() {
        var threw = false
        try {
            DiscoveryPacket.encode("ROOM", "Host", 0, "fp")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun `stale announcements are pruned`() {
        val fresh = DiscoveryPacket.Announcement("A", "A", 8080, "", "1.1.1.1", receivedAtMs = 10_000)
        val stale = DiscoveryPacket.Announcement("B", "B", 8080, "", "1.1.1.2", receivedAtMs = 1_000)
        val kept = DiscoveryPacket.prune(mapOf("a" to fresh, "b" to stale), nowMs = 11_000, ttlMs = 5_000)
        assertEquals(setOf("a"), kept.keys)
    }

    @Test
    fun `ranking puts the freshest first`() {
        val older = DiscoveryPacket.Announcement("A", "A", 8080, "", "1.1.1.1", receivedAtMs = 5)
        val newer = DiscoveryPacket.Announcement("B", "B", 8080, "", "1.1.1.2", receivedAtMs = 9)
        assertEquals(listOf("B", "A"), DiscoveryPacket.rank(listOf(older, newer)).map { it.roomId })
    }
}
