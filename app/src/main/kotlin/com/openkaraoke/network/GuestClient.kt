package com.openkaraoke.network

import com.openkaraoke.model.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * TCP client running on a guest phone. Connects to the host's IP:port
 * (from the QR code) to join the room and exchange messages.
 */
class GuestClient(
    private val hostAddress: String,
    private val port: Int = 8080,
    private val onServerMessage: (HostToClient) -> Unit = {},
    private val onConnected: () -> Unit = {},
    private val onDisconnected: () -> Unit = {}
) : CoroutineScope {

    private val job = SupervisorJob()
    override val coroutineContext: CoroutineContext = job + Dispatchers.Default

    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: DataOutputStream? = null
    private var isConnected = false
    private val json = Json { ignoreUnknownKeys = true }

    fun connect() {
        launch {
            try {
                socket = Socket()
                socket?.connect(InetSocketAddress(hostAddress, port), 5000)
                input = DataInputStream(socket!!.inputStream)
                output = DataOutputStream(socket!!.outputStream)
                isConnected = true
                withContext(Dispatchers.Main) { onConnected() }
                readLoop()
            } catch (e: IOException) {
                isConnected = false
                withContext(Dispatchers.Main) { onDisconnected() }
            }
        }
    }

    private fun readLoop() {
        try {
            while (isConnected && socket?.isConnected == true && !socket?.isClosed) {
                try {
                    val length = input!!.readInt()
                    if (length <= 0 || length > 10_000_000) continue
                    val frame = ByteArray(length)
                    input!!.readFully(frame)
                    val message = json.decodeFromString(
                        HostToClient.serializer(),
                        String(frame.copyOfRange(4, 4 + length))
                    )
                    withContext(Dispatchers.Main) { onServerMessage(message) }
                } catch (e: EOFException) {
                    break
                } catch (e: IOException) {
                    break
                }
            }
        } finally {
            disconnect()
            withContext(Dispatchers.Main) { onDisconnected() }
        }
    }

    fun send(message: ClientToHost): Boolean {
        if (!isConnected || output == null) return false
        val frame = NetworkProtocol.encodeFrame(ClientToHost.serializer(), message)
        return try {
            output!!.writeInt(frame.size)
            output!!.write(frame)
            output!!.flush()
            true
        } catch (e: IOException) {
            disconnect()
            false
        }
    }

    fun disconnect() {
        isConnected = false
        try { input?.close() } catch (_: IOException) {}
        try { output?.close() } catch (_: IOException) {}
        try { socket?.close() } catch (_: IOException) {}
        socket = null
        input = null
        output = null
    }
}
