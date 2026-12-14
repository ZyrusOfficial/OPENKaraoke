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
    val addedAt: Long = System.currentTimeMillis(),
    /**
     * How many backing tracks have already failed to play on the host.
     * The host asks YouTubeApi for the next candidate and tries again:
     * 0 = original, 1..N = alternates, -1 = the queue should move on.
     */
    val fallbackAttempt: Int = 0
) {
    fun withAddedBy(addedBy: String): Song = copy(addedBy = addedBy)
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
    var isMicOn: Boolean = false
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
    val updatedAt: Long = System.currentTimeMillis()
) {
    val guestCount: Int
        get() = guests.size

    /** Display name of the guest holding master control, or null. */
    val masterGuestName: String?
        get() = masterGuestId?.let { id -> guests.firstOrNull { it.id == id }?.name }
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
    data class RemoveSong(val position: Int, val guestId: String) : ClientToHost()
    @Serializable
    data class MoveSong(val fromPosition: Int, val toPosition: Int, val guestId: String) : ClientToHost()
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
    @Serializable
    data class RequestQr(val guestId: String) : ClientToHost()
    @Serializable
    data class SearchSongs(val query: String, val requestId: String, val guestId: String) : ClientToHost()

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
    data class Joined(val guestId: String, val roomState: RoomState) : HostToClient()
    @Serializable
    data class RoomStateUpdate(val roomState: RoomState) : HostToClient()
    @Serializable
    data class SongAdded(val song: Song, val addedBy: String) : HostToClient()
    @Serializable
    data class SearchResults(val requestId: String, val songs: List<Song>, val error: String? = null) : HostToClient()
    @Serializable
    data class Error(val message: String) : HostToClient()
    @Serializable
    data class AudioConfig(val sampleRate: Int, val frameSamples: Int) : HostToClient()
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
}
