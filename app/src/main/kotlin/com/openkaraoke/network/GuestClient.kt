package com.openkaraoke.network

import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.CoroutineContext

/**
 * Guest side of the connection.
 *
 * Two behaviours matter for a party app:
 *
 *  * **Reconnection.** Wi-Fi drops when someone walks to the balcony. The client
 *    remembers the room and re-joins with the *same* guestId, resuming the same place in
 *    the queue instead of appearing as a new singer. Backoff is capped so the host is
 *    not hammered.
 *  * **Audio never queues behind JSON.** Frames go through [EdgeTransport], which has
 *    one writer and conflates microphone audio.
 */
class GuestClient(
    private val hostAddress: String,
    private val port: Int = HostServer.DEFAULT_PORT,
    private val roomToken: String = "",
    private val guestId: String,
    private val guestName: String,
    private val sampleRate: Int,
    private val onServerMessage: (HostToClient) -> Unit = {},
    private val onConnected: () -> Unit = {},
    private val onDisconnected: (String?) -> Unit = {},
    /** Progress of automatic reconnection, 1-based. Null means "no retry running". */
    private val onReconnecting: (attempt: Int) -> Unit = {},
) : CoroutineScope {

    private var job = SupervisorJob()
    override val coroutineContext: CoroutineContext
        get() = job + Dispatchers.IO

    private var socket: Socket? = null
    private var transport: EdgeTransport? = null
    private var connectJob: Job? = null

    @Volatile
    var isConnected: Boolean = false
        private set

    @Volatile
    private var shouldReconnect = true

    fun connect() {
        if (isConnected) return
        if (!job.isActive) job = SupervisorJob()
        shouldReconnect = true
        connectJob?.cancel()
        connectJob = launch { connectLoop() }
    }

    private suspend fun connectLoop() {
        var attempt = 0
        while (isActive && shouldReconnect) {
            val reason = tryConnect()
            if (reason == null) {
                attempt = 0
                readLoop()
            }
            if (!shouldReconnect || !isActive) break
            attempt++
            if (attempt > MAX_RECONNECT_ATTEMPTS) {
                withContext(Dispatchers.Main) {
                    onDisconnected(reason ?: "Lost the host and could not reconnect")
                }
                break
            }
            withContext(Dispatchers.Main) { onReconnecting(attempt) }
            kotlinx.coroutines.delay(backoffMs(attempt))
        }
    }

    /** @return null when connected, otherwise the failure reason. */
    private suspend fun tryConnect(): String? {
        return try {
            val s = Socket().apply {
                tcpNoDelay = true
                keepAlive = true
                connect(InetSocketAddress(hostAddress, port), CONNECT_TIMEOUT_MS)
            }
            socket = s
            val t = EdgeTransport(
                socket = s,
                scope = this,
                onClosed = { _ -> handleClosed() }
            )
            transport = t
            isConnected = true
            send(
                ClientToHost.Join(
                    guestName = guestName,
                    guestId = guestId,
                    roomToken = roomToken,
                    sampleRate = sampleRate
                )
            )
            withContext(Dispatchers.Main) { onConnected() }
            null
        } catch (e: IOException) {
            isConnected = false
            closeQuietly()
            e.message ?: "Unable to reach $hostAddress:$port"
        }
    }

    private suspend fun readLoop() {
        val t = transport ?: return
        val input = t.input()
        try {
            while (isActive && t.isOpen) {
                when (val packet = NetworkProtocol.readPacket(input) ?: break) {
                    is NetworkProtocol.IncomingPacket.KeepAlive -> Unit
                    is NetworkProtocol.IncomingPacket.Audio -> Unit // guests never receive audio
                    is NetworkProtocol.IncomingPacket.Control -> {
                        val message = runCatching {
                            NetworkProtocol.decodeHostPayload(packet.payload)
                        }.getOrNull() ?: continue
                        withContext(Dispatchers.Main) { onServerMessage(message) }
                    }
                }
            }
        } catch (_: IOException) {
            // Treated as a drop.
        }
        isConnected = false
    }

    private fun handleClosed() {
        isConnected = false
    }

    fun send(message: ClientToHost) {
        val t = transport ?: return
        t.send(NetworkProtocol.encodeFrame(ClientToHost.serializer(), message))
    }

    /** Hot path: one microphone frame. Never serialised through JSON. */
    fun sendAudio(pcm: ByteArray) {
        if (pcm.isEmpty()) return
        transport?.sendAudio(NetworkProtocol.encodeAudioFrame(pcm))
    }

    /** Clean goodbye; stops the reconnect loop. */
    fun disconnect() {
        shouldReconnect = false
        send(ClientToHost.Leave(guestId))
        closeQuietly()
        connectJob?.cancel()
        job.cancel()
        isConnected = false
    }

    private fun closeQuietly() {
        transport?.close("Client closed")
        transport = null
        runCatching { socket?.close() }
        socket = null
    }

    private fun backoffMs(attempt: Int): Long {
        // 500 ms, 1 s, 2 s, 4 s … capped at 8 s: fast enough to feel instant when someone
        // walks back into range, slow enough not to spam a host that is rebooting.
        return (500L shl (attempt - 1).coerceIn(0, 4)).coerceAtMost(8_000L)
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val MAX_RECONNECT_ATTEMPTS = 12
    }
}
