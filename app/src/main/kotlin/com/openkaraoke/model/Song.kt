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
    val addedAt: Long = System.currentTimeMillis()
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
    val guests: List<Guest> = emptyList(),
    val queue: List<QueueItem> = emptyList(),
    val currentSong: Song? = null,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0,
    val qrVisible: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun guestCount: Int = guests.size
}

@Serializable
sealed class ClientToHost {
    data class Join(val guestName: String, val guestId: String) : ClientToHost()
    data class AddSong(val song: Song, val guestId: String) : ClientToHost()
    data class RemoveSong(val position: Int, val guestId: String) : ClientToHost()
    data class MoveSong(val fromPosition: Int, val toPosition: Int, val guestId: String) : ClientToHost()
    data class PlayPause(val guestId: String) : ClientToHost()
    data class Skip(val guestId: String) : ClientToHost()
    data class SetVolume(val level: Float, val guestId: String) : ClientToHost()
    data class MicToggle(val isOn: Boolean, val guestId: String) : ClientToHost()
    data class MicAudio(val data: ByteArray, val guestId: String) : ClientToHost()
    data class RequestQr(val guestId: String) : ClientToHost()
}

@Serializable
sealed class HostToClient {
    data class Joined(val guestId: String, val roomState: RoomState) : HostToClient()
    data class RoomStateUpdate(val roomState: RoomState) : HostToClient()
    data class SongAdded(val song: Song, val addedBy: String) : HostToClient()
    data class Error(val message: String) : HostToClient()
    data class AudioConfig(val sampleRate: Int, val channelConfig: Int) : HostToClient()
}
