package com.openkaraoke.network

import com.openkaraoke.audio.MicCodec
import com.openkaraoke.audio.MicLinkController
import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import com.openkaraoke.model.RoomState
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wire format is the one thing two phones must agree on, and the two phones may be
 * running different APKs. These tests pin the parts that would break silently.
 */
class ProtocolCompatibilityTest {

    private val FULL_JOIN = ClientToHost.Join(
        guestName = "Alice",
        guestId = "g1",
        roomToken = "abc123",
        sampleRate = 48_000,
        protocolVersion = NetworkProtocol.PROTOCOL_VERSION,
    )

    @Test
    fun `a current join survives a round trip with every field intact`() {
        val json = NetworkProtocol.json.encodeToString(ClientToHost.serializer(), FULL_JOIN)
        val back = NetworkProtocol.json.decodeFromString(ClientToHost.serializer(), json)
        assertEquals(FULL_JOIN, back)
    }

    @Test
    fun `join carries a version and defaults to the old one for old guests`() {
        // Build the JSON the way an older APK would have: encode a join, then drop the
        // field it did not know about. This avoids hard-coding the polymorphic
        // discriminator, which is an implementation detail of kotlinx.serialization.
        val full = NetworkProtocol.json.encodeToString(ClientToHost.serializer(), FULL_JOIN)
        val oldGuestJson = full.replace(Regex(""","protocolVersion":\d+"""), "")
        assertTrue("fixture should not still contain the field", !oldGuestJson.contains("protocolVersion"))

        val decoded = NetworkProtocol.json.decodeFromString(ClientToHost.serializer(), oldGuestJson)
        val join = decoded as ClientToHost.Join
        // The default is the *old* version, which is how a host recognises an APK that
        // predates the field.
        assertEquals(1, join.protocolVersion)
        assertEquals(FULL_JOIN.guestName, join.guestName)
    }

    @Test
    fun `the host accepts anything at or above the minimum`() {
        assertTrue(NetworkProtocol.MIN_SUPPORTED_VERSION >= 1)
        assertTrue(NetworkProtocol.PROTOCOL_VERSION >= NetworkProtocol.MIN_SUPPORTED_VERSION)
    }

    @Test
    fun `master control messages survive the wire`() {
        val request = ClientToHost.RequestMaster("4821")
        val json = NetworkProtocol.json.encodeToString(ClientToHost.serializer(), request)
        val back = NetworkProtocol.json.decodeFromString(ClientToHost.serializer(), json)
        assertEquals("4821", (back as ClientToHost.RequestMaster).pin)

        val granted = HostToClient.MasterGranted(expiresAtMs = 1234)
        val grantedJson = NetworkProtocol.json.encodeToString(HostToClient.serializer(), granted)
        val grantedBack = NetworkProtocol.json.decodeFromString(HostToClient.serializer(), grantedJson)
        assertEquals(1234L, (grantedBack as HostToClient.MasterGranted).expiresAtMs)

        val denied = HostToClient.MasterDenied("Wrong PIN.", retryAfterMs = 60_000)
        val deniedJson = NetworkProtocol.json.encodeToString(HostToClient.serializer(), denied)
        val deniedBack = NetworkProtocol.json.decodeFromString(HostToClient.serializer(), deniedJson)
        assertEquals(60_000L, (deniedBack as HostToClient.MasterDenied).retryAfterMs)
    }

    @Test
    fun `ping and pong round trip`() {
        val ping = ClientToHost.Ping(seq = 7, sentAtMs = 1_000)
        val pingJson = NetworkProtocol.json.encodeToString(ClientToHost.serializer(), ping)
        val pingBack = NetworkProtocol.json.decodeFromString(ClientToHost.serializer(), pingJson) as ClientToHost.Ping
        assertEquals(7L, pingBack.seq)
        assertEquals(1_000L, pingBack.sentAtMs)

        val pong = HostToClient.Pong(seq = 7, sentAtMs = 1_000, hostReceivedAtMs = 1_020)
        val pongJson = NetworkProtocol.json.encodeToString(HostToClient.serializer(), pong)
        val pongBack = NetworkProtocol.json.decodeFromString(HostToClient.serializer(), pongJson) as HostToClient.Pong
        // The guest computes RTT from its own clock; the host clock is informational.
        assertEquals(1_000L, pongBack.sentAtMs)
    }

    @Test
    fun `master-changed can express a release`() {
        val cleared = HostToClient.MasterChanged(guestId = null, guestName = null)
        val json = NetworkProtocol.json.encodeToString(HostToClient.serializer(), cleared)
        val back = NetworkProtocol.json.decodeFromString(HostToClient.serializer(), json) as HostToClient.MasterChanged
        assertEquals(null, back.guestId)

        val held = HostToClient.MasterChanged(guestId = "g1", guestName = "Alice")
        val heldJson = NetworkProtocol.json.encodeToString(HostToClient.serializer(), held)
        val heldBack = NetworkProtocol.json.decodeFromString(HostToClient.serializer(), heldJson) as HostToClient.MasterChanged
        assertEquals("Alice", heldBack.guestName)
    }

