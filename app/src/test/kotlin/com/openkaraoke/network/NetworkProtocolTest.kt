package com.openkaraoke.network

import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import com.openkaraoke.model.RoomState
import com.openkaraoke.model.Song
import com.openkaraoke.youtube.YouTubeApi
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException

class NetworkProtocolTest {

    @Test
    fun `control frame roundtrip for ClientToHost and HostToClient`() {
        val song = Song("dQw4w9WgXcQ", "Test Song", "Channel", "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg", "Alice")
        val clientMsg = ClientToHost.AddSong(song, "guest-1")
        val clientFrame = NetworkProtocol.encodeFrame(ClientToHost.serializer(), clientMsg)

        val decodedClient = NetworkProtocol.decodeClientPayload(clientFrame.copyOfRange(4, clientFrame.size))
        assertEquals(clientMsg, decodedClient)

        val hostMsg = HostToClient.RoomStateUpdate(RoomState(roomId = "ROOM1", currentSong = song, isPlaying = true))
        val hostFrame = NetworkProtocol.encodeFrame(HostToClient.serializer(), hostMsg)

        val decodedHost = NetworkProtocol.decodeHostPayload(hostFrame.copyOfRange(4, hostFrame.size))
        assertEquals(hostMsg, decodedHost)
    }

    @Test
    fun `readPacket handles mixed control and binary audio frames`() {
        val controlFrame = NetworkProtocol.encodeFrame(
            ClientToHost.serializer(),
            ClientToHost.MicToggle(isOn = true, guestId = "g1")
        )
        val pcmBytes = byteArrayOf(1, 2, -3, 4, 127, -128)
        val audioFrame = NetworkProtocol.encodeAudioFrame(pcmBytes)

        val combined = controlFrame + audioFrame
        val input = DataInputStream(ByteArrayInputStream(combined))

        val first = NetworkProtocol.readPacket(input)
        assertTrue(first is NetworkProtocol.IncomingPacket.Control)
        val decoded = NetworkProtocol.decodeClientPayload((first as NetworkProtocol.IncomingPacket.Control).payload)
        assertEquals(ClientToHost.MicToggle(true, "g1"), decoded)

        val second = NetworkProtocol.readPacket(input)
        assertTrue(second is NetworkProtocol.IncomingPacket.Audio)
        assertArrayEquals(pcmBytes, (second as NetworkProtocol.IncomingPacket.Audio).pcm)
    }

    @Test
    fun `keep-alive frames are a zero length prefix`() {
        val input = DataInputStream(ByteArrayInputStream(NetworkProtocol.keepAlive))
        assertTrue(NetworkProtocol.readPacket(input) is NetworkProtocol.IncomingPacket.KeepAlive)
        assertNull(NetworkProtocol.readPacket(input))
    }

    @Test
    fun `an oversized frame is rejected instead of allocating`() {
        val bogus = byteArrayOf(0x7F, -1, -1, -1)
        val input = DataInputStream(ByteArrayInputStream(bogus))
        val failed = try {
            NetworkProtocol.readPacket(input)
            false
        } catch (_: IOException) {
            true
        }
        assertTrue("an oversized frame must not be read", failed)
    }

    @Test
    fun `join carries the room token and sample rate`() {
        val join = ClientToHost.Join(
            guestName = "Alice",
            guestId = "guest-a",
            roomToken = "tok123",
            sampleRate = 48_000
        )
        val frame = NetworkProtocol.encodeFrame(ClientToHost.serializer(), join)
        val decoded = NetworkProtocol.decodeClientPayload(frame.copyOfRange(4, frame.size))
        assertEquals(join, decoded)
    }

    @Test
    fun `YouTubeApi extracts video IDs from various URL formats and decodes entities`() {
        assertEquals("dQw4w9WgXcQ", YouTubeApi.extractVideoId("dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeApi.extractVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=12"))
        assertEquals("dQw4w9WgXcQ", YouTubeApi.extractVideoId("https://youtu.be/dQw4w9WgXcQ?si=abc"))
        assertEquals("dQw4w9WgXcQ", YouTubeApi.extractVideoId("https://youtube.com/shorts/dQw4w9WgXcQ"))
        assertNull(YouTubeApi.extractVideoId("bohemian rhapsody karaoke"))

        assertEquals("Rock & Roll \"Live\" '99", YouTubeApi.decodeHtmlEntities("Rock &amp; Roll &quot;Live&quot; &#39;99"))
    }
}
