package com.openkaraoke.model

import kotlinx.serialization.Serializable

/**
 * A song sourced from YouTube. No stream extraction is performed —
 * playback uses the official YouTube IFrame Player API via WebView,
 * so only the videoId is needed on the device.
 */
@Serializable
data class Song(
    val videoId: String,
    val title: String,
    val channel: String,
    val thumbnailUrl: String,
    val addedBy: String? = null,
    /**
     * Guest id of the person who queued this song.
     *
     * [addedBy] is a *display name* and two guests can share one, so anything that grants
     * a privilege based on who asked for the song must use this field, never the name.
     */
    val requesterId: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
    /**
     * How many backing tracks have already failed to play on the host.
     * The host asks YouTubeApi for the next candidate and tries again:
     * 0 = original, 1..N = alternates, -1 = the queue should move on.
     */
    val fallbackAttempt: Int = 0
) {
    fun withAddedBy(addedBy: String, requesterId: String? = this.requesterId): Song =
        copy(addedBy = addedBy, requesterId = requesterId)
}

@Serializable
data class QueueItem(
    val song: Song,
    val position: Int
)

@Serializable
data class Guest(
    val id: String,
    val name: String,
    val joinedAt: Long = System.currentTimeMillis(),
    val isMicOn: Boolean = false
)

/**
 * Current room/session state shared between host and guests.
 */
@Serializable
data class RoomState(
    val roomId: String,
    val hostName: String = "Host",
    val hostIp: String = "",
    val hostPort: Int = 8080,
    val guests: List<Guest> = emptyList(),
    val queue: List<QueueItem> = emptyList(),
    val currentSong: Song? = null,
    /** True when [currentSong] could not be played anywhere; the host console offers Skip. */
    val playbackFailed: Boolean = false,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0,
    val volume: Float = 0.8f,
    /** The join QR badge on the TV stage (a small corner blob; independent of video). */
    val qrVisible: Boolean = true,
    /** The Up Next / now-playing status panel. Hiding status never hides the QR. */
    val showStatus: Boolean = true,
    /**
     * True while the host has muted guest microphones at the output side. Each guest
     * still owns its own mic toggle; this is the room-wide override.
     */
    val guestMicMuted: Boolean = false,
    /** Random per-room token carried in the QR so guests reach the right host. */
    val roomToken: String = "",
    /**
     * The guest currently holding the host's PIN, if any. That guest may use the
     * transport controls from their own phone; everyone else may not.
     */
    val masterGuestId: String? = null,
    val hasYouTubeApiKey: Boolean = false,
    /**
     * How the current song was advanced: [ADVANCE_SONG_ENDED] when the video ran out,
     * [ADVANCE_SKIPPED] when a human pressed Skip.
     *
     * The state was identical either way, so nobody could tell "the song finished" from
     * "the master skipped it" — not in the UI, not in the log, not on the TV. Serialised,
     * so it survives a reconnect like every other field.
     */
    val lastAdvance: String? = null,
    /**
     * A guest's message to the TV stage ("Happy birthday!"), shown as a banner
     * until the host clears it a few seconds later. Empty = nothing on screen.
     */
    val stageMessage: String = "",
    /** Bumped on every send: re-shows identical text and invalidates stale clears. */
    val stageMessageAtMs: Long = 0,
    val updatedAt: Long = System.currentTimeMillis()
) {
    val guestCount: Int
        get() = guests.size

    /** Display name of the guest holding master control, or null. */
    val masterGuestName: String?
        get() = masterGuestId?.let { id -> guests.firstOrNull { it.id == id }?.name }

    companion object {
        /** The video ran out and the next song was promoted automatically. */
        const val ADVANCE_SONG_ENDED = "ended"

        /** A human (host or master) pressed Skip. */
        const val ADVANCE_SKIPPED = "skipped"
    }
}

