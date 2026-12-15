package com.openkaraoke.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The address a guest types or scans must be one they can actually reach. The
 * Android emulator's NAT address (10.0.2.15) is site-local and therefore passes
 * every "is this a LAN address" test while being unreachable from the LAN — the
 * classic "QR shows one IP, ping to the real IP works, the app connects to
 * nothing" trap on LDPlayer and friends.
 */
class HostServerAddressTest {

    private fun pick(vararg pairs: Pair<String, String>) = HostServer.pickAddress(pairs.toList())

    @Test
    fun `emulator NAT address loses to a real address on another interface`() {
        // Enumeration order matters: eth0 (NAT) is listed before eth1 (bridged).
        assertEquals(
            "192.168.1.9",
            pick("eth0" to HostServer.EMULATOR_NAT_IP, "eth1" to "192.168.1.9")
        )
        assertEquals(
            "192.168.1.9",
            pick("eth1" to "192.168.1.9", "eth0" to HostServer.EMULATOR_NAT_IP)
        )
    }

    @Test
    fun `emulator NAT address loses to a real address even on a higher-priority interface`() {
        // wlan outranks eth — but a wlan address of 10.0.2.15 is still garbage.
        assertEquals(
            "192.168.1.7",
            pick("wlan0" to HostServer.EMULATOR_NAT_IP, "eth0" to "192.168.1.7")
        )
    }

    @Test
    fun `wlan beats ap beats eth in the normal case`() {
        assertEquals(
            "192.168.1.7",
            pick("eth0" to "10.0.0.5", "ap0" to "192.168.43.1", "wlan0" to "192.168.1.7")
        )
        assertEquals("192.168.43.1", pick("eth0" to "10.0.0.5", "ap0" to "192.168.43.1"))
        assertEquals("172.16.0.9", pick("wlan0" to "172.16.0.9", "eth0" to "10.0.0.5"))
    }

    @Test
    fun `NAT-only emulator still returns something instead of nothing`() {
        assertEquals(
            HostServer.EMULATOR_NAT_IP,
            pick("eth0" to HostServer.EMULATOR_NAT_IP, "dummy0" to HostServer.EMULATOR_NAT_IP)
        )
    }

    @Test
    fun `empty input returns null`() {
        assertNull(pick())
    }
}
