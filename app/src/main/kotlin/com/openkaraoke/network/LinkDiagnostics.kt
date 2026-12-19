package com.openkaraoke.network

/**
 * Turns "it won't connect" into a sentence the host can act on.
 *
 * Almost every failed join at a party is one of four things, and the app used to show
 * the same useless line for all of them:
 *
 *  1. the phone and the TV box are on **different networks** — one is on the router, the
 *     other on the router's guest SSID, or the host phone is on mobile data with Wi-Fi
 *     off (very common: the QR shows the *last known* Wi-Fi address, or 0.0.0.0);
 *  2. an **AP isolation / client isolation** setting on the router, which allows internet
 *     but blocks phone-to-phone traffic;
 *  3. the host typed the wrong address, or scanned a QR from a previous session;
 *  4. the host app is not hosting any more (screen off, room closed).
 *
 * Cases 1 and 3 are detectable locally by comparing the two addresses, which is why this
 * is pure logic with a unit test rather than log lines.
 */
object LinkDiagnostics {

    enum class Severity { OK, WARNING, PROBLEM }

    data class Verdict(
        val severity: Severity,
        /** One line, plain language, no jargon. */
        val headline: String,
        /** What to do about it. Empty when there is nothing to do. */
        val advice: String = "",
    )

    /**
     * Compares a host address with this device's address.
     *
     * @param guestIp this phone's own Wi-Fi address, or null when it has none.
     */
    fun compare(hostIp: String?, guestIp: String?): Verdict {
        val host = hostIp?.trim().orEmpty()
        if (host.isEmpty() || host == "0.0.0.0" || host == "::" ) {
            return Verdict(
                Severity.PROBLEM,
                "This device has no network address to share.",
                "Turn Wi-Fi on. A phone that is hosting on mobile data cannot be reached by guests."
            )
        }
        if (host.equals("localhost", ignoreCase = true) || host == "127.0.0.1") {
            return Verdict(
                Severity.PROBLEM,
                "That is this phone's own address, not another phone's.",
                "Enter the address the host phone shows on its stage screen."
            )
        }
        val guest = guestIp?.trim().orEmpty()
        if (guest.isEmpty()) {
            return Verdict(
                Severity.WARNING,
                "This phone is not on Wi-Fi.",
                "Join the same Wi-Fi network as the host — a karaoke room never leaves the house network."
            )
        }
        if (!isIpv4(host) || !isIpv4(guest)) {
            // IPv6 or a hostname: nothing local to compare without a lookup.
            return Verdict(Severity.OK, "Checking the connection…")
        }
        val hostPrefix = prefix24(host)
        val guestPrefix = prefix24(guest)
        if (hostPrefix == null || guestPrefix == null) {
            return Verdict(Severity.WARNING, "That address does not look like a network address.")
        }
        if (hostPrefix != guestPrefix) {
            return Verdict(
                Severity.PROBLEM,
                "The host is on a different network ($hostPrefix.x) than this phone ($guestPrefix.x).",
                "Put both phones on the same Wi-Fi name. Guest networks and 5 GHz/personal " +
                    "hotspots on some routers cannot reach each other."
            )
        }
        return Verdict(Severity.OK, "Same network as the host.")
    }

    /**
     * Interpreted for a connection *failure*: the comparison was fine, so the two
     * remaining causes look identical on screen — and are not.
     *
     * [osError] is the operating system's own message from the failed connect, and it
     * is what separates them:
     *
     *  * **refused / reset** — the packets *arrived*: the host phone answered and
     *    nothing is listening on that port (room closed, host app not hosting, a
     *    stale beacon). The network is fine; the host side is not.
     *  * **timed out (or unknown)** — the packets never arrived: same subnet, beacon
     *    heard, unicast dropped — the signature of AP/client isolation on the router.
     */
    fun afterFailure(comparison: Verdict, osError: String? = null): Verdict = when {
        comparison.severity == Severity.PROBLEM -> comparison
        hostWasReachable(osError) -> Verdict(
            Severity.PROBLEM,
            "The host phone answered, but no room is listening on that port.",
            "So the network is fine — the problem is on the host side. Open the room again " +
                "on the host phone (keep the app on its stage screen), then join once more."
        )
        else -> Verdict(
            Severity.PROBLEM,
            "Reached the network but not the host.",
            "Ask the host to keep the app open on the stage screen. If it is, the router is " +
                "probably blocking phone-to-phone traffic (\"AP isolation\" / \"client isolation\") — " +
                "turn that off, or have the host create a hotspot and join that instead."
        )
    }

    /**
     * True when the OS says the packets arrived but were turned away — a refused or
     * reset connect proves the host was dialled and reachable, which a timeout never
     * proves.
     */
    private fun hostWasReachable(osError: String?): Boolean {
        val error = osError?.lowercase() ?: return false
        return "refused" in error || "reset" in error
    }

    /** True when [address] is a dotted-quad IPv4 literal. */
    fun isIpv4(address: String): Boolean {
        val parts = address.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                (part.toIntOrNull()?.let { it in 0..255 } == true)
        }
    }

    /** "192.168.1.50" → "192.168.1"; null when the address is not IPv4. */
    fun prefix24(address: String): String? {
        if (!isIpv4(address)) return null
        return address.split('.').take(3).joinToString(".")
    }

    /** The /24 broadcast address for a host address, for the discovery beacon. */
    fun broadcastFor(address: String): String? {
        val prefix = prefix24(address) ?: return null
        return "$prefix.255"
    }
}
