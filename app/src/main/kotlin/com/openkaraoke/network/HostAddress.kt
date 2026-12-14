package com.openkaraoke.network

import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * Parsing for everything a guest can type, paste or scan to reach a host.
 *
 * Kept out of the Activity so it can be unit-tested: a wrong parse at a party is ten
 * wasted minutes, and the old implementation silently substituted port 8080 for a
 * malformed one, turning a typo into a misleading "cannot connect".
 */
object HostAddress {

    data class Target(val host: String, val port: Int, val roomToken: String?)

    /**
     * Accepts:
     *  * `192.168.1.50`
     *  * `192.168.1.50:9000`
     *  * `karaoke.local`
     *  * `http://192.168.1.50:8080/join?room=abc`
     *  * `[fe80::1]:8080`
     *  * `::1`
     *
     * Returns null when it cannot be sure, rather than guessing.
     */
    fun parse(input: String): Target? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        return try {
            if (trimmed.contains("://")) return parseUri(trimmed)

            if (trimmed.startsWith("[")) {
                val close = trimmed.indexOf(']')
                if (close < 0) return null
                val host = trimmed.substring(1, close)
                val rest = trimmed.substring(close + 1)
                val port = when {
                    rest.isEmpty() -> HostServer.DEFAULT_PORT
                    rest.startsWith(":") -> rest.drop(1).toIntOrNull() ?: return null
                    else -> return null
                }
                return if (host.isNotBlank() && isValidPort(port)) {
                    Target(host, port, null)
                } else {
                    null
                }
            }

            // More than one colon and no brackets: bare IPv6, which cannot carry a port.
            if (trimmed.count { it == ':' } > 1) {
                return if (isIpv6(trimmed)) Target(trimmed, HostServer.DEFAULT_PORT, null) else null
            }

            if (trimmed.contains(":")) {
                val host = trimmed.substringBefore(":").trim()
                val port = trimmed.substringAfter(":").trim().toIntOrNull() ?: return null
                if (host.isEmpty() || !isValidPort(port)) return null
                return normaliseHost(host)?.let { Target(it, port, null) }
            }

            normaliseHost(trimmed)?.let { Target(it, HostServer.DEFAULT_PORT, null) }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseUri(raw: String): Target? {
        val uri = URI(raw)
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else HostServer.DEFAULT_PORT
        if (!isValidPort(port)) return null
        val clean = normaliseHost(host) ?: return null
        return Target(clean, port, roomTokenFromQuery(uri.query))
    }

    /** Pulls `room=…` out of a scanned QR's query string. */
    fun roomToken(input: String): String? {
        val trimmed = input.trim()
        if (!trimmed.contains("://")) return null
        return try {
            roomTokenFromQuery(URI(trimmed).query)
        } catch (_: Exception) {
            null
        }
    }

    private fun roomTokenFromQuery(query: String?): String? =
        query
            ?.split("&")
            ?.map { it.split("=", limit = 2) }
            ?.firstOrNull { it.size == 2 && it[0] == "room" }
            ?.get(1)
            ?.takeIf { it.isNotBlank() }

    private fun isValidPort(port: Int): Boolean = port in 1..65535

    private fun normaliseHost(host: String): String? {
        val cleaned = host.trim().trimStart('[').trimEnd(']')
        if (cleaned.isEmpty()) return null
        // A stray path is not part of a host; better to reject than to guess.
        if (cleaned.contains("/")) return null
        return cleaned
    }

    private fun isIpv6(candidate: String): Boolean = try {
        InetAddress.getByName(candidate) is Inet6Address
    } catch (_: Exception) {
        false
    }
}
