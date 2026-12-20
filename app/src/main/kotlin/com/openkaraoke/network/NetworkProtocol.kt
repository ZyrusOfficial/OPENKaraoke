package com.openkaraoke.network

import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * Length-prefixed framing over one TCP stream.
 *
 * A frame is four big-endian bytes followed by a payload:
 *
 * | prefix | payload | meaning |
 * | --- | --- | --- |
 * | `> 0` | UTF-8 JSON | control message |
 * | `< 0` | microphone frame (length = `-prefix`) | even payload = raw PCM16 mono, odd payload = ADPCM (`MicCodec`, v3+) |
 * | `0` | — | keep-alive / heartbeat |
 *
 * Negative lengths let 48 kHz microphone audio skip JSON entirely (no base64, no
 * serialisation per 21 ms frame). Zero lets an idle Wi-Fi connection stay alive without
 * a WebSocket layer; the receiving side simply ignores it.
 *
 * The JSON decoder is configured once and reused — constructing a `Json` instance per
 * frame was measurable at 43 frames/s/guest.
 */
object NetworkProtocol {

    /**
     * Bumped whenever a message changes meaning.
     *
     * Guests send this in `Join`. A host on a newer build refuses an older guest with a
     * readable reason instead of accepting it and then failing every message it does not
     * understand — the "it connected but nothing works" state that is impossible to
     * debug at a party.
     *
     * v3: odd-length microphone payloads are ADPCM (`MicCodec`) and `Joined`
     * carries the host's own version so a guest knows whether it may compress.
     */
    const val PROTOCOL_VERSION = 3

    /** Oldest guest protocol the host still understands. */
    const val MIN_SUPPORTED_VERSION = 1

    const val MAX_FRAME_BYTES = 1_000_000

    /** One frame of 1024 samples at 16 bit is 2048 bytes; allow room for 8x that. */
    const val MAX_AUDIO_BYTES = 32_768

    /**
     * Nominal rate the host advertises. Guests negotiate their own rate (48 k or 44.1 k)
     * and the host keeps one AudioTrack per rate, so this is informational — it exists so
     * a guest can show what the room expects before it has opened the mic.
     */
    const val PROTOCOL_SAMPLE_RATE = 48_000

    /** Samples per microphone frame. Fixed so both ends can reason about latency. */
    const val FRAME_SAMPLES = 1024

    /** Bytes per microphone frame at 16 bit mono. */
    const val FRAME_BYTES = FRAME_SAMPLES * 2

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    fun <T> encodeFrame(serializer: KSerializer<T>, message: T): ByteArray {
        val payload = json.encodeToString(serializer, message).toByteArray(Charsets.UTF_8)
        val out = ByteArray(4 + payload.size)
        writeLength(out, payload.size)
        System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    fun encodeAudioFrame(pcm: ByteArray): ByteArray {
        val out = ByteArray(4 + pcm.size)
        writeLength(out, -pcm.size)
        System.arraycopy(pcm, 0, out, 4, pcm.size)
        return out
    }

    val keepAlive: ByteArray = ByteArray(4)

    fun decodeHostPayload(payload: ByteArray): HostToClient =
        json.decodeFromString(HostToClient.serializer(), String(payload, Charsets.UTF_8))

    fun decodeClientPayload(payload: ByteArray): ClientToHost =
        json.decodeFromString(ClientToHost.serializer(), String(payload, Charsets.UTF_8))

    sealed class IncomingPacket {
        data class Control(val payload: ByteArray) : IncomingPacket()
        data class Audio(val pcm: ByteArray) : IncomingPacket()
        object KeepAlive : IncomingPacket()
    }

    /**
     * Reads one packet or returns null at a clean end of stream.
     *
     * Throws [java.io.EOFException] only when the stream ends mid-frame, which the
     * callers treat as a dropped connection.
     */
    fun readPacket(input: DataInputStream): IncomingPacket? {
        val prefix = try {
            input.readInt()
        } catch (_: java.io.EOFException) {
            return null
        }
        return when {
            prefix == 0 -> IncomingPacket.KeepAlive
            prefix > 0 -> {
                if (prefix > MAX_FRAME_BYTES) throw IOException("Frame too large: $prefix")
                val payload = ByteArray(prefix)
                input.readFully(payload)
                IncomingPacket.Control(payload)
            }
            else -> {
                val size = -prefix
                if (size <= 0 || size > MAX_AUDIO_BYTES) throw IOException("Bad audio frame: $size")
                val pcm = ByteArray(size)
                input.readFully(pcm)
                IncomingPacket.Audio(pcm)
            }
        }
    }

    fun writeFrame(output: DataOutputStream, frame: ByteArray) {
        output.write(frame)
        output.flush()
    }

    private fun writeLength(target: ByteArray, length: Int) {
        target[0] = (length ushr 24).toByte()
        target[1] = (length ushr 16).toByte()
        target[2] = (length ushr 8).toByte()
        target[3] = length.toByte()
    }
}
