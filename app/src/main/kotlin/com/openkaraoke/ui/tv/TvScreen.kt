package com.openkaraoke.ui.tv

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openkaraoke.catalog.LocalSongRef
import com.openkaraoke.model.RoomState
import com.openkaraoke.model.Song
import com.openkaraoke.synth.LyricsTimeline
import com.openkaraoke.ui.components.QrBadge
import com.openkaraoke.ui.theme.StagePalette
import com.openkaraoke.ui.theme.TvTheme

/**
 * TV stage — 10-foot UI designed on a 16:9 grid.
 *
 * Layout priorities, in order:
 * 1. **The song is the screen.** While a song plays, the video fills the whole
 *    stage; there is no permanent header or side panel stealing width from it.
 * 2. **The join QR is always available but never in the way.** It is a small badge
 *    anchored in a corner over the video, not a panel.
 * 3. **Status is secondary.** The now-playing / up-next strip is a lower-third that
 *    only appears while nothing is playing (lobby), or on demand, or briefly when
 *    the song changes. The host can hide it entirely; that never hides the QR.
 *
 * The caller decides whether to pre-compensate the aspect ratio for a mirroring
 * dongle (see [SquashForMirror]); this composable always draws true 16:9.
 */
@Composable
fun TvScreen(
    roomState: RoomState = RoomState(roomId = "DEMO"),
    showQr: Boolean = roomState.qrVisible,
    enablePlayer: Boolean = true,
    onVideoEnded: () -> Unit = {},
    videoError: String? = null,
    onVideoError: (String) -> Unit = {},
    onSongUnplayable: (String) -> Unit = {},
    /** Force the status strip visible (host preview / diagnostics). */
    forceStatusVisible: Boolean = false,
    /** Lyrics for the current local song; null = title card instead. */
    lyrics: LyricsTimeline? = null,
    /** Playback clock for the lyric wipe (updates ~10x per second). */
    lyricsPositionMs: Long = 0L
) {
    val hostIp = roomState.hostIp.ifBlank { "0.0.0.0" }
    // The token in the query string is what makes a second host on the same Wi-Fi
    // unambiguous: a guest scanning this code lands in *this* room or is told why not.
    val qrData = "http://$hostIp:${roomState.hostPort}/join" +
        if (roomState.roomToken.isNotBlank()) "?room=${roomState.roomToken}" else ""
    val currentSong = roomState.currentSong
    val playing = currentSong != null && !roomState.playbackFailed

    // Lobby (nothing playing) always explains how to join; during playback the
    // status strip is opt-in via showStatus or forced by the caller.
    val statusVisible = forceStatusVisible ||
        currentSong == null ||
        roomState.playbackFailed ||
        roomState.showStatus

    // Hiding the QR hides it everywhere — no "guest count" override, which used to
    // make the toggle look broken while the room was empty.
    val compactQr = playing && showQr

    TvTheme {
        SixteenNineStage(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {

                // ------------------------------------------------------------------
                // Layer 1: the video (full bleed). Absent only in the lobby.
                // ------------------------------------------------------------------
                if (currentSong != null) {
                    // A local: catalog song is audio from the synth, not a video -
                    // it must never reach the YouTube view (a local: id would fail
                    // to load and trip the failure ladder).
                    val isLocalSong = LocalSongRef.isLocal(currentSong.videoId)
                    when {
                        isLocalSong && roomState.playbackFailed -> PlaybackFailedStage(
                            song = currentSong,
                            detail = videoError
                        )

                        isLocalSong ->
                            if (lyrics != null) {
                                LyricsStage(currentSong, lyrics, lyricsPositionMs)
                            } else {
                                TitleCardStage(currentSong, fromCatalog = true)
                            }

                        enablePlayer && !roomState.playbackFailed -> YouTubePlayerView(
                            videoId = currentSong.videoId,
                            isPlaying = roomState.isPlaying,
                            volume = roomState.volume,
                            onVideoEnded = onVideoEnded,
                            onVideoError = onVideoError,
                            onSongUnplayable = onSongUnplayable,
                            modifier = Modifier.fillMaxSize()
                        )

                        roomState.playbackFailed -> PlaybackFailedStage(
                            song = currentSong,
                            detail = videoError
                        )

                        // Player lives on the external display: show the song title so
                        // the TV never sits on a bare black rectangle.
                        else -> TitleCardStage(currentSong)
                    }
                }

                // ------------------------------------------------------------------
                // Layer 2: lobby artwork + big QR, only when nothing is queued.
                // ------------------------------------------------------------------
                if (currentSong == null) {
                    LobbyStage(
                        roomState = roomState,
                        qrData = qrData,
                        showQr = showQr
                    )
                }

                // ------------------------------------------------------------------
                // Layer 3: status strip (lower third). Never over the QR corner.
                // ------------------------------------------------------------------
                AnimatedVisibility(
                    visible = statusVisible && currentSong != null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    NowPlayingStrip(
                        roomState = roomState,
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 20.dp)
                    )
                }

                // ------------------------------------------------------------------
                // Layer 4: the join QR — a single, non-intrusive corner badge.
                // ------------------------------------------------------------------
                if (compactQr) {
                    JoinQrBadge(
                        qrData = qrData,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(18.dp)
                    )
                }

                // ------------------------------------------------------------------
                // Layer 5: a guest's message to the stage ("Happy birthday!").
                // Top-centre so it never fights the QR corner or the status strip;
                // fades out when the host's delayed clear lands.
                // ------------------------------------------------------------------
                AnimatedVisibility(
                    visible = roomState.stageMessage.isNotBlank(),
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 26.dp, start = 48.dp, end = 48.dp)
                ) {
                    StageMessageBanner(roomState.stageMessage)
                }
            }
        }
    }
}

