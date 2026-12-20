package com.openkaraoke.ui.host

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.openkaraoke.model.RoomState
import com.openkaraoke.model.Song
import com.openkaraoke.synth.LyricsTimeline
import com.openkaraoke.ui.components.EmptyState
import com.openkaraoke.ui.components.Hairline
import com.openkaraoke.ui.components.SectionLabel
import com.openkaraoke.ui.components.SongSearchPanel
import com.openkaraoke.ui.components.StatusPill
import com.openkaraoke.ui.components.Tone
import com.openkaraoke.ui.theme.OpenKaraokeTheme
import com.openkaraoke.ui.theme.Space
import com.openkaraoke.ui.theme.StagePalette
import com.openkaraoke.ui.tv.TvScreen
import kotlin.math.roundToInt

/**
 * Host console, redesigned.
 *
 * Information order matches what the host actually does, in this order:
 *
 *  1. **what is playing** (the one thing always read from across the room),
 *  2. **transport** (pinned at the bottom, thumb-reachable, 56 dp),
 *  3. **who is here** and the invite code,
 *  4. **the queue** — the only long, scrolling part,
 *  5. **settings**, folded away: TV output, stretch fix, status bar, microphones,
 *     display diagnostics.
 *
 * The old screen put four bordered cards of setup toggles above the song, so the host had
 * to scroll past diagnostics to see what was playing. That is the specific mistake this
 * rewrite undoes: chrome last, music first.
 */
