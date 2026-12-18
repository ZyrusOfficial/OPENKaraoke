package com.openkaraoke.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket

/**
 * One TCP connection, one writer.
 *
 * The bug this replaces
 * --------------------
 * Both the host and the guest did this for every microphone frame:
 *
 * ```
 * launch(Dispatchers.IO) { synchronized(writeLock) { socket.write(frame) } }
 * ```
 *
 * That is one coroutine per 21 ms frame, all serialising on one lock, scheduled on a
 * pool sized by CPU count. Under load the frames are granted the lock out of order, the
 * socket sees interleaved late frames, and the receiving end hears a stutter that the
 * echo gate cannot distinguish from room noise. It also made a dropped connection
 * visible only after a write failed on some unlucky coroutine.
 *
 * Here a channel is the only path to the socket. A single writer coroutine drains it in
 * order, sequentially. Two policies:
 *
 *  * [send] — control messages. Never dropped; if the channel is full we wait, because
 *    losing a "join" is worse than a slow frame.
 *  * [sendAudio] — microphone frames. Conflated: when the writer falls behind, the
 *    oldest queued frame is dropped and the newest is kept. Late audio is worse than a
 *    20 ms gap, and keeping the newest keeps the mouth aligned with the sound.
 */
class EdgeTransport(
    private val socket: Socket,
    private val scope: CoroutineScope,
    /** Called on the IO thread when the socket dies, with the reason if known. */
    private val onClosed: (reason: String?) -> Unit = {},
) {

    private val output = DataOutputStream(socket.getOutputStream().buffered())
    private val input = DataInputStream(socket.getInputStream().buffered())

    private val control = Channel<ByteArray>(capacity = CAPACITY)
    private val audio = Channel<ByteArray>(capacity = AUDIO_CAPACITY)

    /** Cumulative microphone frames accepted into the audio queue. */
    val audioSent = java.util.concurrent.atomic.AtomicLong()

    /** Cumulative microphone frames dropped by conflation (the writer was behind). */
    val audioConflated = java.util.concurrent.atomic.AtomicLong()

    @Volatile
    private var closed = false

    /**
     * Wall-clock time of the last *complete* inbound packet.
     *
     * The read loop is blocking, so a phone that disappears without a FIN leaves it
     * parked forever and the guest's slot is never freed. The host pings every 5 s, so
     * this timestamp is the liveness signal the heartbeat loop checks.
     */
    @Volatile
    var lastInboundMs: Long = System.currentTimeMillis()
        private set

    /** Called by the owner's read loop after each successful [NetworkProtocol.readPacket]. */
    fun markInbound() {
        lastInboundMs = System.currentTimeMillis()
    }

    val isOpen: Boolean get() = !closed

    /**
     * The single writer. Started lazily on the first send so an inbound-only connection
     * does not pay for it, and so the transport can be constructed before its owner has a
     * reference to return from `onClosed`.
     */
    private var writer: kotlinx.coroutines.Job? = null
    private val writerLock = Any()

    private fun ensureWriter() {
        if (writer != null || closed) return
        synchronized(writerLock) {
            if (writer != null || closed) return
            writer = scope.launch(Dispatchers.IO) { writeLoop() }
        }
    }

    private suspend fun writeLoop() {
        // `isActive` is a CoroutineScope property; inside a suspend function the receiver
        // is the enclosing class, not the coroutine, so read the job instead.
        while (currentCoroutineContext().isActive && !closed) {
            // Control first: a join or a skip must never sit behind a burst of audio.
            val controlFrame = control.tryReceive().getOrNull()
            if (controlFrame != null) {
                if (!write(controlFrame)) break
                continue
            }
            val audioFrame = audio.tryReceive().getOrNull()
            if (audioFrame != null) {
                if (!write(audioFrame)) break
                continue
            }
            // Nothing ready: suspend on whichever arrives first.
            val next = selectNext() ?: break
            if (!write(next)) break
        }
        shutdown(null)
    }

    /**
     * Waits for either queue to have work, without a busy loop.
     *
     * A real `select` would need the experimental `kotlinx-coroutines-select` API, which
     * is not worth a dependency for two channels: both are capacity-bounded and the
     * writer is the only consumer, so a 2 ms tick on an idle socket costs nothing (an
     * idle socket is not sending audio at all).
     */
    private suspend fun selectNext(): ByteArray? {
        while (!closed && control.isEmpty && audio.isEmpty) {
            delay(IDLE_POLL_MS)
        }
        if (closed) return null
        return control.tryReceive().getOrNull() ?: audio.tryReceive().getOrNull()
    }

    fun input(): DataInputStream = input

    /**
     * Queues a control frame. Returns false only if the transport is closed.
     *
     * If the channel is momentarily full we take the oldest queued control frame's
     * place rather than block the caller (which may be the Android main thread): a
     * stale room-state broadcast is worthless next to the fresh one.
     */
    fun send(frame: ByteArray): Boolean {
        if (closed) return false
        ensureWriter()
        if (control.trySend(frame).isSuccess) return true
        control.tryReceive()
        return control.trySend(frame).isSuccess
    }

    /** Queues a microphone frame, dropping the oldest if the writer is behind. */
    fun sendAudio(frame: ByteArray): Boolean {
        if (closed) return false
        ensureWriter()
        if (audio.trySend(frame).isSuccess) {
            audioSent.incrementAndGet()
            return true
        }
        // Conflate: drop the stale frame, keep the fresh one. The drop is the
        // congestion signal MicLinkController compresses against.
        audio.tryReceive()
        audioConflated.incrementAndGet()
        val queued = audio.trySend(frame).isSuccess
        if (queued) audioSent.incrementAndGet()
        return queued
    }

    /** Sends a zero-length keep-alive so idle NAT/Wi-Fi does not drop the socket. */
    fun keepAlive(): Boolean = send(NetworkProtocol.keepAlive)

    fun close(reason: String? = null) {
        shutdown(reason)
    }

    /**
     * Closes after giving queued control frames a bounded chance to hit the wire.
     *
     * [HostServer.removeClient] queues a "Removed" (or a JoinRejected) and then closes;
     * shutting the writer down immediately cancels it mid-queue, the frame never leaves,
     * and the kicked phone treats the drop as a Wi-Fi hiccup and reconnects. Waiting for
     * the control queue to drain — plus one writer tick for the frame in flight — fixes
     * that. The deadline keeps a wedged socket from blocking the caller, which runs on a
     * read-loop thread; a stalled write just loses the race and closes anyway.
     */
    fun closeAfterFlush(reason: String? = null, flushMs: Long = 200) {
        if (closed) return
        val deadline = System.currentTimeMillis() + flushMs
        while (!closed && !control.isEmpty && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(2)
            } catch (_: InterruptedException) {
                break
            }
        }
        // An empty queue means the writer took the frame; one more tick for the write.
        val remaining = deadline - System.currentTimeMillis()
        if (!closed && remaining > 0) {
            try {
                Thread.sleep(minOf(5L, remaining))
            } catch (_: InterruptedException) {
                // Fall through: closing is the point.
            }
        }
        shutdown(reason)
    }

    private fun write(frame: ByteArray): Boolean {
        return try {
            NetworkProtocol.writeFrame(output, frame)
            true
        } catch (_: IOException) {
            shutdown("Connection lost")
            false
        }
    }

    private fun shutdown(reason: String?) {
        if (closed) return
        closed = true
        control.close()
        audio.close()
        runCatching { socket.close() }
        writer?.cancel()
        onClosed(reason)
    }

    private companion object {
        const val CAPACITY = 64
        const val AUDIO_CAPACITY = 4

        /** Idle wake-up interval for the single writer; only runs when nothing is queued. */
        const val IDLE_POLL_MS = 2L
    }
}
