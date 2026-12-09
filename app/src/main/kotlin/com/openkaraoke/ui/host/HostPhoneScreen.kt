package com.openkaraoke.ui.host

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.openkaraoke.model.*
import com.openkaraoke.network.HostServer
import com.openkaraoke.ui.components.QrBadge
import com.openkaraoke.ui.theme.OpenKaraokeTheme

/**
 * Host phone screen - remote control mode (shown after first guest joins).
 * Portrait layout with large thumb-reachable controls at the bottom.
 */
@Composable
fun HostPhoneScreen(
    roomState: RoomState = RoomState(roomId = "demo"),
    isQrVisible: Boolean = true,
    onToggleQr: () -> Unit = {},
    onPlayPause: () -> Unit = {},
    onSkip: () -> Unit = {},
    onVolumeChanged: (Float) -> Unit = {},
    onRemoveSong: (Int) -> Unit = {},
    onMoveSongUp: (Int) -> Unit = {}
) {
    val context = LocalContext.current
    val ipAddress by remember { mutableStateOf(HostServer.getHostIpAddress(context) ?: "0.0.0.0") }
    val qrData = "http://$ipAddress:8080/join"

    OpenKaraokeTheme {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    title = { Text(text = "OPENKaraoke") },
                    actions = {
                        IconButton(onClick = onToggleQr) {
                            Icon(
                                imageVector = if (isQrVisible) Icons.Default.Hidden else Icons.Default.Visible,
                                contentDescription = if (isQrVisible) "Hide QR" else "Show QR"
                            )
                        }
                    }
                )
            },
            bottomBar = {
                // Large thumb-reachable main controls at the bottom
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onPlayPause,
                        modifier = Modifier.weight(1f).height(56.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Pause,
                            contentDescription = "Pause"
                        )
                    }
                    Button(
                        onClick = onSkip,
                        modifier = Modifier.weight(1f).height(56.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = "Skip"
                        )
                    }
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                // QR section
                if (isQrVisible || roomState.guestCount == 0) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        QrBadge(
                            data = qrData,
                            sizeDp = 120.dp
                        )
                        Text(
                            text = if (roomState.guestCount == 0) "Waiting for guests…" else "Scan to join",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }

                // Volume slider
                Text(
                    text = "Volume",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = 0.7f,
                    onValueChange = onVolumeChanged,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(16.dp))

                // Queue list
                Text(
                    text = "Queue",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))

                if (roomState.queue.isEmpty()) {
                    Text(
                        text = "Queue is empty",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(items = roomState.queue) { item ->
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
    }
}

@Composable
private fun QueueItemRow(
    item: QueueItem,
    onRemove: () -> Unit,
    onMoveUp: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = item.song.title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = item.song.addedBy ?: "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(8.dp))
        IconButton(onClick = onMoveUp, enabled = item.position > 0) {
            Icon(
                imageVector = Icons.Default.ArrowUpward,
                contentDescription = "Move up"
            )
        }
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = "Remove"
            )
        }
    }
}

@Composable
fun HostPhoneScreenPreview() {
    HostPhoneScreen(
        roomState = RoomState(
            roomId = "demo",
            guests = listOf(Guest(id = "g1", name = "Alice")),
            queue = listOf(
                QueueItem(Song("dQw4w9WgXcQ", "Never Gonna Give You Up", "RickAstleyVEVO", "", "Alice"), 0),
                QueueItem(Song("j5-yKhDd64s", "Bohemian Rhapsody", "QueenOfficial", "", "Bob"), 1)
            ),
            currentSong = Song("dQw4w9WgXcQ", "Never Gonna Give You Up", "RickAstleyVEVO", "", "Alice"),
            isPlaying = true
        ),
        isQrVisible = true
    )
}
