package com.openkaraoke.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Guests type this. A wrong parse at a party is a wasted ten minutes, so the accepted
 * forms are pinned here — including the ones the old parser guessed at.
 */
class HostAddressTest {

    private fun parse(raw: String): Pair<String, Int>? =
        HostAddress.parse(raw)?.let { it.host to it.port }

    @Test
    fun `bare ipv4 gets the default port`() {
        assertEquals("192.168.1.50" to 8080, parse("192.168.1.50"))
    }

    @Test
    fun `ipv4 with port`() {
        assertEquals("192.168.1.50" to 9000, parse("192.168.1.50:9000"))
    }

    @Test
    fun `http url keeps its port`() {
        assertEquals("192.168.1.50" to 8080, parse("http://192.168.1.50:8080/join"))
    }

    @Test
    fun `url without port uses the default`() {
        assertEquals("192.168.1.50" to 8080, parse("http://192.168.1.50/join"))
    }

    @Test
    fun `a malformed port is rejected, not guessed`() {
        assertNull(parse("192.168.1.50:abc"))
        assertNull(parse("192.168.1.50:99999"))
    }

    @Test
    fun `bracketed ipv6 with port`() {
        assertEquals("fe80::1" to 8080, parse("[fe80::1]:8080"))
    }

    @Test
    fun `bare ipv6 uses the default port`() {
        assertEquals("::1" to 8080, parse("::1"))
    }

    @Test
    fun `hostnames are allowed`() {
        assertEquals("karaoke.local" to 8080, parse("karaoke.local"))
    }

    @Test
    fun `empty input is rejected`() {
        assertNull(parse("   "))
    }

    @Test
    fun `a path without a scheme is not a host`() {
        assertNull(parse("192.168.1.50/join"))
    }

    @Test
    fun `room token is extracted from a scanned qr`() {
        assertEquals(
            "abc12345",
            HostAddress.roomToken("http://192.168.1.50:8080/join?room=abc12345")
        )
        assertNull(HostAddress.roomToken("http://192.168.1.50:8080/join"))
    }
}