/** A guest's one-liner, floating over whatever the stage is showing. */
@Composable
private fun StageMessageBanner(text: String) {
    Surface(
        shape = RoundedCornerShape(50),
        color = Color(0xD91B1230),
        border = BorderStroke(1.dp, StagePalette.Gold)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 26.sp),
            color = Color.White,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 14.dp)
        )
    }
}

/** Small QR blob anchored in the corner, safe to leave on screen all night. */
@Composable
private fun JoinQrBadge(qrData: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = Color(0xE60E0E15),
        border = BorderStroke(1.dp, StagePalette.Border)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            QrBadge(data = qrData, sizeDp = 96.dp)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Scan to join",
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                color = StagePalette.TextSecondary
            )
        }
    }
}

/**
 * Lower third: what is playing and what is next. Uses a soft gradient instead of a
 * solid panel so it reads as an overlay on the video, not a second window.
 */
@Composable
private fun NowPlayingStrip(roomState: RoomState, modifier: Modifier = Modifier) {
    val song = roomState.currentSong
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Playback state
            Surface(
                shape = CircleShape,
                color = if (roomState.playbackFailed) StagePalette.CrimsonError
                else if (roomState.isPlaying) MaterialTheme.colorScheme.primary
                else StagePalette.Gold
            ) {
                Icon(
                    imageVector = if (roomState.isPlaying) Icons.Default.PlayArrow else Icons.Default.Pause,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.padding(9.dp).size(24.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song?.title ?: "Nothing playing",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 28.sp),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = buildString {
                    song?.channel?.let { append(it) }
                    if (!song?.addedBy.isNullOrBlank()) {
                        if (isNotEmpty()) append("   •   ")
                        append("Singer: ${song?.addedBy}")
                    }
                }
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 19.sp),
                        color = StagePalette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            val next = roomState.queue.firstOrNull()?.song
            if (next != null) {
                Spacer(modifier = Modifier.width(20.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "UP NEXT",
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = StagePalette.Gold
                    )
                    Text(
                        text = next.title,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 320.dp)
                    )
                }
            }
        }
    }
}

/** Nothing queued: the poster that recruits singers. */
@Composable
private fun LobbyStage(roomState: RoomState, qrData: String, showQr: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(listOf(Color(0x33E11D62), Color(0xFF07070B)))
            )
            .padding(40.dp)
    ) {
        Column(
            modifier = Modifier.align(Alignment.CenterStart),
            verticalArrangement = Arrangement.Center
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primary) {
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
                    style = MaterialTheme.typography.displayMedium.copy(fontSize = 52.sp),
                    color = Color.White
                )
            }
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = "Scan to pick a song",
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 40.sp),
                color = Color.White
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Room ${roomState.roomId}   •   ${roomState.guestCount} " +
                    if (roomState.guestCount == 1) "singer" else "singers",
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 24.sp),
                color = StagePalette.TextSecondary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${roomState.hostIp.ifBlank { "0.0.0.0" }}:${roomState.hostPort}",
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 22.sp),
                color = StagePalette.Gold
            )
        }

        if (showQr) {
            Surface(
                modifier = Modifier.align(Alignment.CenterEnd),
                shape = RoundedCornerShape(24.dp),
                color = Color(0xE60E0E15),
                border = BorderStroke(1.dp, StagePalette.Border)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    QrBadge(data = qrData, sizeDp = 220.dp)
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Open the camera and scan",
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp),
                        color = StagePalette.TextSecondary
                    )
                }
            }
        }
    }
}

