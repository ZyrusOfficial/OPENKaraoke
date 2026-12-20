package com.openkaraoke.security

/**
 * Where a *guest's* YouTube search is sent from this phone.
 *
 * The answer is almost always "to the host", because the host now runs a router
 * ([com.openkaraoke.youtube.SearchRouter]) that owns the room's whole YouTube
 * budget: it serves from cache when it can, spends the host's keys first, and
 * delegates to the next member with capacity when the host is out. A guest's own
 * keys are part of that room inventory (reported with `QuotaReport`), not a
 * separate route — so there is no longer a "search locally with my keys" branch
 * that would bypass the shared cache and the shared counters.
 *
 * The rules, dull and total:
 *
 *  - a direct YouTube link or bare video id resolves on any phone with no API
 *    call at all — no round trip, no quota, no cache entry needed;
 *  - everything else goes to the host router, which decides whose keys spend.
 *
 * The master's old "use my own keys" toggle still matters: it is reported to the
 * host as `preferFirst` and lifts the master's phone to the front of the router's
 * priority list — ahead of even the host's own keys — while they hold the PIN.
 */
object MasterSearchPolicy {

    enum class Route {
        /** Resolve on this phone — links and ids only, zero quota. */
        LOCAL,

        /** Ask the host's router; it picks the keys (this phone's may be among them). */
        HOST,
    }

    /**
     * Pre-answer note for the *default* search: the room's catalog, never YouTube.
     * The catalog is the primary path on every phone; YouTube appears only after
     * the explicit "Search on YouTube instead" tap, so this line must not promise
     * quota the search is not spending.
     */
    const val SEARCHING_CATALOG = "Searching the room's catalog…"

    /** Answer note when the catalog itself answered (no quota spent). */
    const val ANSWERED_CATALOG = "From the room's catalog — no quota spent."

    /** Pre-answer note for the explicit YouTube fallback only. */
    const val SEARCHING_YOUTUBE = "Searching YouTube…"

    fun route(query: String): Route =
        if (isDirectReference(query)) Route.LOCAL else Route.HOST

    /** True when this is a pasted URL or an 11-character video id rather than words. */
    fun isDirectReference(query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.contains("youtu.be/") || trimmed.contains("youtube.com/")) return true
        if (trimmed.length == 11 && trimmed.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            return true
        }
        return false
    }

    /**
     * One line for the guest UI, so the routing is never invisible. The caller
     * appends the live inventory ("host 82 · Alice 40") when one has arrived.
     */
    fun describe(route: Route, hasMasterControl: Boolean): String =
        when (route) {
            Route.LOCAL -> "Resolving the link on this phone."
            Route.HOST ->
                if (hasMasterControl) {
                    "Searching through the room — your keys are preferred while you hold master control."
                } else {
                    "Searching through the room's shared YouTube quota."
                }
        }
}
