package com.openkaraoke.ui.guest

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openkaraoke.model.RoomState
import com.openkaraoke.model.Song
import com.openkaraoke.ui.components.QrBadge
import com.openkaraoke.ui.components.SongSearchPanel
import com.openkaraoke.ui.components.SongThumbnail
import com.openkaraoke.ui.theme.OpenKaraokeTheme
import com.openkaraoke.ui.theme.StagePalette
import kotlin.math.roundToInt

/**
 * Guest phone screen with 3 tabs: Songs, Mic, Controls.
 * Wired to live RoomState and GuestClient actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuestPhoneScreen(
    roomState: RoomState = RoomState(roomId = "DEMO"),
    guestName: String = "Guest",
    hostAddress: String = "",
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    searchResults: List<Song> = emptyList(),
    isSearching: Boolean = false,
    searchError: String? = null,
    isMicOn: Boolean = false,
    micLevel: Float = 0f,
    micError: String? = null,
    onSearchSongs: (String) -> Unit = {},
    onAddSong: (Song) -> Unit = {},
    onToggleMic: () -> Unit = {},
    onPlayPause: () -> Unit = {},
    onSkip: () -> Unit = {},
    onVolumeChanged: (Float) -> Unit = {},
    onLeaveRoom: () -> Unit = {}
) {
    OpenKaraokeTheme {
        var selectedTab by remember { mutableIntStateOf(0) }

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
                                text = "Room ${roomState.roomId} • $guestName",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = roomState.currentSong?.let { "Playing: ${it.title}" }
                                    ?: "Connected to ${hostAddress.ifBlank { roomState.hostIp }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    actions = {
                        if (isMicOn) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = StagePalette.Emerald.copy(alpha = 0.2f),
                                border = BorderStroke(1.dp, StagePalette.Emerald),
                                modifier = Modifier.padding(end = 4.dp)
                            ) {
                                Text(
                                    text = "LIVE",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                    color = StagePalette.Emerald,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        IconButton(onClick = onLeaveRoom) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                                contentDescription = "Leave Room"
                            )
                        }
                    }
                )
            },
            bottomBar = {
                GuestBottomNavigation(
                    selectedTab = selectedTab,
                    isMicOn = isMicOn,
                    onTabSelected = { selectedTab = it }
                )
            }
        ) { padding ->
            when (selectedTab) {
                0 -> SongSearchPanel(
                    query = searchQuery,
                    onQueryChange = onSearchQueryChange,
                    results = searchResults,
                    isSearching = isSearching,
                    errorMessage = searchError,
                    hasYouTubeApiKey = roomState.hasYouTubeApiKey,
                    onSearch = onSearchSongs,
                    onAddSong = onAddSong,
                    modifier = Modifier
                        .padding(padding)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                )
                1 -> MicTab(
                    isMicOn = isMicOn,
                    level = micLevel,
                    micError = micError,
                    onToggleMic = onToggleMic,
                    modifier = Modifier.padding(padding)
                )
                2 -> ControlsTab(
                    roomState = roomState,
                    fallbackHostIp = hostAddress,
                    onPlayPause = onPlayPause,
                    onSkip = onSkip,
                    onVolumeChanged = onVolumeChanged,
                    modifier = Modifier.padding(padding)
                )
            }
        }
    }
}

@Composable
private fun MicTab(
    isMicOn: Boolean,
    level: Float,
    micError: String?,
    onToggleMic: () -> Unit,
    modifier: Modifier = Modifier
) {
    val animatedLevel by animateFloatAsState(
        targetValue = if (isMicOn) level.coerceIn(0f, 1f) else 0f,
        label = "micLevel"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // VU Level Meter Card
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Microphone Input",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (isMicOn) "${(animatedLevel * 100).roundToInt()}%" else "Muted",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isMicOn) StagePalette.Emerald else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(14.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedLevel)
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                when {
                                    !isMicOn -> Color.Transparent
                                    animatedLevel > 0.8f -> MaterialTheme.colorScheme.error
                                    animatedLevel > 0.5f -> StagePalette.Gold
                                    else -> StagePalette.Emerald
                                }
                            )
                    )
                }
            }
        }

        // Big Stage Mic Button
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(vertical = 24.dp)
        ) {
            val outerRingColor = if (isMicOn) {
                StagePalette.Emerald.copy(alpha = 0.22f + (animatedLevel * 0.28f))
            } else {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            }
            val buttonColor = if (isMicOn) StagePalette.Emerald else MaterialTheme.colorScheme.primary

            Box(
                modifier = Modifier
                    .size(188.dp)
                    .clip(CircleShape)
                    .background(outerRingColor),
                contentAlignment = Alignment.Center
            ) {
                IconButton(
                    onClick = onToggleMic,
                    modifier = Modifier
                        .size(136.dp)
                        .clip(CircleShape),
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = buttonColor,
                        contentColor = Color.White
                    )
                ) {
                    Icon(
                        imageVector = if (isMicOn) Icons.Default.Mic else Icons.Default.MicOff,
                        contentDescription = if (isMicOn) "Tap to mute mic" else "Tap to go live",
                        modifier = Modifier.size(56.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = if (isMicOn) "LIVE ON STAGE" else "MIC MUTED",
                style = MaterialTheme.typography.titleLarge,
                color = if (isMicOn) StagePalette.Emerald else MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (isMicOn) "Tap button to mute your microphone" else "Tap button to sing through the TV speakers",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            if (!micError.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = micError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "Echo protection active: your voice streams straight to the host TV/speaker without local phone playback.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}

@Composable
private fun ControlsTab(
    roomState: RoomState,
    fallbackHostIp: String,
    onPlayPause: () -> Unit,
    onSkip: () -> Unit,
    onVolumeChanged: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val hostIp = roomState.hostIp.ifBlank { fallbackHostIp.ifBlank { "0.0.0.0" } }
    val qrData = "http://$hostIp:${roomState.hostPort}/join"
    var showQr by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Now Playing Card
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                val song = roomState.currentSong
                if (song == null) {
                    Text(
                        text = "No song currently playing — add one in the Songs tab!",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(18.dp)
                    )
                } else {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SongThumbnail(
                            url = song.thumbnailUrl,
                            contentDescription = song.title,
                            modifier = Modifier.size(width = 80.dp, height = 58.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (roomState.isPlaying) "NOW PLAYING" else "PAUSED",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                color = if (roomState.isPlaying) MaterialTheme.colorScheme.primary else StagePalette.Gold
                            )
                            Text(
                                text = song.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!song.addedBy.isNullOrBlank()) {
                                Text(
                                    text = "Added by ${song.addedBy}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // Playback + Volume Controls
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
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
                                .weight(1f)
                                .height(50.dp)
                        ) {
                            Icon(
                                imageVector = if (roomState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (roomState.isPlaying) "Pause" else "Play"
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (roomState.isPlaying) "Pause" else "Play")
                        }
                        OutlinedButton(
                            onClick = onSkip,
                            enabled = roomState.currentSong != null || roomState.queue.isNotEmpty(),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp)
                        ) {
                            Icon(imageVector = Icons.Default.SkipNext, contentDescription = "Skip")
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Skip")
                        }
                    }
                }
            }
        }

        // Queue preview
        if (roomState.queue.isNotEmpty()) {
            item {
                Text(
                    text = "Up Next (${roomState.queue.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            items(roomState.queue, key = { "${it.position}_${it.song.videoId}" }) { item ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${item.position + 1}.",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.width(28.dp)
                        )
                        Text(
                            text = item.song.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (!item.song.addedBy.isNullOrBlank()) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = item.song.addedBy,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Share Room QR
        item {
            OutlinedButton(
                onClick = { showQr = !showQr },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Text(if (showQr) "Hide Room QR" else "Share Room QR")
            }

            if (showQr) {
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    QrBadge(
                        data = qrData,
                        sizeDp = 160.dp,
                        label = "$hostIp:${roomState.hostPort}"
                    )
                }
            }
        }
    }
}

@Composable
private fun GuestBottomNavigation(
    selectedTab: Int,
    isMicOn: Boolean,
    onTabSelected: (Int) -> Unit
) {
    NavigationBar(
        modifier = Modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 8.dp
    ) {
        NavigationBarItem(
            icon = { Icon(imageVector = Icons.Default.LibraryMusic, contentDescription = "Songs") },
            label = { Text(text = "Songs") },
            selected = selectedTab == 0,
            onClick = { onTabSelected(0) }
        )
        NavigationBarItem(
            icon = {
                Icon(
                    imageVector = if (isMicOn) Icons.Default.Mic else Icons.Default.MicOff,
                    contentDescription = "Mic",
                    tint = if (isMicOn) StagePalette.Emerald else LocalContentColor.current
                )
            },
            label = { Text(text = if (isMicOn) "Mic (Live)" else "Mic") },
            selected = selectedTab == 1,
            onClick = { onTabSelected(1) }
        )
        NavigationBarItem(
            icon = { Icon(imageVector = Icons.Default.SettingsRemote, contentDescription = "Controls") },
            label = { Text(text = "Controls") },
            selected = selectedTab == 2,
            onClick = { onTabSelected(2) }
        )
    }
}

@Composable
fun GuestPhoneScreenPreview() {
    GuestPhoneScreen(
        roomState = RoomState(
            roomId = "DEMO",
            hostIp = "192.168.1.50",
            currentSong = Song("dQw4w9WgXcQ", "Never Gonna Give You Up (Karaoke)", "Sing King", "", "Alice"),
            isPlaying = true
        ),
        guestName = "Alex",
        hostAddress = "192.168.1.50:8080"
    )
}
