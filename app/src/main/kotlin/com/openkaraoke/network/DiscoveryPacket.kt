package com.openkaraoke.network

/**
 * The little UDP beacon a hosting phone broadcasts so guests can find the room without
 * typing an IP address.
 *
 * Why it exists: typing `192.168.1.37` on a phone keyboard, from a TV screen across the
 * room, is the single most annoying step in the whole app. Scanning the QR is fine until
 * someone is on a phone where the camera permission is denied.
 *
 * Wire format (one line of UTF-8, max ~200 bytes, sent to the subnet broadcast address on
 * UDP [Discovery.PORT] every [Discovery.BEACON_INTERVAL_MS]):
 *
 * ```
 * OKARAOKE/1|<roomId>|<hostName>|<port>|<tokenFingerprint>
 * ```
 *
 * **No secrets travel in the beacon.** The token fingerprint is the first 4 bytes of
 * SHA-256 of the room token, so a guest can tell *which* of two rooms in the same house
 * it is looking at, and can verify the room it is about to join, without the beacon
 * alone being enough to join a PIN-protected master control. Anyone on the LAN can see
 * the room name and the port — that is the same information the QR code displays on a TV.
 *
 * Parsing is strict and total: a malformed or foreign packet returns null rather than a
 * half-filled object, because the socket also receives every other broadcast on the LAN.
 */
object DiscoveryPacket {

    const val MAGIC = "OKARAOKE/1"
    const val MAX_BYTES = 240

    data class Announcement(
        val roomId: String,
        val hostName: String,
        val port: Int,
        val tokenFingerprint: String,
        /** Filled in by the listener, not the sender. */
        val address: String = "",
        val receivedAtMs: Long = 0,
    )

    fun encode(
        roomId: String,
        hostName: String,
        port: Int,
        tokenFingerprint: String,
    ): String {
        require(port in 1..65535) { "port out of range" }
        val safeName = sanitize(hostName).take(40).ifEmpty { "Host" }
        val safeRoom = sanitize(roomId).take(24).ifEmpty { "ROOM" }
        val safeFp = tokenFingerprint.filter { it.isLetterOrDigit() }.take(16)
        val payload = "$MAGIC|$safeRoom|$safeName|$port|$safeFp"
        return payload.take(MAX_BYTES)
    }

    fun decode(raw: String, address: String = "", receivedAtMs: Long = 0): Announcement? {
        if (raw.isEmpty() || raw.length > MAX_BYTES) return null
        // Some devices append a NUL or surrounding whitespace to datagrams.
        val trimmed = raw.trim().trimEnd('\u0000')
        val parts = trimmed.split('|')
        if (parts.size != 5) return null
        if (parts[0] != MAGIC) return null
        val port = parts[3].toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        val roomId = parts[1].takeIf { it.isNotBlank() } ?: return null
        return Announcement(
            roomId = roomId,
            hostName = parts[2].ifBlank { "Host" },
            port = port,
            tokenFingerprint = parts[4],
            address = address,
            receivedAtMs = receivedAtMs,
        )
    }

    /** Strips the separator characters that would corrupt the payload. */
    private fun sanitize(value: String): String =
        value.replace('|', '/').replace('\n', ' ').replace('\r', ' ').trim()

    /** Removes rooms that have stopped announcing, so a dead host disappears from the list. */
    fun prune(
        announcements: Map<String, Announcement>,
        nowMs: Long,
        ttlMs: Long,
    ): Map<String, Announcement> =
        announcements.filterValues { nowMs - it.receivedAtMs <= ttlMs }

    /** Sorts freshest first for the "rooms near you" list. */
    fun rank(announcements: Collection<Announcement>): List<Announcement> =
        announcements.sortedWith(compareByDescending<Announcement> { it.receivedAtMs }.thenBy { it.hostName })
}