@Serializable
sealed class ClientToHost {
    /**
     * First message on a socket. [guestId] is the guest phone's stable identity (kept for
     * the process lifetime) so a reconnect resumes the same singer. The host binds it to
     * the socket and ignores any other message's claimed identity.
     */
    @Serializable
    data class Join(
        val guestName: String,
        val guestId: String,
        /** Room token from the QR, when the guest scanned one. */
        val roomToken: String = "",
        /** Guest's capture sample rate, so the host can play the right format. */
        val sampleRate: Int = 0,
        /**
         * Wire protocol the guest speaks. A guest from an older APK that does not send
         * this field is treated as version 1 and refused with an explanation, instead of
         * being half-connected and silently missing messages it does not understand.
         */
        val protocolVersion: Int = 1
    ) : ClientToHost()
    @Serializable
    data class Leave(val guestId: String) : ClientToHost()
    @Serializable
    data class AddSong(val song: Song, val guestId: String) : ClientToHost()
    @Serializable
    data class PlayPause(val guestId: String) : ClientToHost()
    /** Host-authoritative action; guests use [NextRequest] instead. */
    @Serializable
    data class Skip(val guestId: String) : ClientToHost()
    /** A guest asking the host to move on. The host decides. */
    @Serializable
    data class NextRequest(val guestId: String) : ClientToHost()
    @Serializable
    data class SetVolume(val level: Float, val guestId: String) : ClientToHost()
    @Serializable
    data class MicToggle(val isOn: Boolean, val guestId: String) : ClientToHost()

    /** Show [text] on the TV stage for a few seconds (the videoke message board). */
    @Serializable
    data class ShowMessage(val guestId: String, val text: String) : ClientToHost()
    /**
     * Search the room. The default answer is the catalog (fast, no quota); [youtube]
     * asks for the explicit "Search on YouTube instead" backup, which spends keys.
     * Additive with a default so old guests decode unchanged on a new host.
     */
    @Serializable
    data class SearchSongs(
        val query: String,
        val requestId: String,
        val guestId: String,
        val youtube: Boolean = false,
    ) : ClientToHost()

    /**
     * "Here is my YouTube key capacity — put it in the room's inventory."
     *
     * Sent after joining, whenever this phone's key settings change, and after every
     * search this phone executed for the room. Keys themselves never leave the phone:
     * the host learns only *how many* keys exist, how many are healthy, and whether
     * this phone asked to be preferred (the master's "use my own keys" choice).
     */
    @Serializable
    data class QuotaReport(
        val guestId: String,
        val name: String,
        val keyCount: Int,
        val healthyKeys: Int,
        /** The master's "use my own keys first" toggle, so the router can honour it. */
        val preferFirst: Boolean = false,
    ) : ClientToHost()

    /**
     * The answer to [HostToClient.ExecuteSearch]: this phone ran the query on its own
     * keys and the results are coming home. The host relays them to whoever asked and
     * books the quota against this member's inventory entry.
     */
    @Serializable
    data class SearchExecuteResult(
        val requestId: String,
        val songs: List<Song> = emptyList(),
        val error: String? = null,
    ) : ClientToHost()

    /**
     * "Remove that guest from the room." Master control only.
     *
     * Targets a *guest id*, not a socket: the master cannot know another phone's socket,
     * and a guest that reconnects on a new socket must still be removable. The host
     * resolves the id to the current socket and refuses the request unless the sender
     * holds master control (see [com.openkaraoke.security.MasterControl]).
     */
    @Serializable
    data class KickGuest(
        val targetGuestId: String,
        /** Sender, so the host can log/attribute; identity is still the socket. */
        val guestId: String = "",
        val reason: String = "",
    ) : ClientToHost()

    /** Latency probe. The host answers immediately; the guest measures the round trip. */
    @Serializable
    data class Ping(val seq: Long, val sentAtMs: Long) : ClientToHost()

    /**
     * "I typed the PIN shown on the TV; give me the transport controls."
     *
     * The PIN itself never has to be true — the host answers yes or no, with a reason
     * and a wait when it is throttling.
     */
    @Serializable
    data class RequestMaster(val pin: String) : ClientToHost()

    /**
     * Hands master control back voluntarily.
     *
     * Carries the sender's id only because kotlinx.serialization refuses an @Serializable
     * object with no constructor parameters; the host still derives identity from the
     * socket and ignores this field.
     */
    @Serializable
    data class ReleaseMaster(val guestId: String = "") : ClientToHost()
}