    @Test
    fun `join rejection can ask for an update`() {
        val rejected = HostToClient.JoinRejected("Out of date", "ROOM1", needsUpdate = true)
        val json = NetworkProtocol.json.encodeToString(HostToClient.serializer(), rejected)
        val back = NetworkProtocol.json.decodeFromString(HostToClient.serializer(), json) as HostToClient.JoinRejected
        assertTrue(back.needsUpdate)
        assertEquals("ROOM1", back.hostRoomId)
    }

    @Test
    fun `an unknown field from a newer guest does not break an older host`() {
        // A future APK adds a field. `ignoreUnknownKeys` must make that harmless.
        val full = NetworkProtocol.json.encodeToString(ClientToHost.serializer(), FULL_JOIN)
        val newerJson = full.dropLast(1) + ""","somethingNew":true,"alsoNew":{"deep":1}}"""
        val decoded = NetworkProtocol.json.decodeFromString(ClientToHost.serializer(), newerJson)
        assertNotNull(decoded)
        val join = decoded as ClientToHost.Join
        assertEquals(FULL_JOIN.guestName, join.guestName)
        assertEquals(FULL_JOIN.sampleRate, join.sampleRate)
    }

    @Test
    fun `the sample frame size matches the documented byte count`() {
        assertEquals(NetworkProtocol.FRAME_SAMPLES * 2, NetworkProtocol.FRAME_BYTES)
        val pcm = ByteArray(NetworkProtocol.FRAME_BYTES)
        val frame = NetworkProtocol.encodeAudioFrame(pcm)
        assertEquals(4 + NetworkProtocol.FRAME_BYTES, frame.size)
    }

    @Test
    fun `joined carries the host version so guests know whether to compress`() {
        // v3 is the first version whose hosts decode odd-length ADPCM frames.
        assertEquals(3, NetworkProtocol.PROTOCOL_VERSION)

        val joined = HostToClient.Joined(
            guestId = "g1",
            roomState = RoomState(roomId = "R"),
            protocolVersion = NetworkProtocol.PROTOCOL_VERSION,
        )
        val json = NetworkProtocol.json.encodeToString(HostToClient.serializer(), joined)
        val back = NetworkProtocol.json.decodeFromString(HostToClient.serializer(), json)
        assertEquals(3, (back as HostToClient.Joined).protocolVersion)

        // A host that predates the field sends no version at all; the default
        // must land below the compression threshold so the guest stays raw.
        val oldHostJson = json.replace(Regex(""","protocolVersion":\d+"""), "")
        val oldHost = NetworkProtocol.json
            .decodeFromString(HostToClient.serializer(), oldHostJson) as HostToClient.Joined
        assertEquals(2, oldHost.protocolVersion)
        assertTrue(
            oldHost.protocolVersion < MicLinkController.COMPRESSED_MIN_HOST_VERSION,
        )
    }

    @Test
    fun `an odd microphone payload is framed like any other audio frame`() {
        // Parity is the codec dispatch: the framing must not care.
        val adpcm = ByteArray(519) { 0x5A }
        val frame = NetworkProtocol.encodeAudioFrame(adpcm)
        assertEquals(4 + 519, frame.size)
        val decoded = java.io.DataInputStream(java.io.ByteArrayInputStream(frame))
        val packet = NetworkProtocol.readPacket(decoded)
        assertTrue(packet is NetworkProtocol.IncomingPacket.Audio)
        val audio = packet as NetworkProtocol.IncomingPacket.Audio
        assertArrayEquals(adpcm, audio.pcm)
        assertTrue(MicCodec.isCompressed(audio.pcm))
    }

    @Test
    fun `quota inventory messages survive the wire`() {
        // Capacity counts and the master's preference travel guest → host...
        val report = ClientToHost.QuotaReport(
            guestId = "g1",
            name = "Alice",
            keyCount = 3,
            healthyKeys = 2,
            preferFirst = true,
        )
        val reportJson = NetworkProtocol.json.encodeToString(ClientToHost.serializer(), report)
        val reportBack = NetworkProtocol.json
            .decodeFromString(ClientToHost.serializer(), reportJson) as ClientToHost.QuotaReport
        assertEquals(3, reportBack.keyCount)
        assertEquals(2, reportBack.healthyKeys)
        assertTrue(reportBack.preferFirst)

        // ...and the shared snapshot travels host → every phone.
        val inventory = HostToClient.QuotaInventory(
            entries = listOf(
                com.openkaraoke.model.YouTubeQuota(guestId = "", name = "Host", keyCount = 1, remaining = 82, available = true),
                com.openkaraoke.model.YouTubeQuota(guestId = "g1", name = "Alice", keyCount = 2, remaining = 0, available = false),
            )
        )
        val invJson = NetworkProtocol.json.encodeToString(HostToClient.serializer(), inventory)
        val invBack = NetworkProtocol.json
            .decodeFromString(HostToClient.serializer(), invJson) as HostToClient.QuotaInventory
        assertEquals(2, invBack.entries.size)
        assertEquals(82, invBack.entries[0].remaining)
        assertTrue(invBack.entries[0].available)
        assertFalse(invBack.entries[1].available)
    }

