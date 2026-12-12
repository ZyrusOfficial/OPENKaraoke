package com.openkaraoke.network

import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Length-prefixed TCP framing protocol.
 *
 * Control frames: [4-byte big-endian length][JSON UTF-8 bytes]
 * Binary mic audio frames: [4-byte negative length (-pcm.size)][raw PCM16 bytes]
 *
 * Using negative length for raw PCM audio avoids JSON serialization overhead
 * for 44.1kHz live mic streaming while keeping control frames standard JSON.
 */
object NetworkProtocol {
    const val MAX_FRAME_BYTES = 10_000_000
    const val MAX_AUDIO_BYTES = 65_536

    private val json = Json { ignoreUnknownKeys = true }

    fun <T> encodeFrame(serializer: KSerializer<T>, message: T): ByteArray {
        val jsonBytes = json.encodeToString(serializer, message).toByteArray(Charsets.UTF_8)
        val length = jsonBytes.size
        val frame = ByteArray(4 + length)
        frame[0] = (length ushr 24).toByte()
        frame[1] = (length ushr 16).toByte()
        frame[2] = (length ushr 8).toByte()
        frame[3] = length.toByte()
        System.arraycopy(jsonBytes, 0, frame, 4, length)
        return frame
    }

    fun encodeAudioFrame(pcm: ByteArray): ByteArray {
        val taggedLen = -pcm.size
        val frame = ByteArray(4 + pcm.size)
        frame[0] = (taggedLen ushr 24).toByte()
        frame[1] = (taggedLen ushr 16).toByte()
        frame[2] = (taggedLen ushr 8).toByte()
        frame[3] = taggedLen.toByte()
        System.arraycopy(pcm, 0, frame, 4, pcm.size)
        return frame
    }

    fun decodeHostToClient(frame: ByteArray): HostToClient? {
        if (frame.size < 4) return null
        val length = ((frame[0].toInt() and 0xFF) shl 24) or
            ((frame[1].toInt() and 0xFF) shl 16) or
            ((frame[2].toInt() and 0xFF) shl 8) or
            (frame[3].toInt() and 0xFF)
        if (length <= 0 || frame.size < 4 + length) return null
        val jsonBytes = frame.copyOfRange(4, 4 + length)
        return json.decodeFromString(HostToClient.serializer(), String(jsonBytes, Charsets.UTF_8))
    }

    fun decodeClientToHost(frame: ByteArray): ClientToHost? {
        if (frame.size < 4) return null
        val length = ((frame[0].toInt() and 0xFF) shl 24) or
            ((frame[1].toInt() and 0xFF) shl 16) or
            ((frame[2].toInt() and 0xFF) shl 8) or
            (frame[3].toInt() and 0xFF)
        if (length <= 0 || frame.size < 4 + length) return null
        val jsonBytes = frame.copyOfRange(4, 4 + length)
        return json.decodeFromString(ClientToHost.serializer(), String(jsonBytes, Charsets.UTF_8))
    }

    fun decodeHostPayload(payload: ByteArray): HostToClient {
        return json.decodeFromString(HostToClient.serializer(), String(payload, Charsets.UTF_8))
    }

    fun decodeClientPayload(payload: ByteArray): ClientToHost {
        return json.decodeFromString(ClientToHost.serializer(), String(payload, Charsets.UTF_8))
    }

    sealed class IncomingPacket {
        data class Control(val payload: ByteArray) : IncomingPacket()
        data class Audio(val pcm: ByteArray) : IncomingPacket()
    }

    fun readPacket(input: DataInputStream): IncomingPacket? {
        val rawLength = input.readInt()
        if (rawLength > 0) {
            if (rawLength > MAX_FRAME_BYTES) return null
            val payload = ByteArray(rawLength)
            input.readFully(payload)
            return IncomingPacket.Control(payload)
        } else if (rawLength < 0) {
            val audioSize = -rawLength
            if (audioSize <= 0 || audioSize > MAX_AUDIO_BYTES) return null
            val pcm = ByteArray(audioSize)
            input.readFully(pcm)
            return IncomingPacket.Audio(pcm)
        }
        return null
    }

    fun writeFrame(output: DataOutputStream, frame: ByteArray) {
        output.write(frame)
        output.flush()
    }
}
