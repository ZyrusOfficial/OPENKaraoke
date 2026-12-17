package com.openkaraoke.room

import com.openkaraoke.model.Guest
import com.openkaraoke.model.QueueItem
import com.openkaraoke.model.RoomState
import com.openkaraoke.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Thread-safe single source of truth for the host's karaoke room state.
 * Manages connected guests, song queue, current playback, volume, and QR visibility.
 */
class RoomManager(
    roomId: String = UUID.randomUUID().toString().take(6).uppercase(),
    hostName: String = "Host"
) {
    private val lock = Any()
    private val clientToGuestId = mutableMapOf<String, String>()

    private val _state = MutableStateFlow(
        RoomState(
            roomId = roomId,
            hostName = hostName
        )
    )
    val state: StateFlow<RoomState> = _state.asStateFlow()

    fun updateHostInfo(
        hostIp: String,
        hostPort: Int,
        hasYouTubeApiKey: Boolean,
        roomToken: String = _state.value.roomToken
    ): RoomState = synchronized(lock) {
        updateState {
            copy(
                hostIp = hostIp,
                hostPort = hostPort,
                hasYouTubeApiKey = hasYouTubeApiKey,
                roomToken = roomToken
            )
        }
    }

    fun joinGuest(clientId: String, guestId: String, guestName: String): RoomState = synchronized(lock) {
        val cleanName = guestName.trim().ifEmpty { "Guest" }
        val cleanId = guestId.trim().ifEmpty { UUID.randomUUID().toString() }
        clientToGuestId[clientId] = cleanId

        updateState {
            val existingIndex = guests.indexOfFirst { it.id == cleanId }
            val updatedGuests = if (existingIndex >= 0) {
                guests.toMutableList().apply {
                    this[existingIndex] = this[existingIndex].copy(name = cleanName)
                }
            } else {
                guests + Guest(id = cleanId, name = cleanName)
            }
            copy(guests = updatedGuests)
        }
    }

    /**
     * Re-binds a guest that reconnected on a new socket without disturbing its position.
     *
     * A reconnect must not look like "a new person joined": the queue is untouched, the
     * name is refreshed, and the mic state is reset (the old capture died with the socket).
     */
    fun reconnectGuest(clientId: String, guestId: String, guestName: String): RoomState = synchronized(lock) {
        clientToGuestId[clientId] = guestId
        updateState {
            val known = guests.any { it.id == guestId }
            val updated = if (!known) {
                guests + Guest(id = guestId, name = guestName.trim().ifEmpty { "Guest" })
            } else {
                guests.map {
                    if (it.id == guestId) {
                        it.copy(name = guestName.trim().ifEmpty { it.name }, isMicOn = false)
                    } else {
                        it
                    }
                }
            }
            copy(guests = updated)
        }
    }

    fun leaveGuest(guestId: String): RoomState = synchronized(lock) {
        clientToGuestId.entries.removeIf { it.value == guestId }
        updateState {
            copy(
                guests = guests.filterNot { it.id == guestId },
                // A guest who leaves must not leave a dangling master badge behind.
                masterGuestId = masterGuestId?.takeIf { it != guestId }
            )
        }
    }

    fun disconnectClient(clientId: String): RoomState? = synchronized(lock) {
        val guestId = clientToGuestId.remove(clientId) ?: return null
        updateState {
            copy(
                guests = guests.filterNot { it.id == guestId },
                masterGuestId = masterGuestId?.takeIf { it != guestId }
            )
        }
    }

    fun addSong(
        song: Song,
        addedByName: String? = null,
        addedById: String? = null,
    ): RoomState = synchronized(lock) {
        val resolvedSong = if (!addedByName.isNullOrBlank() || addedById != null) {
            song.withAddedBy(addedByName ?: song.addedBy ?: "Guest", addedById)
        } else {
            song
        }
        updateState {
            when {
                currentSong == null -> copy(
                    currentSong = resolvedSong,
                    isPlaying = true
                )
                queue.size >= MAX_QUEUE -> this // Full: callers surface the reason; the queue does not grow.
                else -> copy(
                    queue = queue + QueueItem(song = resolvedSong, position = queue.size)
                )
            }
        }
    }

    /**
     * Swaps the currently playing song for [song] (a fallback backing track or a
     * copied alternative), keeping playback running from the start.
     */
    fun replaceCurrentSong(song: Song): RoomState = synchronized(lock) {
        updateState {
            copy(
                currentSong = song,
                playbackFailed = false,
                isPlaying = true,
                currentPositionMs = 0
            )
        }
    }

    /**
     * Marks the current song as unplayable. Playback is stopped so the TV shows a
     * static message instead of a frozen/black player, and the host is told to skip.
     */
    fun markCurrentSongFailed(): RoomState = synchronized(lock) {
        updateState {
            if (currentSong == null) this else copy(playbackFailed = true, isPlaying = false)
        }
    }

    fun guestNameFor(guestId: String): String? = synchronized(lock) {
        _state.value.guests.firstOrNull { it.id == guestId }?.name
    }

    /**
     * True when [guestId] is the guest who queued the current song.
     *
     * This used to be `guestNameFor(id) == currentSong.addedBy`, which is wrong the moment
     * two people in the room are called Alex: either of them could then ask the host to
     * skip the other's song. Authority is compared on ids only.
     */
    fun isCurrentSongRequester(guestId: String): Boolean = synchronized(lock) {
        val song = _state.value.currentSong ?: return false
        val requesterId = song.requesterId
        if (requesterId != null) {
            requesterId == guestId
        } else {
            // Older songs (or songs added by the host) carry only a name. Fall back to a
            // single unambiguous match, and refuse when two guests share it.
            val name = song.addedBy ?: return false
            val matches = _state.value.guests.filter { it.name == name }
            matches.size == 1 && matches.first().id == guestId
        }
    }

    fun removeSong(position: Int): RoomState = synchronized(lock) {
        updateState {
            val remaining = queue.filterNot { it.position == position }
                .mapIndexed { idx, item -> item.copy(position = idx) }
            copy(queue = remaining)
        }
    }

    fun moveSong(fromPosition: Int, toPosition: Int): RoomState = synchronized(lock) {
        updateState {
            if (fromPosition !in queue.indices || toPosition !in queue.indices || fromPosition == toPosition) {
                return@updateState this
            }
            val mutable = queue.toMutableList()
            val item = mutable.removeAt(fromPosition)
            mutable.add(toPosition, item)
            val reindexed = mutable.mapIndexed { idx, q -> q.copy(position = idx) }
            copy(queue = reindexed)
        }
    }

    fun moveSongUp(position: Int): RoomState = moveSong(position, (position - 1).coerceAtLeast(0))

    fun togglePlayPause(): RoomState = synchronized(lock) {
        updateState {
            if (currentSong == null && queue.isNotEmpty()) {
                val next = queue.first().song
                val rest = queue.drop(1).mapIndexed { idx, item -> item.copy(position = idx) }
                copy(currentSong = next, queue = rest, isPlaying = true)
            } else if (currentSong != null) {
                copy(isPlaying = !isPlaying)
            } else {
                this
            }
        }
    }

    fun setPlaying(playing: Boolean): RoomState = synchronized(lock) {
        updateState {
            if (currentSong == null) copy(isPlaying = false) else copy(isPlaying = playing)
        }
    }

    /**
     * Promotes the next queued song.
     *
     * @param reason [RoomState.ADVANCE_SKIPPED] or [RoomState.ADVANCE_SONG_ENDED], so the
     *   UI and the logs can tell a human skip from a video that simply finished.
     */
    fun skipOrNext(reason: String = RoomState.ADVANCE_SKIPPED): RoomState = synchronized(lock) {
        updateState {
            val next = queue.firstOrNull()?.song
            val rest = if (queue.isNotEmpty()) {
                queue.drop(1).mapIndexed { idx, item -> item.copy(position = idx) }
            } else {
                emptyList()
            }
            copy(
                currentSong = next,
                queue = rest,
                isPlaying = next != null,
                playbackFailed = false,
                currentPositionMs = 0,
                lastAdvance = if (next == null) null else reason
            )
        }
    }

    fun setVolume(level: Float): RoomState = synchronized(lock) {
        val clamped = level.coerceIn(0f, 1f)
        updateState { copy(volume = clamped) }
    }

    fun setMicState(guestId: String, isOn: Boolean): RoomState = synchronized(lock) {
        updateState {
            // A guest cannot go live while the host has muted the room.
            val requested = isOn && !guestMicMuted
            val updatedGuests = guests.map { guest ->
                if (guest.id == guestId) guest.copy(isMicOn = requested) else guest
            }
            copy(guests = updatedGuests)
        }
    }

    fun setQrVisible(visible: Boolean): RoomState = synchronized(lock) {
        updateState { copy(qrVisible = visible) }
    }

    fun setShowStatus(visible: Boolean): RoomState = synchronized(lock) {
        updateState { copy(showStatus = visible) }
    }

    fun toggleShowStatus(): RoomState = synchronized(lock) {
        updateState { copy(showStatus = !showStatus) }
    }

    /**
     * Room-wide mute of guest microphones at the host output. Each guest keeps its own
     * toggle; this is the panic button when the room starts feeding back.
     */
    fun setGuestMicMuted(muted: Boolean): RoomState = synchronized(lock) {
        updateState {
            copy(
                guestMicMuted = muted,
                guests = if (muted) guests.map { it.copy(isMicOn = false) } else guests
            )
        }
    }

    fun toggleGuestMicMuted(): RoomState = synchronized(lock) {
        val muted = !_state.value.guestMicMuted
        updateState {
            copy(
                guestMicMuted = muted,
                guests = if (muted) guests.map { it.copy(isMicOn = false) } else guests
            )
        }
    }

    /**
     * Hands master control to [guestId] (null to clear).
     *
     * Master control is a *guest-side* convenience only: it lets the person holding the
     * PIN press play/skip from their own phone instead of reaching for the host. The host
     * keeps its own controls unconditionally, and every authority check on the wire still
     * goes through MasterControl.isHolder bound to the socket — this field exists so
     * the UI can show who has it.
     */
    fun setMasterGuest(guestId: String?): RoomState = synchronized(lock) {
        updateState {
            // Resolved against the live guest list: a stale id must never leave a badge
            // pointing at somebody who already left.
            copy(masterGuestId = guestId?.takeIf { id -> guests.any { guest -> guest.id == id } })
        }
    }

    fun toggleQrVisible(): RoomState = synchronized(lock) {
        updateState { copy(qrVisible = !qrVisible) }
    }

    fun reset(): RoomState = synchronized(lock) {
        clientToGuestId.clear()
        val current = _state.value
        val fresh = RoomState(
            roomId = UUID.randomUUID().toString().take(6).uppercase(),
            hostName = current.hostName,
            hostIp = current.hostIp,
            hostPort = current.hostPort,
            hasYouTubeApiKey = current.hasYouTubeApiKey,
            roomToken = current.roomToken,
            masterGuestId = null
        )
        _state.value = fresh
        fresh
    }

    /**
     * Post a guest's message to the stage. Blank input is ignored (the state
     * must not churn); text is trimmed and capped so a paste bomb cannot own
     * the banner. Returns the current state either way.
     */
    fun showStageMessage(text: String): RoomState = synchronized(lock) {
        val clean = text.trim().take(STAGE_MESSAGE_MAX_CHARS)
        if (clean.isEmpty()) return@synchronized _state.value
        // Strictly monotonic: two sends in the same millisecond would otherwise
        // share an atMs, and the first message's delayed clear would blank the
        // second (the test suite caught exactly that).
        val atMs = maxOf(System.currentTimeMillis(), _state.value.stageMessageAtMs + 1)
        updateState { copy(stageMessage = clean, stageMessageAtMs = atMs) }
    }

    /**
     * Clear the message posted at [atMs]. A newer message (different [atMs])
     * survives - the delayed clear of the previous one must not blank it.
     */
    fun clearStageMessage(atMs: Long): RoomState = synchronized(lock) {
        if (_state.value.stageMessageAtMs != atMs) return@synchronized _state.value
        updateState { copy(stageMessage = "", stageMessageAtMs = 0L) }
    }

    private inline fun updateState(transform: RoomState.() -> RoomState): RoomState {
        val updated = _state.value.transform().copy(updatedAt = System.currentTimeMillis())
        _state.value = updated
        return updated
    }

    companion object {
        /** Cap for a guest's stage message: one banner, not a wall of text. */
        const val STAGE_MESSAGE_MAX_CHARS = 140

        /**
         * Queue cap. A karaoke queue that grows without bound becomes a to-do list nobody
         * can find the end of, and every entry is a video the host must eventually serve.
         * The first song (currentSong) is never capped — an empty room must always accept
         * one — only the waiting queue is.
         */
        const val MAX_QUEUE = 100
    }
}
