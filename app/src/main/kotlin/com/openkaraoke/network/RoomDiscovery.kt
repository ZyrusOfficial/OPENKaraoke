package com.openkaraoke.network

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException

/**
 * UDP beacon: the host announces the room, guests listen for it.
 *
 * This is the fallback for every failure mode a QR code cannot fix — camera permission
 * denied, the TV is showing the wrong tab, the host's address changed because it moved
 * from Wi-Fi to hotspot. It is deliberately fire-and-forget: nothing depends on a packet
 * arriving, so a locked-down router that drops broadcasts costs the user nothing but the
 * manual entry they had before.
 *
 * Failure handling, because UDP broadcast is the least reliable thing in this codebase:
 *  - a socket that cannot bind stops the loop instead of spinning;
 *  - a [WifiManager.MulticastLock] is held while announcing or listening: without it,
 *    many devices — Android 9 OEM builds in particular — filter broadcast packets in
 *    the Wi-Fi chipset's power-save path and discovery receives nothing at all;
 *  - the beacon is sent to the /24 broadcast address *and* `255.255.255.255`, because
 *    networks with a non-/24 mask drop the former and others drop the latter;
 *  - listening uses `soTimeout` so the loop can be cancelled promptly;
 *  - a room that stops announcing disappears after [TTL_MS].
 */
class RoomDiscovery {

