package com.openkaraoke.security

/**
 * Who is allowed to run the room from a guest phone.
 *
 * The rule the product needs: host-controlled play/pause/skip, *except* for the one guest
 * who typed the PIN on the TV. Master control therefore has to answer three questions,
 * and all three are easy to get subtly wrong:
 *
 *  - may this guest *claim* it (only one holder at a time; a new correct PIN supersedes
 *    the previous holder, so the host does not need a "kick the old master" button);
 *  - may this guest *use* it (the grant is bound to a socket, and a socket that dropped
 *    loses it — a guest who walks out of range must not come back as master on a fresh
 *    connection without typing the PIN again);
 *  - when does it *expire* (a party outlives a forgotten unlock; eight hours covers any
 *    night and automatically ends the permission afterwards).
 *
 * Pure Kotlin, clock injected, so every rule above has a unit test.
 */
class MasterControl(
    private val grantTtlMs: Long = DEFAULT_TTL_MS,
) {

    data class Grant(
        val clientId: String,
        val guestId: String?,
        val guestName: String?,
        val grantedAtMs: Long,
        val expiresAtMs: Long,
    )

    data class Decision(
        val allowed: Boolean,
        val reason: String = "",
    )

    private var grant: Grant? = null

    /** The current grant, expired grants discarded. */
    fun current(nowMs: Long = System.currentTimeMillis()): Grant? {
        val g = grant ?: return null
        if (nowMs >= g.expiresAtMs) {
            grant = null
            return null
        }
        return g
    }

    fun holderName(nowMs: Long = System.currentTimeMillis()): String? =
        current(nowMs)?.guestName

    /**
     * Called after the PIN checked out. Replaces any previous holder.
     *
     * @return the new grant, so the caller can broadcast it and answer the guest.
     */
    fun grant(
        clientId: String,
        guestId: String?,
        guestName: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): Grant {
        val g = Grant(
            clientId = clientId,
            guestId = guestId,
            guestName = guestName,
            grantedAtMs = nowMs,
            expiresAtMs = nowMs + grantTtlMs,
        )
        grant = g
        return g
    }

    /** True when this exact socket holds a live grant. */
    fun isHolder(clientId: String, nowMs: Long = System.currentTimeMillis()): Boolean =
        current(nowMs)?.clientId == clientId

    /** A socket dropped or was superseded: the grant dies with it. */
    fun onClientGone(clientId: String): Grant? {
        if (grant?.clientId != clientId) return null
        grant = null
        return null
    }

    fun release(clientId: String): Boolean {
        if (grant?.clientId != clientId) return false
        grant = null
        return true
    }

    fun revoke() {
        grant = null
    }

    /**
     * Gate for host-authoritative transport messages.
     *
     * A guest with no grant is told *why* rather than silently ignored, because "I pressed
     * skip and nothing happened" is the single most confusing thing this app can do.
     */
    fun checkTransport(clientId: String, nowMs: Long = System.currentTimeMillis()): Decision {
        val g = current(nowMs)
        return when {
            g == null -> Decision(
                false,
                "Only the host can skip. Enter the host's PIN on the TV to control the room from your phone."
            )
            g.clientId == clientId -> Decision(true)
            else -> Decision(
                false,
                "${g.guestName ?: "Another guest"} has master control right now. Ask them, or ask the host."
            )
        }
    }

    companion object {
        /** Eight hours: longer than any karaoke night, shorter than a forgotten phone. */
        const val DEFAULT_TTL_MS = 8 * 60 * 60 * 1000L
    }
}
