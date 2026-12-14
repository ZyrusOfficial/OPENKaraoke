package com.openkaraoke.network

import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wire format is the one thing two phones must agree on, and the two phones may be
 * running different APKs. These tests pin the parts that would break silently.
 */
class ProtocolCompatibilityTest {

    @Test
    fun `join carries a version and defaults to the old one for old guests`() {
        // An older APK sends no protocolVersion; kotlinx gives it the default.
        val json = """{"guestName":"Alice","guestId":"g1"}"""
        val decoded = NetworkProtocol.json.decodeFromString(ClientToHost.serializer(), json)
        val join = decoded as ClientToHost.Join
        assertEquals(1, join.protocolVersion)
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
        val json = """{"guestName":"Bob","guestId":"g2","roomToken":"","sampleRate":48000,"somethingNew":true}"""
        val decoded = NetworkProtocol.json.decodeFromString(ClientToHost.serializer(), json)
        assertNotNull(decoded)
        assertEquals("Bob", (decoded as ClientToHost.Join).guestName)
    }

    @Test
    fun `the sample frame size matches the documented byte count`() {
        assertEquals(NetworkProtocol.FRAME_SAMPLES * 2, NetworkProtocol.FRAME_BYTES)
        val pcm = ByteArray(NetworkProtocol.FRAME_BYTES)
        val frame = NetworkProtocol.encodeAudioFrame(pcm)
        assertEquals(4 + NetworkProtocol.FRAME_BYTES, frame.size)
    }
}
