package com.openkaraoke.network

import android.content.Context
import android.net.wifi.WifiManager
import com.openkaraoke.model.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * TCP server running on the host phone. Guests connect to this server
 * to join the karaoke room, add songs, and control playback.
 *
 * The host IP address is embedded in the QR code that guests scan.
 */
class HostServer(
    private val context: Context,
    private val port: Int = 8080,
    private val onClientMessage: (String, ClientToHost) -> Unit = {},
    private val onClientConnected: (String) -> Unit = {},
    private val onClientDisconnected: (String) -> Unit = {}
) : CoroutineScope {

    private val serverJob = SupervisorJob()
    override val coroutineContext: CoroutineContext = serverJob + Dispatchers.Default

    private val serverSocket: ServerSocket? by lazy {
        ServerSocket(port, 50, InetAddress.getByName("0.0.0.0"))
    }

    private val clients = mutableMapOf<String, ClientHandler>()
    private val json = Json { ignoreUnknownKeys = true }

    var isRunning: Boolean = false
        private set

    fun start() {
        if (isRunning) return
        isRunning = true
        launch(Dispatchers.IO) {
            try {
                while (isRunning) {
                    val socket = serverSocket?.accept() ?: break
                    val handler = ClientHandler(socket)
                    clients[handler.clientId] = handler
                    withContext(Dispatchers.IO) {
                        onClientConnected(handler.clientId)
                    }
                    launch(Dispatchers.IO) { handler.run() }
                }
            } catch (e: IOException) {
                if (isRunning) {
                    // Log or callback error
                }
            }
        }
    }

    fun stop() {
        isRunning = false
        clients.values.forEach { it.close() }
        clients.clear()
        try { serverSocket?.close() } catch (_: IOException) {}
        serverJob.cancel()
    }

    fun broadcast(message: HostToClient) {
        val frame = NetworkProtocol.encodeFrame(HostToClient.serializer(), message)
        val disconnected = mutableListOf<String>()
        clients.forEach { (id, handler) ->
            if (!handler.send(frame)) {
                disconnected.add(id)
            }
        }
        disconnected.forEach { clients.remove(it) }
    }

    fun sendToClient(clientId: String, message: HostToClient): Boolean {
        val handler = clients[clientId] ?: return false
        return handler.send(NetworkProtocol.encodeFrame(message))
    }

    inner class ClientHandler(private val socket: Socket) {
        val clientId: String = socket.inetAddress.hostAddress + ":" + socket.port
        private val input = DataInputStream(socket.inputStream)
        private val output = DataOutputStream(socket.outputStream)
        private var isOpen = true

        fun run() {
            try {
                while (isOpen && socket.isConnected && !socket.isClosed) {
                    try {
                        val length = input.readInt()
                        if (length <= 0 || length > 10_000_000) continue
                        val frame = ByteArray(length)
                        input.readFully(frame)
                        val message = json.decodeFromString(
                            ClientToHost.serializer(),
                            String(frame.copyOfRange(4, 4 + length))
                        )
                        withContext(Dispatchers.Default) {
                            onClientMessage(clientId, message)
                        }
                    } catch (e: EOFException) {
                        break
                    } catch (e: IOException) {
                        break
                    }
                }
            } finally {
                close()
                withContext(Dispatchers.Default) {
                    onClientDisconnected(clientId)
                }
            }
        }

        fun send(frame: ByteArray): Boolean {
            if (!isOpen) return false
            try {
                output.writeInt(frame.size)
                output.write(frame)
                output.flush()
                return true
            } catch (e: IOException) {
                close()
                return false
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
            val wifiManager = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val wifiInfo = wifiManager.connectionInfo
            if (wifiInfo == null) return null
            val ipInt = wifiInfo.ipAddress
            return if (ipInt != 0) {
                (ipInt and 0xFF).toString() + "." +
                    ((ipInt shr 8) and 0xFF).toString() + "." +
                    ((ipInt shr 16) and 0xFF).toString() + "." +
                    ((ipInt shr 24) and 0xFF).toString()
            } else null
        }
    }
}
