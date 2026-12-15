package com.openkaraoke.network

/**
 * Binds each TCP connection to exactly one guest identity.
 *
 * The bug this fixes
 * ------------------
 * The host used to trust the `guestId` *inside* every message. A client could therefore
 * speak as anyone: send `MicAudio` as another singer, or `SetVolume` as the host. It also
 * meant one phone that reconnected (or opened a second socket) appeared twice, because
 * the map was `clientId → guestId` and nothing reconciled the two directions.
 *
 * Here the socket is the identity. `clientId` is assigned by the server when the socket
 * is accepted; a guest proves/claims its identity once with `Join`, and from then on the
 * server answers "which guest is this connection?" itself. Reconnects are recognised by
 * the stable `guestId` the guest phone keeps, so a dropped Wi-Fi moment does not create a
 * ghost singer or move someone to the back of the queue.
 *
 * Every method locks: bindings are written from per-client read loops on IO threads
 * (Join/Leave handling) while the main thread reads them for the member list.
 *
 * Pure Kotlin (no Android, no sockets) so the rules are unit-testable.
 */
class SessionRegistry {

    data class Session(
        val clientId: String,
        val guestId: String,
        val guestName: String,
        /** Room the guest asked for; compared with the host's token for routing. */
        val roomToken: String?,
        val joinedAtMs: Long = System.currentTimeMillis(),
        /** Capture sample rate negotiated by the guest, 0 until it tells us. */
        val sampleRate: Int = 0,
    )

    private val lock = Any()
    private val byClient = HashMap<String, Session>()
    private val clientsByGuest = HashMap<String, String>()

    /** The guest bound to this socket, if it has joined. */
    fun sessionFor(clientId: String): Session? = synchronized(lock) { byClient[clientId] }

    fun guestIdFor(clientId: String): String? = synchronized(lock) { byClient[clientId]?.guestId }

    /**
     * Binds a socket to a guest. If the same guest reconnects on a new socket, the old
     * socket's binding is torn down so only one connection speaks for that guest.
     *
     * @return the previous clientId for this guest, if there was one (the caller should
     *   close it), or null.
     */
    fun bind(
        clientId: String,
        guestId: String,
        guestName: String,
        roomToken: String?,
        sampleRate: Int = 0,
    ): String? = synchronized(lock) {
        require(clientId.isNotBlank()) { "clientId required" }
        require(guestId.isNotBlank()) { "guestId required" }
        val previous = clientsByGuest[guestId]?.takeIf { it != clientId }
        if (previous != null) {
            byClient.remove(previous)
        }
        byClient[clientId] = Session(
            clientId = clientId,
            guestId = guestId,
            guestName = guestName.trim().ifEmpty { "Guest" },
            roomToken = roomToken,
            sampleRate = sampleRate,
        )
        clientsByGuest[guestId] = clientId
        previous
    }

    /** The socket currently bound to [guestId], if that guest is connected. */
    fun clientIdForGuest(guestId: String): String? = synchronized(lock) { clientsByGuest[guestId] }

    /** Removes a socket. Returns the guestId it was holding, if any. */
    fun unbind(clientId: String): String? = synchronized(lock) {
        val session = byClient.remove(clientId) ?: return@synchronized null
        if (clientsByGuest[session.guestId] == clientId) {
            clientsByGuest.remove(session.guestId)
        }
        session.guestId
    }

    fun clear() {
        synchronized(lock) {
            byClient.clear()
            clientsByGuest.clear()
        }
    }
}