/** Shown when this surface is not the one carrying the video. */
@Composable
private fun TitleCardStage(song: Song, fromCatalog: Boolean = false) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(listOf(Color(0xFF12061A), Color(0xFF07070B)))
            )
            .padding(40.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Default.Mic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = song.title,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 38.sp),
                color = Color.White,
                textAlign = TextAlign.Center
            )
            if (song.channel.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = song.channel,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 22.sp),
                    color = StagePalette.TextSecondary,
                    textAlign = TextAlign.Center
                )
            }
            if (fromCatalog) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "From your catalog",
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 18.sp),
                    color = StagePalette.Emerald,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/**
 * The karaoke stage for catalog songs: lyrics wipe on as they are sung -
 * grey (not yet) -> yellow (singing now) -> white (done), the classic
 * videoke wipe, driven purely by the playback clock (see [LyricsTimeline]).
 */
@Composable
private fun LyricsStage(song: Song, timeline: LyricsTimeline, posMs: Long) {
    val lines = timeline.lines
    val idx = timeline.lineIndexAt(posMs)
    // idx -1 = intro/outro: the first line waits in grey until it starts.
    val current: com.openkaraoke.synth.LyricLine? = if (idx >= 0) {
        lines.getOrNull(idx)
    } else {
        lines.firstOrNull()
    }
    val nextLine = if (idx >= 0) lines.getOrNull(idx + 1) else lines.getOrNull(1)
    val prevLine = if (idx >= 1) lines.getOrNull(idx - 1) else null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(listOf(Color(0xFF12061A), Color(0xFF07070B)))
            )
            .padding(40.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 24.sp),
                color = Color.White.copy(alpha = 0.75f),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(28.dp))

            if (current != null) {
                val sung = timeline.sungEnd(current, posMs)
                val wipe = timeline.wipeEnd(current, posMs)
                Text(
                    text = buildAnnotatedString {
                        append(current.text)
                        addStyle(SpanStyle(color = Color.White), 0, sung)
                        addStyle(SpanStyle(color = LyricsStageColors.WipeHead), sung, wipe)
                        addStyle(SpanStyle(color = LyricsStageColors.Idle), wipe, current.text.length)
                    },
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 46.sp,
                        lineHeight = 58.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(18.dp))
            if (prevLine != null) {
                Text(
                    text = prevLine.text,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 22.sp),
                    color = LyricsStageColors.Idle.copy(alpha = 0.55f),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(10.dp))
            }
            if (nextLine != null) {
                Text(
                    text = nextLine.text,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 24.sp),
                    color = LyricsStageColors.Idle,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
            if (song.channel.isNotBlank()) {
                Text(
                    text = song.channel,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp),
                    color = StagePalette.TextSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(6.dp))
            }
            Text(
                text = "From your catalog",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 16.sp),
                color = StagePalette.Emerald,
                textAlign = TextAlign.Center
            )
        }
    }
}

private object LyricsStageColors {
    /** The wipe head: the syllable currently being sung. */
    val WipeHead = Color(0xFFFFEE58)

    /** Not reached yet (also the intro preview of the first line). */
    val Idle = Color(0xFF8A8A93)
}

/** A dead song holds the stage with an explanation instead of a black rectangle. */
@Composable
private fun PlaybackFailedStage(song: Song, detail: String?) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0A10))
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "This song could not be played",
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 34.sp),
                color = Color.White,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "${song.title} — try another version, or skip.",
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 24.sp),
                color = StagePalette.TextSecondary,
                textAlign = TextAlign.Center
            )
            if (!detail.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp),
                    color = StagePalette.Gold,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

