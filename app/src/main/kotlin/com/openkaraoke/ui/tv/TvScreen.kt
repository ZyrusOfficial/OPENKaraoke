package com.openkaraoke.ui.tv

import androidx.compose.foundation.layout.*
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
import com.openkaraoke.ui.theme.TvTheme

/**
 * TV screen - full screen, landscape, display-only (nothing to tap).
 * Shown on the external display via Presentation API.
 */
@Composable
fun TvScreen(
    roomState: RoomState = RoomState(roomId = "demo"),
    showQr: Boolean = true,
    onQrToggled: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val ipAddress by remember { mutableStateOf(HostServer.getHostIpAddress(context) ?: "0.0.0.0") }
    val qrData = "http://$ipAddress:8080/join"

    TvTheme {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp) // 5% from edges for TV overscan
        ) {
                // Top: connection info
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "OPENKaraoke",
                        style = MaterialTheme.typography.displayMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Guests: ${roomState.guestCount}",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))

                // Main: video player area (placeholder)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    if (roomState.currentSong == null) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Default.PlayCircleOutline,
                                contentDescription = "No video",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(96.dp)
                            )
                            Text(
                                text = "Add a song!",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    } else {
                        // Video player would go here (YouTube IFrame in WebView)
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Default.VideoLibrary,
                                contentDescription = "Now playing",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(80.dp)
                            )
                            Text(
                                text = roomState.currentSong?.title ?: "",
                                style = MaterialTheme.typography.displayMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = roomState.currentSong?.channel ?: "",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                            if (roomState.currentSong?.addedBy != null) {
                                Text(
                                    text = "Added by ${roomState.currentSong.addedBy}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Up next queue
                if (roomState.queue.isNotEmpty()) {
                    Column {
                        Text(
                            text = "Up next",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        roomState.queue.take(3).forEachIndexed { index, item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${index + 1}.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(24.dp)
                                )
                                Text(
                                    text = item.song.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = item.song.addedBy?.let { "($it)" } ?: "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                // QR code (only when no guests or when asked for)
                if (showQr || roomState.guestCount == 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        QrBadge(
                            data = qrData,
                            sizeDp = 80.dp
                        )
                    }
                }
        }
    }
}

/**
 * Preview for TV at 1920x1080 landscape.
 */
@Composable
fun TvScreenPreview() {
    TvScreen(
        roomState = RoomState(
            roomId = "demo",
            guests = listOf(
                Guest(id = "g1", name = "Alice"),
                Guest(id = "g2", name = "Bob")
            ),
            queue = listOf(
                QueueItem(Song("dQw4w9WgXcQ", "Never Gonna Give You Up", "RickAstleyVEVO", "https://via.placeholder.com/480x360"), 0),
                QueueItem(Song("j5-yKhDd64s", "Bohemian Rhapsody", "QueenOfficial", "https://via.placeholder.com/480x360"), 1),
                QueueItem(Song("kffacxfA7G4", "Shape of You", "EdSheeran", "https://via.placeholder.com/480x360"), 2)
            ),
            currentSong = Song("dQw4w9WgXcQ", "Never Gonna Give You Up", "RickAstleyVEVO", "https://via.placeholder.com/480x360"),
            isPlaying = true
        ),
        showQr = false
    )
}
