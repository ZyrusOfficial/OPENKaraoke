package com.openkaraoke.network

import android.content.Context
import android.net.wifi.WifiManager
import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import kotlinx.coroutines.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext

/**
 * TCP server running on the host phone. Guests connect to this server
 * to join the karaoke room, add songs, stream mic audio, and control playback.
 *
 * The host IP address is embedded in the QR code that guests scan.
 */
class HostServer(
    private val context: Context,
    private val port: Int = 8080,
    private val onClientMessage: (String, ClientToHost) -> Unit = { _, _ -> },
    private val onMicAudio: (String, ByteArray) -> Unit = { _, _ -> },
    private val onClientConnected: (String) -> Unit = {},
    private val onClientDisconnected: (String) -> Unit = {}
) : CoroutineScope {

    private var serverJob = SupervisorJob()
    override val coroutineContext: CoroutineContext
        get() = serverJob + Dispatchers.Default

    private var serverSocket: ServerSocket? = null
    private val clients = ConcurrentHashMap<String, ClientHandler>()

    @Volatile
    var isRunning: Boolean = false
        private set

    fun start() {
        if (isRunning) return
        if (!serverJob.isActive) {
            serverJob = SupervisorJob()
        }
        isRunning = true
        launch(Dispatchers.IO) {
            try {
                val ss = ServerSocket(port, 50, InetAddress.getByName("0.0.0.0"))
                serverSocket = ss
                while (isRunning && !ss.isClosed) {
                    val socket = ss.accept() ?: break
                    socket.tcpNoDelay = true
                    val handler = ClientHandler(socket)
                    clients[handler.clientId] = handler
                    onClientConnected(handler.clientId)
                    launch(Dispatchers.IO) { handler.run() }
                }
            } catch (_: IOException) {
                // Socket closed or failed to bind
            } finally {
                isRunning = false
            }
        }
    }

    fun stop() {
        isRunning = false
        clients.values.forEach { it.close() }
        clients.clear()
        try { serverSocket?.close() } catch (_: IOException) {}
        serverSocket = null
        serverJob.cancel()
    }

    fun broadcast(message: HostToClient) {
        val frame = NetworkProtocol.encodeFrame(HostToClient.serializer(), message)
        launch(Dispatchers.IO) {
            val disconnected = mutableListOf<String>()
            clients.forEach { (id, handler) ->
                if (!handler.send(frame)) {
                    disconnected.add(id)
                }
            }
            disconnected.forEach { clients.remove(it) }
        }
    }

    fun sendToClient(clientId: String, message: HostToClient): Boolean {
        val handler = clients[clientId] ?: return false
        val frame = NetworkProtocol.encodeFrame(HostToClient.serializer(), message)
        launch(Dispatchers.IO) {
            if (!handler.send(frame)) {
                clients.remove(clientId)
            }
        }
        return true
    }

    inner class ClientHandler(private val socket: Socket) {
        val clientId: String = "${socket.inetAddress?.hostAddress ?: "unknown"}:${socket.port}"
        private val input = DataInputStream(socket.inputStream)
        private val output = DataOutputStream(socket.outputStream)
        private val writeLock = Any()

        @Volatile
        private var isOpen = true

        suspend fun run() {
            try {
                while (isOpen && socket.isConnected && !socket.isClosed) {
                    try {
                        val packet = NetworkProtocol.readPacket(input) ?: continue
                        when (packet) {
                            is NetworkProtocol.IncomingPacket.Control -> {
                                val message = runCatching {
                                    NetworkProtocol.decodeClientPayload(packet.payload)
                                }.getOrNull() ?: continue
                                onClientMessage(clientId, message)
                            }
                            is NetworkProtocol.IncomingPacket.Audio -> {
                                onMicAudio(clientId, packet.pcm)
                            }
                        }
                    } catch (_: EOFException) {
                        break
                    } catch (_: IOException) {
                        break
                    }
                }
            } finally {
                close()
                clients.remove(clientId)
                onClientDisconnected(clientId)
            }
        }

        fun send(frame: ByteArray): Boolean {
            if (!isOpen) return false
            return synchronized(writeLock) {
                try {
                    NetworkProtocol.writeFrame(output, frame)
                    true
                } catch (_: IOException) {
                    close()
                    false
                }
            }
        }

        fun close() {
            isOpen = false
            try { input.close() } catch (_: IOException) {}
            try { output.close() } catch (_: IOException) {}
            try { socket.close() } catch (_: IOException) {}
        }
    }

    companion object {
        fun getHostIpAddress(context: Context): String? {
            // Prefer NetworkInterface lookup (works on Wi-Fi, hotspot, Ethernet across Android 9-16 without location permission)
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                val candidates = mutableListOf<Pair<Int, String>>()
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val name = iface.name.lowercase()
                    val priority = when {
                        name.startsWith("wlan") -> 0
                        name.startsWith("ap") || name.startsWith("swlan") -> 1
                        name.startsWith("eth") -> 2
                        else -> 3
                    }
                    for (addr in iface.inetAddresses.toList()) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            candidates.add(priority to (addr.hostAddress ?: continue))
                        }
                    }
                }
                candidates.minByOrNull { it.first }?.second?.let { return it }
            } catch (_: Exception) {
                // Fall back to WifiManager below
            }

            return try {
                @Suppress("DEPRECATION")
                val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                val ipInt = wifiManager.connectionInfo?.ipAddress ?: 0
                if (ipInt != 0) {
                    "${ipInt and 0xFF}.${(ipInt shr 8) and 0xFF}.${(ipInt shr 16) and 0xFF}.${(ipInt shr 24) and 0xFF}"
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
