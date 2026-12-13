package com.openkaraoke.ui.tv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openkaraoke.model.Guest
import com.openkaraoke.model.QueueItem
import com.openkaraoke.model.RoomState
import com.openkaraoke.model.Song
import com.openkaraoke.ui.components.QrBadge
import com.openkaraoke.ui.theme.StagePalette
import com.openkaraoke.ui.theme.TvTheme

/**
 * TV stage screen — full screen, landscape, display-only (10-foot UI).
 * Shown on the external display via Presentation API (or in-app preview).
 */
@Composable
fun TvScreen(
    roomState: RoomState = RoomState(roomId = "DEMO"),
    showQr: Boolean = roomState.qrVisible,
    enablePlayer: Boolean = true,
    onVideoEnded: () -> Unit = {},
    videoError: String? = null,
    onVideoError: (String) -> Unit = {},
    onSongUnplayable: (String) -> Unit = {}
) {
    val hostIp = roomState.hostIp.ifBlank { "0.0.0.0" }
    val qrData = "http://$hostIp:${roomState.hostPort}/join"
    val showQrBadge = showQr || roomState.guestCount == 0

    TvTheme {
        // The stage is designed for a 16:9 TV. When it is shown on a phone screen
        // (host console open, in-app preview, or a mirrored dongle) the available
        // space is usually taller than 16:9, which used to squash the whole layout.
        // Centring the stage in a true 16:9 box keeps every element — video
        // included — at its intended proportions, with black bars absorbing the
        // difference.
        SixteenNineStage(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xFF0B0B14), Color(0xFF050508))
                        )
                    )
                    .padding(horizontal = 36.dp, vertical = 24.dp) // 5% overscan safe margin
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Top Stage Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.primary
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.padding(10.dp).size(30.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Text(
                                text = "OPENKaraoke",
                                style = MaterialTheme.typography.displayMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Text(
                                    text = "ROOM ${roomState.roomId}",
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = StagePalette.Gold,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            val activeMics = roomState.guests.count { it.isMicOn }
                            if (activeMics > 0) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = StagePalette.Emerald.copy(alpha = 0.2f),
                                    border = BorderStroke(1.dp, StagePalette.Emerald)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Mic,
                                            contentDescription = null,
                                            tint = StagePalette.Emerald,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "$activeMics LIVE",
                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                fontSize = 20.sp,
                                                fontWeight = FontWeight.Bold
                                            ),
                                            color = StagePalette.Emerald
                                        )
                                    }
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.People,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "${roomState.guestCount} ${if (roomState.guestCount == 1) "Guest" else "Guests"}",
                                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 22.sp),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    // Main Content Row: Stage Player + Up Next Side Panel
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(20.dp)
                    ) {
                        // Left: Video Stage
                        Surface(
                            modifier = Modifier
                                .weight(2.2f)
                                .fillMaxHeight(),
                            shape = RoundedCornerShape(24.dp),
                            color = Color.Black,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            val currentSong = roomState.currentSong
                            if (currentSong == null) {
                                EmptyStageView(
                                    qrData = qrData,
                                    addressLabel = "$hostIp:${roomState.hostPort}"
                                )
                            } else {
                                Box(modifier = Modifier.fillMaxSize()) {
                                    if (enablePlayer && roomState.playbackFailed) {
                                        // Every candidate for this song failed. Keep the
                                        // stage informative instead of a dead player.
                                        Column(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(28.dp),
                                            verticalArrangement = Arrangement.Center,
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            Text(
                                                text = "This song could not be played",
                                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 30.sp),
                                                color = Color.White
                                            )
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Text(
                                                text = "${currentSong.title} — try another version, or skip.",
                                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 22.sp),
                                                color = StagePalette.TextSecondary,
                                                textAlign = TextAlign.Center
                                            )
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text(
                                                text = videoError ?: "The video is unavailable.",
                                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp),
                                                color = StagePalette.Gold,
                                                textAlign = TextAlign.Center
                                            )
                                        }
                                    } else if (enablePlayer) {
                                        YouTubePlayerView(
                                            videoId = currentSong.videoId,
                                            isPlaying = roomState.isPlaying,
                                            volume = roomState.volume,
                                            onVideoEnded = onVideoEnded,
                                            onVideoError = onVideoError,
                                            onSongUnplayable = onSongUnplayable,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else if (videoError != null) {
                                        // The player is owned elsewhere (external display);
                                        // surface its failure here instead of a black box.
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(24.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = videoError,
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = StagePalette.TextSecondary
                                            )
                                        }
                                    }

                                    // Lower-third Now Playing overlay
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .fillMaxWidth()
                                            .background(
                                                Brush.verticalGradient(
                                                    listOf(Color.Transparent, Color(0xD9000000))
                                                )
                                            )
                                            .padding(20.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Surface(
                                                shape = CircleShape,
                                                color = if (roomState.isPlaying) MaterialTheme.colorScheme.primary else StagePalette.Gold
                                            ) {
                                                Icon(
                                                    imageVector = if (roomState.isPlaying) Icons.Default.PlayArrow else Icons.Default.Pause,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.padding(10.dp).size(28.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(16.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = currentSong.title,
                                                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 30.sp),
                                                    color = Color.White,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val subtitle = buildString {
                                                    append(currentSong.channel)
                                                    if (!currentSong.addedBy.isNullOrBlank()) {
                                                        append("  •  Added by ${currentSong.addedBy}")
                                                    }
                                                }
                                                Text(
                                                    text = subtitle,
                                                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 22.sp),
                                                    color = StagePalette.TextSecondary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Right: Up Next + Join QR Panel
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                shape = RoundedCornerShape(24.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(20.dp)
                                ) {
                                    Text(
                                        text = "Up Next",
                                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 30.sp),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.height(14.dp))

                                    if (roomState.queue.isEmpty()) {
                                        Box(
                                            modifier = Modifier.fillMaxSize(),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "Queue is open — add your song!",
                                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 24.sp),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    } else {
                                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            roomState.queue.take(4).forEachIndexed { index, item ->
                                                TvQueueRow(index = index, item = item)
                                            }
                                        }
                                    }
                                }
                            }

                            if (showQrBadge && roomState.currentSong != null) {
                                Surface(
                                    shape = RoundedCornerShape(24.dp),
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
                                            sizeDp = 110.dp
                                        )
                                        Spacer(modifier = Modifier.width(16.dp))
                                        Column {
                                            Text(
                                                text = "Scan to Join",
                                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 26.sp),
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = "$hostIp:${roomState.hostPort}",
                                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp),
                                                color = StagePalette.Gold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyStageView(
    qrData: String,
    addressLabel: String
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    listOf(Color(0x33E11D62), Color(0xFF07070B))
                )
            )
            .padding(32.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        QrBadge(
            data = qrData,
            sizeDp = 210.dp,
            label = addressLabel
        )
        Spacer(modifier = Modifier.width(36.dp))
        Column(modifier = Modifier.widthIn(max = 460.dp)) {
            Text(
                text = "Stage Ready!",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Scan the QR code with your phone to pick a song and grab the mic.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TvQueueRow(index: Int, item: QueueItem) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "${index + 1}",
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.song.title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 24.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!item.song.addedBy.isNullOrBlank()) {
                    Text(
                        text = "by ${item.song.addedBy}",
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
fun TvScreenPreview() {
    TvScreen(
        roomState = RoomState(
            roomId = "DEMO",
            hostIp = "192.168.1.50",
            guests = listOf(
                Guest(id = "g1", name = "Alice", isMicOn = true),
                Guest(id = "g2", name = "Bob")
            ),
            queue = listOf(
                QueueItem(Song("j5-yKhDd64s", "Bohemian Rhapsody (Karaoke)", "QueenOfficial", "", "Bob"), 0),
                QueueItem(Song("kffacxfA7G4", "Shape of You (Karaoke)", "Sing King", "", "Alice"), 1)
            ),
            currentSong = Song("dQw4w9WgXcQ", "Never Gonna Give You Up (Karaoke)", "RickAstleyVEVO", "", "Alice"),
            isPlaying = true
        ),
        showQr = true,
        enablePlayer = false
    )
}
