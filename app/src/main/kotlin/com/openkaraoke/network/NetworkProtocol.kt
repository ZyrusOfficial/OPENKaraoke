package com.openkaraoke.network

import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Simple length-prefixed JSON protocol over TCP.
 *
 * Frame format: [4-byte big-endian length][JSON bytes]
 */
object NetworkProtocol {
    private val json = Json { ignoreUnknownKeys = true }

    fun <T> encodeFrame(serializer: KSerializer<T>, message: T): ByteArray {
        val jsonBytes = json.encodeToString(serializer, message).toByteArray()
        val length = jsonBytes.size
        val frame = ByteArray(4 + length)
        frame[0] = (length ushr 24).toByte()
        frame[1] = (length ushr 16).toByte()
        frame[2] = (length ushr 8).toByte()
        frame[3] = length.toByte()
        System.arraycopy(jsonBytes, 0, frame, 4, length)
        return frame
    }

    fun decodeHostToClient(frame: ByteArray): HostToClient? {
        if (frame.size < 4) return null
        val length = ((frame[0].toInt() and 0xFF) shl 24) or
            ((frame[1].toInt() and 0xFF) shl 16) or
            ((frame[2].toInt() and 0xFF) shl 8) or
            (frame[3].toInt() and 0xFF)
        if (frame.size < 4 + length) return null
        val jsonBytes = frame.copyOfRange(4, 4 + length)
        return json.decodeFromString(HostToClient.serializer(), String(jsonBytes))
    }
}
