package com.openkaraoke.network

import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import kotlinx.coroutines.CoroutineDispatcher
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
    /**
     * Where callbacks run. Production keeps the default main-thread dispatcher;
     * tests inject an inline one because a plain JVM test has no Android main looper.
     */
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) : CoroutineScope {

    private var job = SupervisorJob()
    override val coroutineContext: CoroutineContext
        get() = job + Dispatchers.IO

    private val reconnectPolicy = ReconnectPolicy()

    private var socket: Socket? = null
    private var transport: EdgeTransport? = null
    private var connectJob: Job? = null

    @Volatile
    var isConnected: Boolean = false
        private set

    @Volatile
    private var shouldReconnect = true

    /** Last measured round trip to the host, 0 until the first pong. */
    @Volatile
    var lastRttMs: Long = 0
        private set

    private var pingJob: Job? = null
    private var pingSeq: Long = 0

    fun connect() {
        if (isConnected) return
        if (!job.isActive) job = SupervisorJob()
        shouldReconnect = true
        connectJob?.cancel()
        connectJob = launch { connectLoop() }
    }

    private suspend fun connectLoop() {
        var attempt = 0
        var everConnected = false
        while (isActive && shouldReconnect) {
            val reason = tryConnect()
            if (reason == null) {
                everConnected = true
                attempt = 0
                readLoop()
            }
            if (!shouldReconnect || !isActive) break
            attempt++
            // A join that never connected is not a dropped connection. Three quick
            // tries — ~16 s worst case with the 5 s connect timeout, under a second
            // when the host refuses — then report the OS's own reason, instead of
            // marching through the full reconnection ladder (~2 minutes of backoff)
            // before the lobby can say anything at all. Once a session has existed,
            // the ladder is exactly what a walked-out-of-range guest needs.
            val maxAttempts = if (everConnected) MAX_RECONNECT_ATTEMPTS else MAX_INITIAL_ATTEMPTS
            if (attempt > maxAttempts) {
                withContext(mainDispatcher) {
                    onDisconnected(reason ?: "Lost the host and could not reconnect")
                }
                break
            }
            val waitMs = reconnectPolicy.delayMs(attempt)
            // "Reconnecting…" only means something to a session that had one.
            if (everConnected) {
                withContext(mainDispatcher) { onReconnecting(attempt) }
            }
            kotlinx.coroutines.delay(waitMs)
        }
    }

    /** @return null when connected, otherwise the failure reason. */
    private suspend fun tryConnect(): String? {
        return try {
            // Built *before* apply: inside Socket().apply the name `port` resolves to
            // the receiver's own Socket.getPort() — 0 on an unconnected socket — which
            // shadows this client's port. That made every join dial port 0 and be
            // refused, no matter what the address field or the discovery beacon said.
            val target = InetSocketAddress(hostAddress, port)
            val s = Socket().apply {
                tcpNoDelay = true
                keepAlive = true
                connect(target, CONNECT_TIMEOUT_MS)
                // The host pings every 5 s, so silence for 30 s means the link is dead.
                soTimeout = READ_TIMEOUT_MS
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
                    sampleRate = sampleRate,
                    protocolVersion = NetworkProtocol.PROTOCOL_VERSION
                )
            )
            startPinging()
            withContext(mainDispatcher) { onConnected() }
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
                    is NetworkProtocol.IncomingPacket.KeepAlive -> t.markInbound()
                    is NetworkProtocol.IncomingPacket.Audio -> Unit // guests never receive audio
                    is NetworkProtocol.IncomingPacket.Control -> {
                        t.markInbound()
                        val message = runCatching {
                            NetworkProtocol.decodeHostPayload(packet.payload)
                        }.getOrNull() ?: continue
                        if (message is HostToClient.Pong) {
                            val rtt = System.currentTimeMillis() - message.sentAtMs
                            if (rtt in 0..60_000) lastRttMs = rtt
                            continue
                        }
                        withContext(mainDispatcher) { onServerMessage(message) }
                    }
                }
            }
        } catch (_: java.net.SocketTimeoutException) {
            // Say nothing on the wire and the host has probably gone: the reconnect loop
            // below decides whether to try again.
        } catch (_: IOException) {
            // Treated as a drop.
        }
        isConnected = false
    }

    private fun handleClosed() {
        isConnected = false
    }

    /**
     * Sends a ping every [PING_INTERVAL_MS] on top of the transport keep-alive.
     *
     * The keep-alive keeps the NAT mapping warm; the ping is what gives the guest UI a
     * number ("link 12 ms") and lets the host notice a dead socket in bounded time. The
     * first one goes out immediately so the badge has a value within a second of joining.
     */
    private fun startPinging() {
        pingJob?.cancel()
        pingJob = launch {
            while (isActive && shouldReconnect) {
                val seq = ++pingSeq
                send(ClientToHost.Ping(seq = seq, sentAtMs = System.currentTimeMillis()))
                kotlinx.coroutines.delay(PING_INTERVAL_MS)
            }
        }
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

    /**
     * Cumulative (frames enqueued, frames conflated away) — the inputs
     * [com.openkaraoke.audio.MicLinkController] compresses against.
     */
    fun micStats(): Pair<Long, Long> {
        val t = transport ?: return 0L to 0L
        return t.audioSent.get() to t.audioConflated.get()
    }

    /**
     * Abandons the room *permanently*: no reconnect, no goodbye message.
     *
     * Different from [disconnect] in one way that matters: a removed guest must not send
     * `Leave` (the host has already forgotten them, and a late `Leave` would be confusing)
     * and must not let the reconnect loop fire. The loop is cancelled *and* the flag is
     * cleared before the transport closes, so `connectLoop` cannot restart it.
     */
    fun leaveForGood() {
        shouldReconnect = false
        isConnected = false
        connectJob?.cancel()
        connectJob = null
        pingJob?.cancel()
        pingJob = null
        closeQuietly()
        job.cancel()
    }

    /** Clean goodbye; stops the reconnect loop. */
    fun disconnect() {
        shouldReconnect = false
        pingJob?.cancel()
        send(ClientToHost.Leave(guestId))
        closeQuietly()
        connectJob?.cancel()
        job.cancel()
        isConnected = false
    }

    private fun closeQuietly() {
        pingJob?.cancel()
        pingJob = null
        transport?.close("Client closed")
        transport = null
        runCatching { socket?.close() }
        socket = null
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val MAX_RECONNECT_ATTEMPTS = 12
        /** Extra tries for a join that has never connected; see [connectLoop]. */
        private const val MAX_INITIAL_ATTEMPTS = 2
        private const val PING_INTERVAL_MS = 4_000L
        private const val READ_TIMEOUT_MS = 30_000
    }
}
