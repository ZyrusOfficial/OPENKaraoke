package com.openkaraoke.network

import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import kotlinx.coroutines.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.CoroutineContext

/**
 * TCP client running on a guest phone. Connects to the host's IP:port
 * (from the QR code or manual entry) to join the room and exchange messages/mic audio.
 */
class GuestClient(
    private val hostAddress: String,
    private val port: Int = 8080,
    private val onServerMessage: (HostToClient) -> Unit = {},
    private val onConnected: () -> Unit = {},
    private val onDisconnected: (String?) -> Unit = {}
) : CoroutineScope {

    private var job = SupervisorJob()
    override val coroutineContext: CoroutineContext
        get() = job + Dispatchers.Default

    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: DataOutputStream? = null
    private val writeLock = Any()

    @Volatile
    var isConnected: Boolean = false
        private set

    fun connect() {
        if (isConnected) return
        if (!job.isActive) {
            job = SupervisorJob()
        }
        launch(Dispatchers.IO) {
            var disconnectReason: String? = null
            try {
                val s = Socket()
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(hostAddress, port), 5000)
                socket = s
                input = DataInputStream(s.inputStream)
                output = DataOutputStream(s.outputStream)
                isConnected = true
                withContext(Dispatchers.Main) { onConnected() }
                readLoop()
            } catch (e: IOException) {
                isConnected = false
                disconnectReason = e.message ?: "Unable to connect to $hostAddress:$port"
            } finally {
                closeInternal()
                withContext(Dispatchers.Main) { onDisconnected(disconnectReason) }
            }
        }
    }

    private suspend fun readLoop() {
        while (isConnected && socket?.isConnected == true && socket?.isClosed != true) {
            try {
                val stream = input ?: break
                val packet = NetworkProtocol.readPacket(stream) ?: continue
                if (packet is NetworkProtocol.IncomingPacket.Control) {
                    val message = runCatching {
                        NetworkProtocol.decodeHostPayload(packet.payload)
                    }.getOrNull() ?: continue
                    withContext(Dispatchers.Main) { onServerMessage(message) }
                }
            } catch (_: EOFException) {
                break
            } catch (_: IOException) {
                break
            }
        }
    }

    fun send(message: ClientToHost) {
        if (!isConnected) return
        val frame = NetworkProtocol.encodeFrame(ClientToHost.serializer(), message)
        launch(Dispatchers.IO) {
            writeBytes(frame)
        }
    }

    fun sendAudio(pcm: ByteArray) {
        if (!isConnected || pcm.isEmpty()) return
        val frame = NetworkProtocol.encodeAudioFrame(pcm)
        launch(Dispatchers.IO) {
            writeBytes(frame)
        }
    }

    private fun writeBytes(frame: ByteArray): Boolean {
        val out = output ?: return false
        return synchronized(writeLock) {
            try {
                NetworkProtocol.writeFrame(out, frame)
                true
            } catch (_: IOException) {
                closeInternal()
                false
            }
        }
    }

    private fun closeInternal() {
        isConnected = false
        try { input?.close() } catch (_: IOException) {}
        try { output?.close() } catch (_: IOException) {}
        try { socket?.close() } catch (_: IOException) {}
        socket = null
        input = null
        output = null
    }

    fun disconnect() {
        closeInternal()
        job.cancel()
    }
}