    @Test
    fun `a delegated search round trips both ways`() {
        val exec = HostToClient.ExecuteSearch(requestId = "r1", query = "bohemian rhapsody")
        val execJson = NetworkProtocol.json.encodeToString(HostToClient.serializer(), exec)
        val execBack = NetworkProtocol.json
            .decodeFromString(HostToClient.serializer(), execJson) as HostToClient.ExecuteSearch
        assertEquals("bohemian rhapsody", execBack.query)

        val song = com.openkaraoke.model.Song(
            videoId = "dQw4w9WgXcQ",
            title = "T",
            channel = "C",
            thumbnailUrl = "",
        )
        val result = ClientToHost.SearchExecuteResult(requestId = "r1", songs = listOf(song), error = null)
        val resultJson = NetworkProtocol.json.encodeToString(ClientToHost.serializer(), result)
        val resultBack = NetworkProtocol.json
            .decodeFromString(ClientToHost.serializer(), resultJson) as ClientToHost.SearchExecuteResult
        assertEquals(listOf(song), resultBack.songs)

        // The failure shape carries an error instead of songs.
        val failed = ClientToHost.SearchExecuteResult(requestId = "r2", error = "quota")
        val failedJson = NetworkProtocol.json.encodeToString(ClientToHost.serializer(), failed)
        val failedBack = NetworkProtocol.json
            .decodeFromString(ClientToHost.serializer(), failedJson) as ClientToHost.SearchExecuteResult
        assertEquals("quota", failedBack.error)
        assertTrue(failedBack.songs.isEmpty())
    }

    @Test
    fun `an old host's search results decode without the searchedBy field`() {
        // A host that predates the router never sent `searchedBy`; the field must
        // default so a newer guest still shows the answer instead of crashing.
        val results = HostToClient.SearchResults(
            requestId = "r1",
            songs = emptyList(),
            searchedByHost = true,
            hostKeyCount = 2,
        )
        val json = NetworkProtocol.json.encodeToString(HostToClient.serializer(), results)
        // Remove exactly the `searchedBy` field — the encoder keeps everything else
        // (including the polymorphic type discriminator an old host also emitted),
        // so the result is byte-for-byte what a pre-router build sent. The naive
        // substring check this replaces also matched `searchedByHost`.
        val marker = "\"searchedBy\":"
        val at = json.indexOf(marker)
        assertTrue("payload should carry searchedBy: $json", at >= 0)
        val valueStart = at + marker.length
        val valueEnd = json.indexOf('"', valueStart + 1) + 1
        // Take the preceding comma too: kotlinx rejects a trailing comma even in
        // lenient mode, and `searchedBy` is the last field in the payload.
        val start = json.lastIndexOf(',', at).let { if (it >= 0) it else at }
        val oldHostJson = json.removeRange(start until valueEnd)

        val back = NetworkProtocol.json
            .decodeFromString(HostToClient.serializer(), oldHostJson) as HostToClient.SearchResults
        assertEquals("r1", back.requestId)
        assertEquals("", back.searchedBy)
        assertTrue(back.searchedByHost)
        assertEquals(2, back.hostKeyCount)
    }

    @Test
    fun `a search request from an old guest has no youtube flag`() {
        // Pre-backup guests sent query/requestId/guestId only. The `youtube` field
        // defaults to false — the catalog answer — so an old guest's search still
        // gets a reply from a new host instead of failing to decode.
        val full = NetworkProtocol.json.encodeToString(
            ClientToHost.serializer(),
            ClientToHost.SearchSongs(query = "bohemian", requestId = "r1", guestId = "g1", youtube = true),
        )
        val oldGuestJson = full.replace(Regex(""","youtube":true"""), "")
        assertTrue("fixture should not still contain the flag", !oldGuestJson.contains("youtube"))
        val decoded = NetworkProtocol.json
            .decodeFromString(ClientToHost.serializer(), oldGuestJson) as ClientToHost.SearchSongs
        assertFalse(decoded.youtube)
        assertEquals("bohemian", decoded.query)

        // The explicit backup flag round-trips for guests that do send it.
        val json = NetworkProtocol.json.encodeToString(
            ClientToHost.serializer(),
            ClientToHost.SearchSongs(query = "bohemian", requestId = "r2", guestId = "g1", youtube = true),
        )
        val back = NetworkProtocol.json
            .decodeFromString(ClientToHost.serializer(), json) as ClientToHost.SearchSongs
        assertTrue(back.youtube)
    }
}
