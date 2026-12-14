package com.openkaraoke.ui.host

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.openkaraoke.model.Guest
import com.openkaraoke.model.QueueItem
import com.openkaraoke.model.RoomState
import com.openkaraoke.model.Song
import com.openkaraoke.ui.components.QrBadge
import com.openkaraoke.ui.components.SongSearchPanel
import com.openkaraoke.ui.components.SongThumbnail
import com.openkaraoke.ui.theme.OpenKaraokeTheme
import com.openkaraoke.ui.theme.StagePalette
import com.openkaraoke.ui.tv.TvScreen
import kotlin.math.roundToInt

/**
 * Host phone screen — remote control + queue/guest management + optional in-app TV preview.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostPhoneScreen(
    roomState: RoomState = RoomState(roomId = "DEMO"),
    hasExternalTv: Boolean = false,
    tvOutputModeLabel: String = "",
    forceMirroredStage: Boolean = false,
    squashForMirror: Boolean = false,
    onToggleSquashForMirror: () -> Unit = {},
    onToggleStatus: () -> Unit = {},
    onToggleGuestMics: () -> Unit = {},
    /** Name of a guest who asked the host to move on, if any. */
    pendingNextRequester: String? = null,
    onClearNextRequest: () -> Unit = {},
    displayDiagnostics: String = "",
    videoError: String? = null,
    autoAdvancePaused: Boolean = false,
    onResumePlayback: () -> Unit = {},
    onToggleOutputMode: () -> Unit = {},
    onShowStage: () -> Unit = {},
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    searchResults: List<Song> = emptyList(),
    isSearching: Boolean = false,
    searchError: String? = null,
    onSearchSongs: (String) -> Unit = {},
    onAddSong: (Song) -> Unit = {},
    onToggleQr: () -> Unit = {},
    onPlayPause: () -> Unit = {},
    onSkip: () -> Unit = {},
    onVolumeChanged: (Float) -> Unit = {},
    onRemoveSong: (Int) -> Unit = {},
    onMoveSongUp: (Int) -> Unit = {},
    onVideoEnded: () -> Unit = {},
    onLeaveRoom: () -> Unit = {}
) {
    val hostIp = roomState.hostIp.ifBlank { "0.0.0.0" }
    // The token in the query string is what makes a second host on the same Wi-Fi
    // unambiguous: a guest scanning this code lands in *this* room or is told why not.
    val qrData = "http://$hostIp:${roomState.hostPort}/join" +
        if (roomState.roomToken.isNotBlank()) "?room=${roomState.roomToken}" else ""
    var showAddSongSheet by remember { mutableStateOf(false) }
    var showTvPreview by remember { mutableStateOf(false) }

    OpenKaraokeTheme {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    title = {
                        Column {
                            Text(
                                text = "Host Stage • ${roomState.roomId}",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "$hostIp:${roomState.hostPort} • ${roomState.guestCount} ${if (roomState.guestCount == 1) "guest" else "guests"}",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = { showTvPreview = true }) {
                            Icon(
                                imageVector = Icons.Default.Tv,
                                contentDescription = "Preview TV Stage",
                                tint = if (hasExternalTv) StagePalette.Emerald else StagePalette.Gold
                            )
                        }
                        IconButton(onClick = onToggleQr) {
                            Icon(
                                imageVector = if (roomState.qrVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (roomState.qrVisible) "Hide QR" else "Show QR"
                            )
                        }
                        IconButton(onClick = onLeaveRoom) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                                contentDescription = "End Room"
                            )
                        }
                    }
                )
            },
            bottomBar = {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = "Volume",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Slider(
                                value = roomState.volume,
                                onValueChange = onVolumeChanged,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp)
                            )
                            Text(
                                text = "${(roomState.volume * 100).roundToInt()}%",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(44.dp)
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Button(
                                onClick = onPlayPause,
                                enabled = roomState.currentSong != null || roomState.queue.isNotEmpty(),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1.3f)
                                    .height(52.dp)
                            ) {
                                Icon(
                                    imageVector = if (roomState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (roomState.isPlaying) "Pause" else "Play"
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (roomState.isPlaying) "Pause" else "Play",
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            OutlinedButton(
                                onClick = onSkip,
                                enabled = roomState.currentSong != null || roomState.queue.isNotEmpty(),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp)
                            ) {
                                Icon(imageVector = Icons.Default.SkipNext, contentDescription = "Skip")
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Skip")
                            }
                        }
                    }
                }
            }
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tv,
                                contentDescription = null,
                                tint = if (hasExternalTv && !forceMirroredStage) StagePalette.Emerald else StagePalette.Gold
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = tvOutputModeLabel.ifBlank { "TV output" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onToggleOutputMode) {
                                Text(if (forceMirroredStage || !hasExternalTv) "Use TV" else "Use phone")
                            }
                        }
                        if (displayDiagnostics.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 8.dp)
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(MaterialTheme.colorScheme.outline)
                            )
                            Text(
                                text = displayDiagnostics,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(
                                    start = 14.dp, end = 14.dp, top = 8.dp, bottom = 12.dp
                                )
                            )
                        }
                    }
                }

                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.SwapHoriz,
                                    contentDescription = null,
                                    tint = if (squashForMirror) StagePalette.Emerald else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Stretch fix for this TV",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        text = if (squashForMirror) {
                                            "On — the picture is pre-squashed to this screen so the TV restores 16:9"
                                        } else {
                                            "Off — turn on if the TV picture looks too wide or stretched"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(checked = squashForMirror, onCheckedChange = { onToggleSquashForMirror() })
                            }
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 10.dp),
                                color = MaterialTheme.colorScheme.outline
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Subtitles,
                                    contentDescription = null,
                                    tint = if (roomState.showStatus) StagePalette.Emerald else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Now-playing bar on TV",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        text = "Off keeps the video full screen; the QR badge is unaffected",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(checked = roomState.showStatus, onCheckedChange = { onToggleStatus() })
                            }
                        }
                    }
                }

                if (!hasExternalTv) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, StagePalette.Gold.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Tv,
                                        contentDescription = null,
                                        tint = StagePalette.Gold
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "The stage is drawn on this phone and mirrored to the TV — landscape keeps it 16:9.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = StagePalette.Gold,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = onShowStage,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Tv,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Send stage to TV")
                                    }
                                    OutlinedButton(
                                        onClick = { showTvPreview = true },
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Text("Preview")
                                    }
                                }
                            }
                        }
                    }
                }

                // QR invite card mirrors the host's choice exactly: if the host hides
                // the QR it disappears here too (no guest-count override), so the TV
                // badge and this card never disagree.
                if (roomState.qrVisible) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                QrBadge(
                                    data = qrData,
                                    sizeDp = 108.dp
                                )
                                Spacer(modifier = Modifier.width(16.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (roomState.guestCount == 0) "Waiting for Guests…" else "Invite Friends",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Scan QR or enter $hostIp:${roomState.hostPort}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // Room-wide microphone control: the panic button when a room starts to
                // feed back, and the fair way to hand out turns.
                if (roomState.guests.isNotEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (roomState.guestMicMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                    contentDescription = null,
                                    tint = if (roomState.guestMicMuted) MaterialTheme.colorScheme.error else StagePalette.Emerald
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Guest microphones",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        text = if (roomState.guestMicMuted) {
                                            "Muted at the speaker — nothing from singers is playing"
                                        } else {
                                            "${roomState.guests.count { it.isMicOn }} of ${roomState.guestCount} live"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = !roomState.guestMicMuted,
                                    onCheckedChange = { onToggleGuestMics() }
                                )
                            }
                        }
                    }
                }

                if (pendingNextRequester != null) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = StagePalette.Gold.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, StagePalette.Gold.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text(
                                    text = "$pendingNextRequester asked for the next song",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = StagePalette.Gold
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            onSkip()
                                            onClearNextRequest()
                                        },
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Icon(Icons.Default.SkipNext, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Move on")
                                    }
                                    OutlinedButton(
                                        onClick = onClearNextRequest,
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Text("Let it finish")
                                    }
                                }
                            }
                        }
                    }
                }

                // Connected Guests strip
                if (roomState.guests.isNotEmpty()) {
                    item {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(roomState.guests, key = { it.id }) { guest ->
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (guest.isMicOn) StagePalette.Emerald.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant,
                                    border = BorderStroke(
                                        1.dp,
                                        if (guest.isMicOn) StagePalette.Emerald else MaterialTheme.colorScheme.outline
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (guest.isMicOn) {
                                            Icon(
                                                imageVector = Icons.Default.Mic,
                                                contentDescription = "Mic On",
                                                tint = StagePalette.Emerald,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                        }
                                        Text(
                                            text = guest.name,
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Now Playing Card
                item {
                    NowPlayingCard(
                        song = roomState.currentSong,
                        isPlaying = roomState.isPlaying,
                        videoError = videoError,
                        playbackFailed = roomState.playbackFailed
                    )
                }

                if (autoAdvancePaused) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text(
                                    text = "Playback keeps failing",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Several songs in a row could not play, so the queue has " +
                                        "been held instead of being skipped through. Check this " +
                                        "device's internet connection.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = onResumePlayback,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Resume")
                                    }
                                    OutlinedButton(
                                        onClick = onSkip,
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Text("Skip song")
                                    }
                                }
                            }
                        }
                    }
                }

                // Queue Header + Add Song CTA
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Up Next (${roomState.queue.size})",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        FilledTonalButton(
                            onClick = { showAddSongSheet = true },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Add Song")
                        }
                    }
                }

                if (roomState.queue.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Queue is empty. Tap \"Add Song\" or let guests pick songs from their phones!",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(20.dp)
                            )
                        }
                    }
                } else {
                    items(items = roomState.queue, key = { "${it.position}_${it.song.videoId}" }) { item ->
                        QueueItemRow(
                            item = item,
                            onRemove = { onRemoveSong(item.position) },
                            onMoveUp = { onMoveSongUp(item.position) }
                        )
                    }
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
                    .padding(12.dp),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Add Song to Queue",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        IconButton(onClick = { showAddSongSheet = false }) {
                            Icon(Icons.Default.Close, contentDescription = "Close")
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    SongSearchPanel(
                        query = searchQuery,
                        onQueryChange = onSearchQueryChange,
                        results = searchResults,
                        isSearching = isSearching,
                        errorMessage = searchError,
                        hasYouTubeApiKey = roomState.hasYouTubeApiKey,
                        onSearch = onSearchSongs,
                        onAddSong = onAddSong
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
                    onVideoEnded = onVideoEnded
                )
                IconButton(
                    onClick = { showTvPreview = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp)
                        .clip(CircleShape)
                        .background(Color(0x99000000))
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close TV Preview",
                        tint = Color.White
                    )
                }
            }
        }
    }
}

