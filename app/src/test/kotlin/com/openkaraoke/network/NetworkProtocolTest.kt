package com.openkaraoke.network

import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import com.openkaraoke.model.RoomState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Frame + JSON roundtrips for the protocol. encodeFrame is a 4-byte
 * big-endian length prefix plus the JSON payload (readPacket strips the
 * prefix before decode*Payload ever sees it), so the tests exercise both
 * layers. The two directions that matter when a message type is added:
 * the new message survives a full encode/decode, and a payload written
 * *before* the field existed still decodes (new fields take defaults).
 */
class NetworkProtocolTest {

    /** What readPacket hands to decode*Payload: the frame minus its length prefix. */
    private fun payloadOf(frame: ByteArray): ByteArray {
        val len = ((frame[0].toInt() and 0xFF) shl 24) or
            ((frame[1].toInt() and 0xFF) shl 16) or
            ((frame[2].toInt() and 0xFF) shl 8) or
            (frame[3].toInt() and 0xFF)
        assertEquals(frame.size - 4, len)
        return frame.copyOfRange(4, frame.size)
    }

    @Test
    fun showMessageRoundtripsThroughTheRealFrame() {
        val original = ClientToHost.ShowMessage(guestId = "g1", text = "Happy birthday, Mara!")
        val frame = NetworkProtocol.encodeFrame(ClientToHost.serializer(), original)
        val payload = payloadOf(frame)
        // The payload itself is exactly the JSON encode produces.
        val direct = NetworkProtocol.json.encodeToString(ClientToHost.serializer(), original)
        assertArrayEquals(direct.toByteArray(Charsets.UTF_8), payload)
        assertEquals(original, NetworkProtocol.decodeClientPayload(payload))
    }

    @Test
    fun showMessageIgnoresUnknownFieldsFromNewerPeers() {
        // A future peer adding a field must not break this build's decoder.
        // Serial names for sealed subclasses are fully qualified by default.
        val json = """{"type":"com.openkaraoke.model.ClientToHost.ShowMessage",""" +
            """"guestId":"g1","text":"hi","futureFlag":true}"""
        val decoded = NetworkProtocol.json.decodeFromString(ClientToHost.serializer(), json)
        assertEquals(ClientToHost.ShowMessage("g1", "hi"), decoded)
    }

    @Test
    fun roomStateWrittenBeforeStageMessageStillDecodes() {
        // A pre-message payload: no stageMessage/stageMessageAtMs keys at all.
        val legacy = """{"roomId":"ABC123","volume":0.5}"""
        val state = NetworkProtocol.json.decodeFromString(RoomState.serializer(), legacy)
        assertEquals("ABC123", state.roomId)
        assertEquals(0.5f, state.volume, 0.0f)
        assertEquals("", state.stageMessage)
        assertEquals(0L, state.stageMessageAtMs)
    }

    @Test
    fun roomStateWithStageMessageRoundtrips() {
        val state = RoomState(roomId = "R").copy(
            stageMessage = "Congrats!",
            stageMessageAtMs = 123456789L,
        )
        val frame = NetworkProtocol.encodeFrame(
            HostToClient.serializer(),
            HostToClient.RoomStateUpdate(state),
        )
        val decoded = NetworkProtocol.decodeHostPayload(payloadOf(frame))
            as HostToClient.RoomStateUpdate
        assertEquals("Congrats!", decoded.roomState.stageMessage)
        assertEquals(123456789L, decoded.roomState.stageMessageAtMs)
    }

    @Test
    fun preExistingMessagesStillDecode() {
        // The stage-message work must not disturb messages already in flight.
        val play = NetworkProtocol.decodeClientPayload(
            payloadOf(
                NetworkProtocol.encodeFrame(ClientToHost.serializer(), ClientToHost.PlayPause(guestId = "g"))
            )
        )
        assertTrue(play is ClientToHost.PlayPause)
        val error = NetworkProtocol.decodeHostPayload(
            payloadOf(NetworkProtocol.encodeFrame(HostToClient.serializer(), HostToClient.Error("nope")))
        )
        assertEquals("nope", (error as HostToClient.Error).message)
    }
}
