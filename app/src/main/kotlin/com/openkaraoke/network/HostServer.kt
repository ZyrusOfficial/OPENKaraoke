package com.openkaraoke.network

import android.content.Context
import android.net.wifi.WifiManager
import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext

/**
 * LAN host for the karaoke room: guests connect over TCP to join, queue songs and stream
 * their microphone.
 *
 * Identity
 * --------
 * Every message arrives on a socket, and the socket decides who is speaking
 * ([SessionRegistry]). A guest that has not joined, or that claims someone else's id, is
 * ignored. Control actions that belong to the host (skip/pause/volume) are refused from
 * guests outright — the worst possible party trick is a stranger skipping your song.
 *
 * Routing
 * -------
 * If the host has a [roomToken], a guest may only join with that token or no token at
 * all. A guest carrying a *different* token is told to go away
 * ([HostToClient.JoinRejected]) instead of silently landing in the wrong party's queue —
 * which is exactly what happens when two phones on the same Wi-Fi both run a room on 8080.
 *
 * Audio
 * -----
 * Microphone frames arrive as raw negative-length frames ([NetworkProtocol]) and go
 * straight to [onMicAudio] with the *verified* sample rate. JSON is never involved.
 */
class HostServer(
    private val context: Context,
    private val port: Int = DEFAULT_PORT,
    /** The room token printed in the QR; empty disables routing checks. */
    var roomToken: String = "",
    private val onClientMessage: (clientId: String, message: ClientToHost) -> Unit = { _, _ -> },
    private val onMicAudio: (clientId: String, pcm: ByteArray, sampleRate: Int) -> Unit = { _, _, _ -> },
    private val onClientConnected: (clientId: String) -> Unit = {},
    private val onClientDisconnected: (clientId: String) -> Unit = {},
) : CoroutineScope {

    private var job = SupervisorJob()
    override val coroutineContext: CoroutineContext
        get() = job + Dispatchers.IO

    private var serverSocket: ServerSocket? = null
    private val clients = ConcurrentHashMap<String, Client>()
    val sessions = SessionRegistry()

    @Volatile
    var isRunning: Boolean = false
        private set

    private var acceptJob: kotlinx.coroutines.Job? = null
    private var heartbeatJob: kotlinx.coroutines.Job? = null

    private class Client(val id: String, val transport: EdgeTransport)

    fun start() {
        if (isRunning) return
        if (!job.isActive) job = SupervisorJob()
        isRunning = true
        acceptJob = launch {
            try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), port), BACKLOG)
                }.let { ss ->
                    serverSocket = ss
                    while (isActive && isRunning && !ss.isClosed) {
                        val socket = try {
                            ss.accept()
                        } catch (_: IOException) {
                            break
                        }
                        configure(socket)
                        attach(socket)
                    }
                }
            } catch (_: IOException) {
                isRunning = false
            }
        }
        // Keeps NAT/Wi-Fi mappings alive and detects half-open sockets, so the guest list
        // does not accumulate ghosts after a phone walks out of range.
        heartbeatJob = launch {
            while (isActive && isRunning) {
                delay(HEARTBEAT_MS)
                clients.values.forEach { it.transport.keepAlive() }
            }
        }
    }

    private fun configure(socket: Socket) {
        runCatching {
            socket.tcpNoDelay = true
            // Detect a phone that vanished without a FIN.
            socket.keepAlive = true
        }
    }

    private fun attach(socket: Socket) {
        val clientId = "${socket.inetAddress?.hostAddress ?: "unknown"}:${socket.port}"
        lateinit var client: Client
        val transport = EdgeTransport(
            socket = socket,
            scope = this,
            onClosed = { reason ->
                if (clients.remove(clientId) != null) {
                    sessions.unbind(clientId)
                    onClientDisconnected(clientId)
                    if (reason != null) {
                        // Logged by the caller; the id is enough to correlate.
                    }
                }
            }
        )
        // EdgeTransport may close immediately inside its writer; register defensively.
        client = Client(clientId, transport)
        val previous = clients.put(clientId, client)
        previous?.transport?.close()
        onClientConnected(clientId)
        launch { readLoop(clientId, transport) }
    }

    private suspend fun readLoop(clientId: String, transport: EdgeTransport) {
        val input = transport.input()
        try {
            while (isActive && transport.isOpen) {
                val packet = NetworkProtocol.readPacket(input) ?: break
                when (packet) {
                    is NetworkProtocol.IncomingPacket.KeepAlive -> Unit
                    is NetworkProtocol.IncomingPacket.Audio -> {
                        val session = sessions.sessionFor(clientId) ?: continue
                        if (session.sampleRate <= 0) continue
                        onMicAudio(clientId, packet.pcm, session.sampleRate)
                    }
                    is NetworkProtocol.IncomingPacket.Control -> {
                        val message = runCatching {
                            NetworkProtocol.decodeClientPayload(packet.payload)
                        }.getOrNull() ?: continue
                        onClientMessage(clientId, message)
                    }
                }
            }
        } catch (_: IOException) {
            // Dropped: the transport's close callback does the bookkeeping.
        } finally {
            transport.close("Guest disconnected")
        }
    }

    /** Sends to one socket. Returns false when unknown or closed. */
    fun sendToClient(clientId: String, message: HostToClient): Boolean {
        val client = clients[clientId] ?: return false
        return client.transport.send(NetworkProtocol.encodeFrame(HostToClient.serializer(), message))
    }

    /** Sends to every socket. */
    fun broadcast(message: HostToClient) {
        val frame = NetworkProtocol.encodeFrame(HostToClient.serializer(), message)
        clients.values.forEach { it.transport.send(frame) }
    }

    /** Closes one socket (used when a guest is kicked or superseded). */
    fun disconnect(clientId: String) {
        clients.remove(clientId)?.transport?.close("Removed")
        sessions.unbind(clientId)
        onClientDisconnected(clientId)
    }

    fun stop() {
        isRunning = false
        heartbeatJob?.cancel()
        acceptJob?.cancel()
        clients.values.forEach { it.transport.close("Host ended the room") }
        clients.clear()
        sessions.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        job.cancel()
    }

    companion object {
        const val DEFAULT_PORT = 8080
        private const val BACKLOG = 16
        private const val HEARTBEAT_MS = 5_000L

        /**
         * The LAN address guests should use.
         *
         * Wi-Fi first, then hotspot, then Ethernet: a phone that is hosting a hotspot has
         * both `wlan0` (client, possibly unconfigured) and `ap0` (the one guests are on).
         * Only site-local IPv4 is considered, because that is what a QR-scanned guest can
         * reach.
         */
        fun getHostIpAddress(context: Context? = null): String? {
            try {
                val candidates = mutableListOf<Pair<Int, String>>()
                for (iface in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val priority = when {
                        iface.name.startsWith("wlan") -> 0
                        iface.name.startsWith("ap") || iface.name.startsWith("swlan") -> 1
                        iface.name.startsWith("eth") -> 2
                        else -> 3
                    }
                    for (address in iface.inetAddresses.toList()) {
                        if (address is Inet4Address && !address.isLoopbackAddress && address.isSiteLocalAddress) {
                            candidates += priority to (address.hostAddress ?: continue)
                        }
                    }
                }
                candidates.minByOrNull { it.first }?.let { return it.second }
            } catch (_: Exception) {
                // Fall through to Wi-Fi manager.
            }
            if (context == null) return null
            return try {
                @Suppress("DEPRECATION")
                val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                val raw = wifi?.connectionInfo?.ipAddress ?: 0
                if (raw == 0) null else
                    "${raw and 0xFF}.${(raw shr 8) and 0xFF}.${(raw shr 16) and 0xFF}.${(raw shr 24) and 0xFF}"
            } catch (_: Exception) {
                null
            }
        }
    }
}