@Composable
fun HostPhoneScreen(
    roomState: RoomState = RoomState(roomId = "DEMO"),
    /**
     * True when any phone in the room can still run a YouTube search — the room's
     * shared quota inventory, not just this phone's keys. A keyless host with a
     * keyed member must still see the YouTube section.
     */
    youtubeQuotaAvailable: Boolean = false,
    hasExternalTv: Boolean = false,
    tvOutputModeLabel: String = "",
    forceMirroredStage: Boolean = false,
    squashForMirror: Boolean = false,
    onToggleSquashForMirror: () -> Unit = {},
    onToggleStatus: () -> Unit = {},
    onToggleGuestMics: () -> Unit = {},
    pendingNextRequester: String? = null,
    onClearNextRequest: () -> Unit = {},
    displayDiagnostics: String = "",
    videoError: String? = null,
    autoAdvancePaused: Boolean = false,
    onResumePlayback: () -> Unit = {},
    onToggleOutputMode: () -> Unit = {},
    onShowStage: () -> Unit = {},
    hasPin: Boolean = false,
    onOpenPinSettings: () -> Unit = {},
    onRevokeMaster: () -> Unit = {},
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    searchResults: List<Song> = emptyList(),
    isSearching: Boolean = false,
    searchError: String? = null,
    onSearchSongs: (String) -> Unit = {},
    /** The explicit "Search on YouTube instead" backup for a search already run. */
    onSearchYouTube: (String) -> Unit = {},
    onAddSong: (Song) -> Unit = {},
    /** Songs currently queued; shown so a full queue is visible before tapping Add. */
    queueCount: Int = -1,
    /** Host-side member removal (opens the shared confirm dialog). */
    onRemoveGuest: (guestId: String, name: String) -> Unit = { _, _ -> },
    onToggleQr: () -> Unit = {},
    onPlayPause: () -> Unit = {},
    onSkip: () -> Unit = {},
    onVolumeChanged: (Float) -> Unit = {},
    onRemoveSong: (Int) -> Unit = {},
    onMoveSongUp: (Int) -> Unit = {},
    onVideoEnded: () -> Unit = {},
    onLeaveRoom: () -> Unit = {},
    /** Lyrics for the TV preview dialog — same stage, same wipe, as the real TV. */
    lyrics: LyricsTimeline? = null,
    lyricsPositionMs: Long = 0L,
) {
    val hostIp = roomState.hostIp.ifBlank { "0.0.0.0" }
    val hostAddress = "$hostIp:${roomState.hostPort}"
    // The token in the query string is what makes a second host on the same Wi-Fi
    // unambiguous: a guest scanning this code lands in *this* room or is told why not.
    val qrData = "http://$hostAddress/join" +
        if (roomState.roomToken.isNotBlank()) "?room=${roomState.roomToken}" else ""

    var showAddSongSheet by remember { mutableStateOf(false) }
    var showTvPreview by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showEndConfirm by remember { mutableStateOf(false) }

    OpenKaraokeTheme {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                HostConsoleBar(
                    roomState = roomState,
                    hostAddress = hostAddress,
                    onToggleQr = onToggleQr,
                    onOpenSettings = { showSettings = true },
                    onEndRoom = { showEndConfirm = true }
                )
            },
            bottomBar = {
                TransportBar(
                    roomState = roomState,
                    onPlayPause = onPlayPause,
                    onSkip = onSkip,
                    onVolumeChanged = onVolumeChanged
                )
            }
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(horizontal = Space.lg, vertical = Space.md),
                verticalArrangement = Arrangement.spacedBy(Space.md)
            ) {
                if (autoAdvancePaused) {
                    item(key = "paused") {
                        PlaybackHeldCard(onResume = onResumePlayback, onSkip = onSkip)
                    }
                }

                if (pendingNextRequester != null) {
                    item(key = "next-request") {
                        NextRequestCard(
                            requester = pendingNextRequester,
                            onMoveOn = { onSkip(); onClearNextRequest() },
                            onWait = onClearNextRequest
                        )
                    }
                }

                item(key = "now") {
                    NowPlayingPanel(
                        song = roomState.currentSong,
                        isPlaying = roomState.isPlaying,
                        videoError = videoError,
                        playbackFailed = roomState.playbackFailed
                    )
                }

                item(key = "people-label") {
                    SectionLabel(
                        text = if (roomState.guestCount == 0) "Nobody here yet" else
                            "${roomState.guestCount} ${if (roomState.guestCount == 1) "guest" else "guests"}",
                        trailing = if (roomState.masterGuestName != null) {
                            {
                                StatusPill(text = "${roomState.masterGuestName} has control", tone = Tone.Good)
                            }
                        } else null
                    )
                }

                item(key = "people") {
                    GuestStrip(
                        roomState = roomState,
                        onOpenPin = onOpenPinSettings,
                        hasPin = hasPin,
                        onRemoveGuest = onRemoveGuest
                    )
                }

                if (roomState.qrVisible) {
                    item(key = "invite") {
                        InvitePanel(
                            qrData = qrData,
                            hostAddress = hostAddress,
                            guestCount = roomState.guestCount,
                            onHideQr = onToggleQr
                        )
                    }
                }

                item(key = "queue-header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SectionLabel(text = "Up next · ${roomState.queue.size}")
                        OutlinedButton(
                            onClick = { showAddSongSheet = true },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.heightIn(min = 44.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(Space.xs))
                            Text("Add song", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                if (roomState.queue.isEmpty()) {
                    item(key = "queue-empty") {
                        EmptyState(
                            title = "The queue is empty",
                            body = "Add a song yourself, or let guests pick from their phones — " +
                                "they show up here in a few seconds.",
                            actionLabel = "Add a song",
                            onAction = { showAddSongSheet = true }
                        )
                    }
                } else {
                    items(items = roomState.queue, key = { "${it.position}_${it.song.videoId}" }) { item ->
                        QueueRow(
                            item = item,
                            isFirst = item.position == 0,
                            onRemove = { onRemoveSong(item.position) },
                            onMoveUp = { onMoveSongUp(item.position) }
                        )
                    }
                }

                if (showSettings) {
                    item(key = "settings") {
                        RoomSettingsPanel(
                            roomState = roomState,
                            hasExternalTv = hasExternalTv,
                            tvOutputModeLabel = tvOutputModeLabel,
                            forceMirroredStage = forceMirroredStage,
                            squashForMirror = squashForMirror,
                            onToggleSquashForMirror = onToggleSquashForMirror,
                            onToggleStatus = onToggleStatus,
                            onToggleGuestMics = onToggleGuestMics,
                            onToggleOutputMode = onToggleOutputMode,
                            onShowStage = onShowStage,
                            onPreviewTv = { showTvPreview = true },
                            hasPin = hasPin,
                            onOpenPinSettings = onOpenPinSettings,
                            onRevokeMaster = onRevokeMaster,
                            displayDiagnostics = displayDiagnostics
                        )
                    }
                }

                item(key = "footer") {
                    Spacer(Modifier.height(Space.sm))
                    Text(
                        text = "Room ${roomState.roomId} · ${if (hasExternalTv && !forceMirroredStage) "TV display" else "mirrored stage"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showAddSongSheet) {
        Dialog(
            onDismissRequest = { showAddSongSheet = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(Space.sm),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.background
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(Space.lg),
                    verticalArrangement = Arrangement.spacedBy(Space.md)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Add a song",
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "It starts playing if nothing is on.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { showAddSongSheet = false }) {
                            Icon(Icons.Default.Close, contentDescription = "Close")
                        }
                    }
                    SongSearchPanel(
                        query = searchQuery,
                        onQueryChange = onSearchQueryChange,
                        results = searchResults,
                        isSearching = isSearching,
                        errorMessage = searchError,
                        hasYouTubeApiKey = roomState.hasYouTubeApiKey || youtubeQuotaAvailable,
                        onSearch = onSearchSongs,
                        onSearchYouTube = onSearchYouTube,
                        onAddSong = onAddSong,
                        queueCount = queueCount
                    )
                }
            }
        }
    }

    if (showTvPreview) {
        Dialog(
            onDismissRequest = { showTvPreview = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                TvScreen(
                    roomState = roomState,
                    showQr = roomState.qrVisible,
                    enablePlayer = !hasExternalTv,
                    onVideoEnded = onVideoEnded,
                    lyrics = lyrics,
                    lyricsPositionMs = lyricsPositionMs
                )
                IconButton(
                    onClick = { showTvPreview = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(Space.md)
                        .background(Color(0x99000000), CircleShape)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close TV preview", tint = Color.White)
                }
            }
        }
    }

    if (showEndConfirm) {
        EndRoomDialog(
            guestCount = roomState.guestCount,
            onDismiss = { showEndConfirm = false },
            onConfirm = {
                showEndConfirm = false
                onLeaveRoom()
            }
        )
    }
}

@Composable
private fun HostConsoleBar(
    roomState: RoomState,
    hostAddress: String,
    onToggleQr: () -> Unit,
    onOpenSettings: () -> Unit,
    onEndRoom: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = Space.lg, end = Space.sm, top = Space.md, bottom = Space.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Hosting",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = hostAddress,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onToggleQr) {
                    Icon(
                        imageVector = Icons.Default.Tv,
                        contentDescription = if (roomState.qrVisible) "Hide the join QR" else "Show the join QR",
                        tint = if (roomState.qrVisible) StagePalette.Emerald
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Settings", style = MaterialTheme.typography.labelLarge)
                }
                IconButton(onClick = onEndRoom) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                        contentDescription = "End the room",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
            Hairline()
        }
    }
}

