package com.openkaraoke.network

import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import com.openkaraoke.model.RoomState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Frame-level roundtrips for the JSON protocol. These pin the two directions
 * that matter when a message type is added: the new message survives a full
 * encode/decode, and a payload written *before* the field existed still
 * decodes (new fields take their defaults).
 */
class NetworkProtocolTest {

    @Test
    fun showMessageRoundtrips() {
        val original = ClientToHost.ShowMessage(guestId = "g1", text = "Happy birthday, Mara!")
        val bytes = NetworkProtocol.encodeFrame(ClientToHost.serializer(), original)
        val decoded = NetworkProtocol.decodeClientPayload(bytes)
        assertEquals(original, decoded)
    }

    @Test
    fun showMessageIgnoresUnknownFieldsFromNewerPeers() {
        // A future peer adding a field must not break this build's decoder.
        val json = """{"type":"ShowMessage","guestId":"g1","text":"hi","futureFlag":true}"""
        val decoded = NetworkProtocol.json.decodeFromString(
            ClientToHost.serializer(), json
        )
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
        val bytes = NetworkProtocol.encodeFrame(HostToClient.serializer(), HostToClient.RoomStateUpdate(state))
        val decoded = NetworkProtocol.decodeHostPayload(bytes) as HostToClient.RoomStateUpdate
        assertEquals("Congrats!", decoded.roomState.stageMessage)
        assertEquals(123456789L, decoded.roomState.stageMessageAtMs)
    }

    @Test
    fun preExistingMessagesStillDecode() {
        // The stage-message work must not disturb the messages already in flight.
        val play = NetworkProtocol.decodeClientPayload(
            NetworkProtocol.encodeFrame(ClientToHost.serializer(), ClientToHost.PlayPause(guestId = "g"))
        )
        assertTrue(play is ClientToHost.PlayPause)
        val results = NetworkProtocol.decodeHostPayload(
            NetworkProtocol.encodeFrame(
                HostToClient.serializer(),
                HostToClient.Error("nope"),
            )
        )
        assertEquals("nope", (results as HostToClient.Error).message)
    }
}
