package com.openkaraoke.network

import com.openkaraoke.network.LinkDiagnostics.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkDiagnosticsTest {

    @Test
    fun `same subnet is fine`() {
        val verdict = LinkDiagnostics.compare("192.168.1.50", "192.168.1.77")
        assertEquals(Severity.OK, verdict.severity)
    }

    @Test
    fun `different subnet explains itself`() {
        val verdict = LinkDiagnostics.compare("192.168.1.50", "192.168.0.12")
        assertEquals(Severity.PROBLEM, verdict.severity)
        assertTrue(verdict.headline.contains("different network"))
        assertTrue(verdict.advice.isNotBlank())
    }

    @Test
    fun `guest hotspot address is a different subnet from the router`() {
        assertEquals(Severity.PROBLEM, LinkDiagnostics.compare("192.168.43.1", "192.168.1.30").severity)
    }

    @Test
    fun `no host address is a problem with advice`() {
        listOf(null, "", "0.0.0.0", "::").forEach { host ->
            val verdict = LinkDiagnostics.compare(host, "192.168.1.20")
            assertEquals(Severity.PROBLEM, verdict.severity)
            assertTrue(verdict.advice.contains("Wi-Fi", ignoreCase = true))
        }
    }

    @Test
    fun `loopback is rejected rather than dialled`() {
        assertEquals(Severity.PROBLEM, LinkDiagnostics.compare("127.0.0.1", "192.168.1.20").severity)
        assertEquals(Severity.PROBLEM, LinkDiagnostics.compare("localhost", "192.168.1.20").severity)
    }

    @Test
    fun `no local address warns instead of claiming a subnet mismatch`() {
        val verdict = LinkDiagnostics.compare("192.168.1.50", null)
        assertEquals(Severity.WARNING, verdict.severity)
        assertTrue(verdict.advice.contains("Wi-Fi", ignoreCase = true))
    }

    @Test
    fun `hostnames are not falsely compared`() {
        val verdict = LinkDiagnostics.compare("karaoke.local", "192.168.1.20")
        assertEquals(Severity.OK, verdict.severity)
    }

    @Test
    fun `after failure keeps a real network problem but adds isolation advice otherwise`() {
        val mismatch = LinkDiagnostics.compare("10.0.0.5", "192.168.1.20")
        assertEquals(mismatch.headline, LinkDiagnostics.afterFailure(mismatch).headline)

        val fine = LinkDiagnostics.compare("192.168.1.50", "192.168.1.20")
        val after = LinkDiagnostics.afterFailure(fine)
        assertEquals(Severity.PROBLEM, after.severity)
        assertTrue(after.advice.contains("isolation", ignoreCase = true))
    }

    @Test
    fun `a refused connection blames the host, not the router`() {
        val fine = LinkDiagnostics.compare("192.168.1.50", "192.168.1.20")
        val refused = "failed to connect to /192.168.1.50 (port 8080) after 0 ms: " +
            "ECONNREFUSED (Connection refused)"
        val after = LinkDiagnostics.afterFailure(fine, refused)
        assertEquals(Severity.PROBLEM, after.severity)
        assertTrue(after.headline.contains("listening"))
        assertFalse(after.advice.contains("isolation", ignoreCase = true))
        assertTrue(after.advice.contains("host", ignoreCase = true))
    }

    @Test
    fun `a timeout keeps the isolation verdict`() {
        val fine = LinkDiagnostics.compare("192.168.1.50", "192.168.1.20")
        val timedOut = "failed to connect to /192.168.1.50 (port 8080) after 5000 ms: " +
            "ETIMEDOUT (Connection timed out)"
        val after = LinkDiagnostics.afterFailure(fine, timedOut)
        assertEquals(Severity.PROBLEM, after.severity)
        assertTrue(after.headline.contains("Reached the network but not the host"))
        assertTrue(after.advice.contains("isolation", ignoreCase = true))
    }

    @Test
    fun `a real network problem survives the os detail`() {
        val mismatch = LinkDiagnostics.compare("10.0.0.5", "192.168.1.20")
        val refused = "ECONNREFUSED (Connection refused)"
        assertEquals(mismatch.headline, LinkDiagnostics.afterFailure(mismatch, refused).headline)
    }

    @Test
    fun `ipv4 validation`() {
        assertTrue(LinkDiagnostics.isIpv4("192.168.1.1"))
        assertTrue(LinkDiagnostics.isIpv4("0.0.0.0"))
        assertTrue(LinkDiagnostics.isIpv4("255.255.255.255"))
        assertFalse(LinkDiagnostics.isIpv4("256.1.1.1"))
        assertFalse(LinkDiagnostics.isIpv4("192.168.1"))
        assertFalse(LinkDiagnostics.isIpv4("192.168.1.1.1"))
        assertFalse(LinkDiagnostics.isIpv4("192.168.1."))
        assertFalse(LinkDiagnostics.isIpv4("abc.def.ghi.jkl"))
        assertFalse(LinkDiagnostics.isIpv4("fe80::1"))
    }

    @Test
    fun `prefix and broadcast helpers`() {
        assertEquals("192.168.1", LinkDiagnostics.prefix24("192.168.1.50"))
        assertNull(LinkDiagnostics.prefix24("nope"))
        assertEquals("192.168.1.255", LinkDiagnostics.broadcastFor("192.168.1.50"))
        assertNull(LinkDiagnostics.broadcastFor("nope"))
    }

}