@Composable
private fun TransportBar(
    roomState: RoomState,
    onPlayPause: () -> Unit,
    onSkip: () -> Unit,
    onVolumeChanged: (Float) -> Unit,
) {
    val hasSomething = roomState.currentSong != null || roomState.queue.isNotEmpty()
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            Hairline()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.lg, vertical = Space.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = "Room volume",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
                Slider(
                    value = roomState.volume,
                    onValueChange = onVolumeChanged,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = Space.sm)
                        .semantics { contentDescription = "Volume ${(roomState.volume * 100).roundToInt()} percent" }
                )
                Text(
                    text = "${(roomState.volume * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(40.dp)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = Space.lg, end = Space.lg, bottom = Space.md),
                horizontalArrangement = Arrangement.spacedBy(Space.md)
            ) {
                Button(
                    onClick = onPlayPause,
                    enabled = hasSomething,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1.4f)
                        .height(56.dp)
                ) {
                    Icon(
                        imageVector = if (roomState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(Space.sm))
                    Text(
                        text = if (roomState.isPlaying) "Pause" else "Play",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                OutlinedButton(
                    onClick = onSkip,
                    enabled = hasSomething,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(56.dp)
                ) {
                    Icon(Icons.Default.SkipNext, contentDescription = null, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(Space.xs))
                    Text("Skip", style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}
