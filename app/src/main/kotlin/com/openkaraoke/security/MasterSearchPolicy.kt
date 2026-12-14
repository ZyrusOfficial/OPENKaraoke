package com.openkaraoke.security

import com.openkaraoke.youtube.ApiKeyPool

/**
 * Where a *master* guest's searches run.
 *
 * The default is **the host**: the master typed the host's PIN to borrow the room, so they
 * borrow the room's YouTube quota too. Their own keys are not spent, and search results are
 * identical to what the TV host sees, which matters when the two phones are on different
 * quotas or different YouTube regions.
 *
 * But that default is wrong for some people, and only the person holding the phone can
 * judge: someone with a spare key and a host who is out of quota would rather spend their
 * own. So this is a per-phone toggle in the master's own settings, and it persists.
 *
 * The rules are deliberately dull and total, which is why they live here, with a unit test,
 * instead of being an `if` buried in the Activity:
 *
 *  - a guest **without** master control always searches through the host (it is the only
 *    path that works; a guest with no key cannot search at all);
 *  - a master with the toggle off searches through the host;
 *  - a master with the toggle on searches locally **only if they actually have a key** —
 *    otherwise falling back to the host is strictly better than showing "no key set";
 *  - a direct YouTube link never needs either: it resolves locally on any phone.
 */
object MasterSearchPolicy {

    enum class Route {
        /** Ask the host to run the query on the host's keys. */
        HOST,

        /** Run it on this phone's own key pool. */
        LOCAL,
    }

    /**
     * @param query what the user typed (used only to detect a direct link/id)
     * @param hasMasterControl true when this phone currently holds the host's PIN grant
     * @param preferLocal true when the master has switched "use my own keys" on
     * @param localKeys this phone's own key count
     */
    fun route(
        query: String,
        hasMasterControl: Boolean,
        preferLocal: Boolean,
        localKeys: Int,
    ): Route {
        // A pasted link or bare video id is resolved without any API call at all, so it
        // does not matter which side would have searched — pick LOCAL and skip the round
        // trip. (YouTubeApi.search short-circuits ids before touching the network.)
        if (isDirectReference(query)) return Route.LOCAL

        if (!hasMasterControl) return Route.HOST
        return if (preferLocal && localKeys > 0) Route.LOCAL else Route.HOST
    }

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
     * One line for the guest UI, so the quirk is never invisible.
     *
     * A user who wonders why their own quota is untouched deserves an answer on screen,
     * not a support message.
     */
    fun describe(route: Route, hasMasterControl: Boolean, hostKeyCount: Int): String =
        when (route) {
            Route.LOCAL -> "Searching with this phone's YouTube keys."
            Route.HOST -> when {
                !hasMasterControl -> "Searching through the host."
                hostKeyCount > 1 -> "Searching with the host's keys ($hostKeyCount keys, rotating)."
                else -> "Searching with the host's key."
            }
        }

    /** Convenience for the caller that owns both facts. */
    fun localKeyCount(pool: ApiKeyPool?): Int = pool?.size ?: 0
}