@Serializable
sealed class HostToClient {
    @Serializable
    data class Joined(
        val guestId: String,
        val roomState: RoomState,
        /**
         * The host's protocol version. Defaults to the pre-v3 value: a host
         * that never sent this field plays odd-length mic payloads as raw
         * PCM, so guests must keep the microphone uncompressed for it.
         */
        val protocolVersion: Int = 2,
    ) : HostToClient()
    @Serializable
    data class RoomStateUpdate(val roomState: RoomState) : HostToClient()
    @Serializable
    data class SearchResults(
        val requestId: String,
        val songs: List<Song>,
        val error: String? = null,
        /**
         * True when the host's own YouTube keys answered this query — the normal case for
         * a master guest, who deliberately borrows the host's quota instead of spending
         * their own. False only if a future host proxies someone else's keys.
         */
        val searchedByHost: Boolean = true,
        /** How many keys the host rotated through, so the guest UI can say "3 keys". */
        val hostKeyCount: Int = 0,
        /** Who actually executed the search ("Host", "Alice", "cache") — for the route note. */
        val searchedBy: String = "",
    ) : HostToClient()

    /**
     * "Run this query with *your* keys and send the results back" — the router's
     * delegation frame. Sent only to a member the inventory says can serve; the
     * executing phone never sees anyone else's keys, only this query.
     */
    @Serializable
    data class ExecuteSearch(
        val requestId: String,
        val query: String,
    ) : HostToClient()

    /**
     * The room-wide YouTube quota inventory: every member's capacity snapshot, so any
     * phone can show "host 82 · Alice 40 · Bob out" and the search bar still offers
     * YouTube when the host itself has no keys but a member does.
     */
    @Serializable
    data class QuotaInventory(
        val entries: List<YouTubeQuota> = emptyList(),
    ) : HostToClient()
    @Serializable
    data class Error(val message: String) : HostToClient()
    /** Answer to a [ClientToHost.Join]: accepted, or bounced to the right room. */
    @Serializable
    data class JoinRejected(
        val reason: String,
        val hostRoomId: String,
        /** True when the guest should update the app rather than retry. */
        val needsUpdate: Boolean = false
    ) : HostToClient()

    /** Answer to [ClientToHost.Ping], echoed so the guest can compute RTT. */
    @Serializable
    data class Pong(val seq: Long, val sentAtMs: Long, val hostReceivedAtMs: Long) : HostToClient()

    /** Answer to [ClientToHost.RequestMaster]. [expiresAtMs] 0 means "no master control". */
    @Serializable
    data class MasterGranted(val expiresAtMs: Long) : HostToClient()

    @Serializable
    data class MasterDenied(val reason: String, val retryAfterMs: Long = 0) : HostToClient()

    /** Someone (possibly this guest) now holds or released the host PIN. */
    @Serializable
    data class MasterChanged(val guestId: String?, val guestName: String?) : HostToClient()

    /**
     * The master (or the host) removed this guest.
     *
     * Sent immediately before the socket closes, so the removed phone can show "you were
     * removed" and *stop reconnecting* — a plain disconnect looks like a Wi-Fi glitch and
     * the client would fight to rejoin a room it is no longer welcome in.
     */
    @Serializable
    data class Removed(val reason: String) : HostToClient()
}

/**
 * One phone's YouTube search capacity, as the host sees it.
 *
 * The unit is a *search*, not an API unit: one search costs 100 of a key's daily
 * 10 000, so a key buys 100 searches and [remaining] is how many this member can
 * still serve today. The host never learns the key itself — only these counts.
 */
@Serializable
data class YouTubeQuota(
    /** Empty for the host itself; a guest id otherwise. */
    val guestId: String = "",
    val name: String = "",
    val keyCount: Int = 0,
    /** Searches this member can still make today (capacity minus the host's count). */
    val remaining: Int = 0,
    /** False when the member has no keys, is out of quota, or is briefly unreachable. */
    val available: Boolean = false,
)
