package com.openkaraoke.network

import android.content.Context
import android.net.wifi.WifiManager
import com.openkaraoke.audio.MicCodec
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
    /** Preferred port; when busy the server walks the range up to [PORT_SCAN_END]. */
    private val port: Int = DEFAULT_PORT,
    /** The room token printed in the QR; empty disables routing checks. */
    var roomToken: String = "",
    private val onClientMessage: (clientId: String, message: ClientToHost) -> Unit = { _, _ -> },
    private val onMicAudio: (clientId: String, pcm: ByteArray, sampleRate: Int) -> Unit = { _, _, _ -> },
    private val onClientConnected: (clientId: String) -> Unit = {},
    /**
     * A socket went away. [guestId] is the identity it had bound (null when it never
     * joined) — passed so the Activity can retire per-guest state such as the YouTube
     * quota inventory entry without a reverse lookup that the registry no longer has.
     */
    private val onClientDisconnected: (clientId: String, guestId: String?) -> Unit = { _, _ -> },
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

    /**
     * The port actually bound. A second OpenKaraoke on the same Wi-Fi (two phones both
     * hosting, or the host restarted before the old socket timed out) used to fail the
     * bind and leave the app *looking* like it was hosting while nothing was listening —
     * the QR advertised 8080 and every guest timed out. Now the bind walks the range and
     * the QR, the discovery beacon and the room state all use this value.
     */
    @Volatile
    var boundPort: Int = port
        private set

    /** Last bind failure, surfaced in the host console instead of a silent no-op. */
    @Volatile
    var lastBindError: String? = null
        private set

    /**
     * The socket currently allowed to use host transport controls, or null. Set by the
     * Activity when a guest proves the PIN; cleared on disconnect, room reset and when the
     * host revokes it.
     */
    @Volatile
    var masterClientId: String? = null
        private set

    fun setMaster(clientId: String?) {
        masterClientId = clientId
    }

    fun clearMaster() {
        masterClientId = null
    }

    private class Client(val id: String, val transport: EdgeTransport)

    /** Binds the first free port in [PORT_SCAN_START]..[PORT_SCAN_END]. */
    private fun bindServerSocket(): ServerSocket? {
        lastBindError = null
        val candidates = listOf(port) + (PORT_SCAN_START..PORT_SCAN_END).filter { it != port }
        var firstError: String? = null
        for (candidatePort in candidates) {
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), candidatePort), BACKLOG)
                }
                boundPort = candidatePort
                return ss
            } catch (e: IOException) {
                if (firstError == null) firstError = e.message ?: "Port $candidatePort is busy"
            }
        }
        lastBindError = firstError ?: "No free port in $PORT_SCAN_START–$PORT_SCAN_END"
        return null
    }

    fun start() {
        if (isRunning) return
        if (!job.isActive) job = SupervisorJob()
        // Bind *here*, synchronously, before returning: the Activity reads [boundPort]
        // and [lastBindError] on the very next line to build the QR code and the room
        // state. Binding inside the coroutine would race that read and advertise the
        // default port even when the bind was moved to another one.
        val ss = bindServerSocket()
        if (ss == null) {
            // Loud, not silent: the Activity reads lastBindError and shows it.
            isRunning = false
            return
        }
        serverSocket = ss
        isRunning = true
        acceptJob = launch {
            try {
                while (isActive && isRunning && !ss.isClosed) {
                    val socket = try {
                        ss.accept()
                    } catch (_: IOException) {
                        break
                    }
                    configure(socket)
                    attach(socket)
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
                val now = System.currentTimeMillis()
                clients.values.forEach { client ->
                    client.transport.keepAlive()
                    // A guest that has not been heard from in three heartbeat windows is
                    // gone — a phone whose Wi-Fi died without a FIN leaves the socket
                    // half-open, and the old code kept its singer in the room forever.
                    val last = client.transport.lastInboundMs
                    if (last > 0 && now - last > STALE_AFTER_MS) {
                        client.transport.close("No response from guest")
                    }
                }
            }
        }
    }

    private fun configure(socket: Socket) {
        runCatching {
            socket.tcpNoDelay = true
            // Detect a phone that vanished without a FIN.
            socket.keepAlive = true
            // Both ends send a heartbeat every 5 s, so 20 s of silence means the link is
            // dead even if the OS has not noticed yet. Without this a read blocks
            // forever and the guest's slot is never freed.
            socket.soTimeout = READ_TIMEOUT_MS
        }
    }

    private fun attach(socket: Socket) {
        val clientId = "${socket.inetAddress?.hostAddress ?: "unknown"}:${socket.port}"
        lateinit var client: Client
        val transport = EdgeTransport(
            socket = socket,
            scope = this,
            onClosed = { _ ->
                onSocketGone(clientId)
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
                transport.markInbound()
                when (packet) {
                    is NetworkProtocol.IncomingPacket.KeepAlive -> Unit
                    is NetworkProtocol.IncomingPacket.Audio -> {
                        val session = sessions.sessionFor(clientId) ?: continue
                        if (session.sampleRate <= 0) continue
                        // Parity dispatch: even payload = raw PCM16, odd = ADPCM
                        // (v3 guests under congestion). A malformed compressed
                        // frame is dropped, never played as noise.
                        val pcm = MicCodec.decodeToPcm(packet.pcm) ?: continue
                        onMicAudio(clientId, pcm, session.sampleRate)
                    }
                    is NetworkProtocol.IncomingPacket.Control -> {
                        val message = runCatching {
                            NetworkProtocol.decodeClientPayload(packet.payload)
                        }.getOrNull() ?: continue
                        // Latency probes are answered here, not in the Activity: they
                        // are transport housekeeping and must not queue behind UI work.
                        if (message is ClientToHost.Ping) {
                            sendToClient(
                                clientId,
                                HostToClient.Pong(
                                    seq = message.seq,
                                    sentAtMs = message.sentAtMs,
                                    hostReceivedAtMs = System.currentTimeMillis()
                                )
                            )
                            continue
                        }
                        onClientMessage(clientId, message)
                    }
                }
            }
        } catch (_: java.net.SocketTimeoutException) {
            // Sixty seconds of inbound silence: the heartbeat's 16 s staleness drop
            // should have fired long before this, so reaching the timeout means the
            // link is well and truly gone. The finally below closes the transport
            // either way — a timeout *is* a drop, whatever older comments claimed.
        } catch (_: IOException) {
            // Dropped: the transport's close callback does the bookkeeping.
        } finally {
            transport.close("Guest disconnected")
        }
    }

    /**
     * Tells a guest it was removed, then closes the socket.
     *
     * The message goes out *first*, and the close is [EdgeTransport.closeAfterFlush]:
     * a bounded drain so the writer actually flushes the "Removed" frame before the
     * socket dies. Without that drain the kicked phone sees a dead connection, treats
     * it as a Wi-Fi hiccup, and reconnects — twelve times if it has to.
     */
    fun removeClient(clientId: String, reason: String) {
        sendToClient(clientId, HostToClient.Removed(reason))
        disconnect(clientId)
    }

    /** Sends to one socket. Returns false when unknown or closed. */
    fun sendToClient(clientId: String, message: HostToClient): Boolean {
        val client = clients[clientId] ?: return false
        return client.transport.send(NetworkProtocol.encodeFrame(HostToClient.serializer(), message))
    }

    /** Sends to every *joined* socket; an unjoined connection learns nothing about the room. */
    fun broadcast(message: HostToClient) {
        val frame = NetworkProtocol.encodeFrame(HostToClient.serializer(), message)
        clients.values.forEach { client ->
            if (sessions.guestIdFor(client.id) != null) client.transport.send(frame)
        }
    }

    /**
     * Closes one socket (used when a guest is kicked or superseded).
     *
     * Uses [EdgeTransport.closeAfterFlush] so a frame queued moments earlier — the
     * kick's "Removed", a JoinRejected — reaches the wire before the socket dies.
     * Room teardown ([stop]) keeps the fast path: nothing pending there matters.
     */
    fun disconnect(clientId: String) {
        if (masterClientId == clientId) masterClientId = null
        clients.remove(clientId)?.transport?.closeAfterFlush("Removed")
        val guestId = sessions.unbind(clientId)
        onClientDisconnected(clientId, guestId)
    }

    /** Called by the transport callback path when a socket dies on its own. */
    private fun onSocketGone(clientId: String) {
        if (clients.remove(clientId) != null) {
            if (masterClientId == clientId) masterClientId = null
            val guestId = sessions.unbind(clientId)
            onClientDisconnected(clientId, guestId)
        }
    }

    fun stop() {
        isRunning = false
        masterClientId = null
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

        /** Ports tried in order when [DEFAULT_PORT] is taken. */
        const val PORT_SCAN_START = 8080
        const val PORT_SCAN_END = 8090

        private const val BACKLOG = 16
        private const val HEARTBEAT_MS = 5_000L

        /** Three missed heartbeats. */
        private const val STALE_AFTER_MS = 16_000L

        /** A socket that says nothing at all for this long is closed by the read loop. */
        private const val READ_TIMEOUT_MS = 60_000

        /**
         * The LAN address guests should use.
         *
         * Wi-Fi first, then hotspot, then Ethernet: a phone that is hosting a hotspot has
         * both `wlan0` (client, possibly unconfigured) and `ap0` (the one guests are on).
         * Only site-local IPv4 is considered, because that is what a QR-scanned guest can
         * reach.
         */
        /** Android emulator NAT-internal address (QEMU user networking). Site-local,
         *  so it passes every "is this a LAN address" test, yet unreachable from the
         *  LAN — a QR code showing it connects guests to nothing. */
        const val EMULATOR_NAT_IP = "10.0.2.15"

        /**
         * Picks the address guests should type or scan, from (interfaceName, address)
         * pairs. Pure so the emulator edge cases are unit-testable.
         *
         * Order: anything real before [EMULATOR_NAT_IP] (globally — a QR showing
         * 10.0.2.15 is always wrong), then wlan > ap/swlan > eth > anything else.
         * The NAT address is still returned when it is all there is, so a NAT-only
         * emulator shows *something* instead of nothing. Enumeration order used to
         * break ties, which is how an LDPlayer host ended up advertising an address
         * no guest could reach while ping to the real IP succeeded.
         */
        fun pickAddress(candidates: List<Pair<String, String>>): String? =
            candidates
                .minWithOrNull(
                    compareBy<Pair<String, String>>(
                        { if (it.second == EMULATOR_NAT_IP) 1 else 0 },
                        {
                            when {
                                it.first.startsWith("wlan") -> 0
                                it.first.startsWith("ap") || it.first.startsWith("swlan") -> 1
                                it.first.startsWith("eth") -> 2
                                else -> 3
                            }
                        }
                    )
                )
                ?.second

        fun getHostIpAddress(context: Context? = null): String? {
            try {
                val candidates = mutableListOf<Pair<String, String>>()
                for (iface in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (address in iface.inetAddresses.toList()) {
                        if (address is Inet4Address && !address.isLoopbackAddress && address.isSiteLocalAddress) {
                            val host = address.hostAddress ?: continue
                            candidates += iface.name to host
                        }
                    }
                }
                pickAddress(candidates)?.let { return it }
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