@Composable
private fun NowPlayingCard(
    song: Song?,
    isPlaying: Boolean,
    videoError: String? = null,
    playbackFailed: Boolean = false
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (song != null) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        if (song == null) {
            Row(
                modifier = Modifier.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column {
                    Text(
                        text = "Nothing Playing Yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Add a song to start the karaoke stage",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SongThumbnail(
                    url = song.thumbnailUrl,
                    contentDescription = song.title,
                    modifier = Modifier.size(width = 88.dp, height = 64.dp)
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isPlaying) "NOW PLAYING" else "PAUSED",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = if (isPlaying) MaterialTheme.colorScheme.primary else StagePalette.Gold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (videoError != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (playbackFailed)
                            "No playable version of this song — skip to the next one."
                        else
                            "Playback problem: $videoError — trying a fallback…",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val meta = buildString {
                        append(song.channel)
                        if (!song.addedBy.isNullOrBlank()) {
                            append(" • Added by ${song.addedBy}")
                        }
                    }
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueItemRow(
    item: QueueItem,
    onRemove: () -> Unit,
    onMoveUp: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "${item.position + 1}",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.song.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!item.song.addedBy.isNullOrBlank()) {
                    Text(
                        text = "Added by ${item.song.addedBy}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
            IconButton(onClick = onMoveUp, enabled = item.position > 0) {
                Icon(
                    imageVector = Icons.Default.ArrowUpward,
                    contentDescription = "Move up"
                )
            }
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Remove",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
fun HostPhoneScreenPreview() {
    HostPhoneScreen(
        roomState = RoomState(
            roomId = "DEMO",
            hostIp = "192.168.1.50",
            guests = listOf(Guest(id = "g1", name = "Alice", isMicOn = true)),
            queue = listOf(
                QueueItem(Song("j5-yKhDd64s", "Bohemian Rhapsody (Karaoke)", "QueenOfficial", "", "Bob"), 0),
                QueueItem(Song("kffacxfA7G4", "Shape of You (Karaoke)", "Sing King", "", "Alice"), 1)
            ),
            currentSong = Song("dQw4w9WgXcQ", "Never Gonna Give You Up (Karaoke)", "RickAstleyVEVO", "", "Alice"),
            isPlaying = true
        )
    )
}