    private var job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)

    private var broadcastJob: Job? = null
    private var listenJob: Job? = null
    private var socket: DatagramSocket? = null

    /**
     * Held while announcing or listening. Not reference-counted: the lock is idempotent
     * to acquire and is only released when *both* jobs are gone, so a host that stops
     * listening (or a guest that stops announcing) cannot drop the other direction's
     * reception.
     */
    private var multicastLock: WifiManager.MulticastLock? = null

    private val _rooms = MutableStateFlow<List<DiscoveryPacket.Announcement>>(emptyList())
    /** Rooms heard from, freshest first. Empty while nothing is listening. */
    val rooms: StateFlow<List<DiscoveryPacket.Announcement>> = _rooms.asStateFlow()

    /**
     * Makes the Wi-Fi chipset accept broadcast/multicast packets.
     *
     * Android's Wi-Fi power-save drops broadcast traffic unless a lock is held — on
     * some OEM builds (notably Android 9 era) it is dropped even with the screen on.
     * Failure here is non-fatal: discovery degrades to exactly what the app had before
     * discovery existed, the manual address entry.
     */
    private fun holdMulticast(context: Context) {
        if (multicastLock?.isHeld == true) return
        try {
            val wm = context.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            multicastLock = wm.createMulticastLock("OpenKaraoke::Discovery").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
            // Missing permission or no Wi-Fi: manual entry remains the fallback.
        }
    }

    /** Releases the lock once neither announcing nor listening needs it any more. */
    private fun releaseMulticastWhenIdle() {
        if (listenJob?.isActive == true || broadcastJob?.isActive == true) return
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Exception) {
            // A double release on a dying process is not worth crashing over.
        }
        multicastLock = null
    }

    private val heard = LinkedHashMap<String, DiscoveryPacket.Announcement>()

    /**
     * Guards [heard]: the IO listener writes and prunes it while [stopListening]
     * clears it from the main thread. Unsynchronized, those race on the map's
     * internal structure, not just its contents.
     */
    private val heardLock = Any()

    @Volatile
    var isListening: Boolean = false
        private set

    /**
     * Why listening could not start, or null.
     *
     * The listener used to give up silently when UDP 8087 was already taken, which left the
     * lobby saying "Scanning" forever with nothing to see. That is indistinguishable from a
     * router that blocks broadcast, and both look like the app being broken.
     */
    @Volatile
    var listenError: String? = null
        private set

    /** Starts announcing [roomId] on the LAN every [BEACON_INTERVAL_MS]. */
    fun startAnnouncing(
        roomId: String,
        hostName: String,
        port: Int,
        tokenFingerprint: String,
        localIp: String?,
        context: Context,
    ) {
        stopAnnouncing()
        holdMulticast(context)
        broadcastJob = scope.launch {
            val payload = DiscoveryPacket.encode(roomId, hostName, port, tokenFingerprint)
            val bytes = payload.toByteArray(Charsets.UTF_8)
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket(null).apply {
                    broadcast = true
                    reuseAddress = true
                    bind(InetSocketAddress(0))
                }
                val targets = buildList {
                    LinkDiagnostics.broadcastFor(localIp.orEmpty())?.let(::add)
                    // The all-ones broadcast also reaches subnets that are not /24.
                    add("255.255.255.255")
                }.distinct()
                while (isActive) {
                    val packetTargets = targets.mapNotNull { host ->
                        runCatching { InetAddress.getByName(host) }.getOrNull()
                    }
                    for (target in packetTargets) {
                        runCatching {
                            sock.send(DatagramPacket(bytes, bytes.size, target, DiscoveryBroadcast.PORT))
                        }
                    }
                    delay(DiscoveryBroadcast.BEACON_INTERVAL_MS)
                }
            } catch (_: IOException) {
                // Broadcast not permitted on this network: guests can still type the IP.
            } finally {
                runCatching { sock?.close() }
            }
        }
    }

    fun stopAnnouncing() {
        broadcastJob?.cancel()
        broadcastJob = null
        releaseMulticastWhenIdle()
    }

    /** Starts listening for room beacons. Safe to call repeatedly. */
    fun startListening(context: Context) {
        if (isListening) return
        if (!job.isActive) job = SupervisorJob()
        holdMulticast(context)
        listenJob = scope.launch {
            val sock = try {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(DiscoveryBroadcast.PORT))
                    soTimeout = SOCKET_TIMEOUT_MS
                }
            } catch (_: SocketException) {
                // Port busy (another instance, or another app on 8087). Not fatal: the QR
                // code and the manual address still work, so this is a warning, not an error.
                listenError = "Room scanning is unavailable (UDP ${DiscoveryBroadcast.PORT} is in use). " +
                    "Scan the QR code on the TV instead."
                isListening = false
                return@launch
            }
            socket = sock
            listenError = null
            isListening = true
            val buffer = ByteArray(1024)
            try {
                while (isActive) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        sock.receive(packet)
                    } catch (_: java.net.SocketTimeoutException) {
                        prune()
                        continue
                    } catch (_: IOException) {
                        break
                    }
                    val raw = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val address = packet.address?.hostAddress.orEmpty()
                    val announcement = DiscoveryPacket.decode(
                        raw = raw,
                        address = address,
                        receivedAtMs = System.currentTimeMillis()
                    ) ?: continue
                    val key = "${announcement.roomId}@$address"
                    synchronized(heardLock) { heard[key] = announcement }
                    publish()
                }
            } finally {
                runCatching { sock.close() }
                socket = null
                isListening = false
            }
        }
    }

    fun stopListening() {
        listenJob?.cancel()
        listenJob = null
        runCatching { socket?.close() }
        socket = null
        isListening = false
        listenError = null
        synchronized(heardLock) { heard.clear() }
        _rooms.value = emptyList()
        releaseMulticastWhenIdle()
    }

    fun stop() {
        stopAnnouncing()
        stopListening()
        job.cancel()
    }

    private fun prune() {
        val expired = synchronized(heardLock) {
            val before = heard.size
            val now = System.currentTimeMillis()
            heard.entries.removeIf { now - it.value.receivedAtMs > TTL_MS }
            heard.size != before
        }
        if (expired) publish()
    }

    private fun publish() {
        val snapshot = synchronized(heardLock) { heard.values.toList() }
        _rooms.value = DiscoveryPacket.rank(snapshot)
    }

    companion object {
        const val TTL_MS = 12_000L
        private const val SOCKET_TIMEOUT_MS = 2_000
    }
}

/** Ports and intervals for the discovery beacon, kept apart from the packet format. */
object DiscoveryBroadcast {
    /**
     * 8087 sits just above the host's 8080–8090 probe range, so a guest's *listening*
     * socket and a host's *serving* socket never compete for a port.
     */
    const val PORT = 8087
    const val BEACON_INTERVAL_MS = 2_000L
}
