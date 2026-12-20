package com.openkaraoke.ui.tv

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import com.openkaraoke.model.RoomState
import com.openkaraoke.synth.LyricsTimeline
import com.openkaraoke.ui.theme.StagePalette
import kotlinx.coroutines.delay

/**
 * TV stage rendered on the HOST PHONE's own screen, for hardware-mirroring setups
 * (USB-C → HDMI dongles, MHL cables, "Mirroring Tool"-style vendor apps, Miracast
 * adapters that only duplicate the phone screen).
 *
 * Why this exists
 * ---------------
 * Android's Presentation API needs a real secondary logical display that is
 * exposed to the app (DISPLAY_CATEGORY_PRESENTATION, or at least a non-default
 * display id). Cheap wired mirroring dongles usually do NOT expose one: the
 * dongle vendor app grabs the framebuffer through MediaProjection and the phone
 * keeps a single logical display. In that case nothing can ever be drawn
 * "on the TV" independently of the phone screen — every Presentation attempt is
 * either rejected or (worse) silently never shown, and the TV just keeps showing
 * a portrait copy of the phone's dark host UI. That is exactly the "black screen
 * proportional to the phone's portrait ratio" symptom.
 *
 * So when no presentation display exists we render the stage fullscreen on the
 * phone itself, in landscape, and let the mirroring path carry it to the TV.
 *
 * Interaction model
 * -----------------
 * The song owns the screen. Nothing is permanently painted over the video except
 * the small QR badge, which the host can turn off. A single tap brings up a small
 * floating control pop that fades itself out again after a few idle seconds.
 *
 * @param squashForMirror draw the stage pre-squashed to the phone's real panel size
 *   so a TV/dongle that stretches the picture back to 16:9 shows correct geometry.
 */
@Composable
fun LocalStageScreen(
    roomState: RoomState,
    onOpenControls: () -> Unit,
    onToggleQr: () -> Unit,
    onPlayPause: () -> Unit,
    onSkip: () -> Unit,
    onVideoEnded: () -> Unit = {},
    videoError: String? = null,
    onVideoError: (String) -> Unit = {},
    onSongUnplayable: (String) -> Unit = {},
    squashForMirror: Boolean = false,
    onToggleStatus: () -> Unit = {},
    /** Lyrics for the current local song; the mirrored stage used to always pass
     *  null here, so a host phone with no presentation display never saw them. */
    lyrics: LyricsTimeline? = null,
    /** Playback clock for the lyric wipe (updates ~10x per second). */
    lyricsPositionMs: Long = 0L
) {
    // The pop starts hidden: the picture is the product. It appears on tap, and on
    // every action, then hides itself again.
    var controlsVisible by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableStateOf(0) }

    val videoPlaying = roomState.currentSong != null && !roomState.playbackFailed

    LaunchedEffect(interactionTick) {
        if (controlsVisible) {
            delay(4000)
            controlsVisible = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // The stage itself. When squashing, the whole 16:9 UI is scaled down
        // horizontally to the phone's real panel aspect; the TV restores it.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (squashForMirror) Modifier.squashForMirror() else Modifier)
        ) {
            TvScreen(
                roomState = roomState,
                showQr = roomState.qrVisible,
                enablePlayer = true,
                onVideoEnded = onVideoEnded,
                videoError = videoError,
                onVideoError = onVideoError,
                onSongUnplayable = onSongUnplayable,
                forceStatusVisible = !videoPlaying || roomState.showStatus,
                lyrics = lyrics,
                lyricsPositionMs = lyricsPositionMs
            )
        }

        // Tap catcher ON TOP of the stage (and of the WebView), so bringing the pop
        // back always works — an embedded WebView would otherwise swallow every touch
        // on the video area. Taps that miss the pop just wake it; the next tap on the
        // same spot reaches the player again.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    controlsVisible = true
                    interactionTick++
                }
        )

        // Small floating pop, bottom-left so it never covers the QR corner.
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn() + scaleIn(initialScale = 0.92f),
            exit = fadeOut() + scaleOut(targetScale = 0.92f),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(18.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xE6101018),
                border = BorderStroke(1.dp, StagePalette.Border),
                shadowElevation = 12.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            onPlayPause()
                            interactionTick++
                        }
                    ) {
                        Icon(
                            imageVector = if (roomState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (roomState.isPlaying) "Pause" else "Play",
                            tint = Color.White
                        )
                    }
                    IconButton(
                        onClick = {
                            onSkip()
                            interactionTick++
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = "Skip",
                            tint = Color.White
                        )
                    }
                    IconButton(
                        onClick = {
                            onToggleQr()
                            interactionTick++
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.QrCode2,
                            contentDescription = "Toggle guest QR",
                            tint = if (roomState.qrVisible) StagePalette.Emerald else Color.White
                        )
                    }
                    IconButton(
                        onClick = {
                            onToggleStatus()
                            interactionTick++
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Subtitles,
                            contentDescription = "Toggle now-playing bar",
                            tint = if (roomState.showStatus) StagePalette.Emerald else Color.White
                        )
                    }
                    IconButton(onClick = onOpenControls) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "Host controls",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

/**
 * Squash the stage to the phone's real panel aspect ratio.
 *
 * A 2340x1080 phone is 19.5:9. A TV that stretches whatever arrives back to 16:9
 * will therefore make everything ~22% too wide. Scaling the drawing down on X by
 * exactly that factor cancels the stretch: what the phone shows looks squashed
 * (expected), what the TV shows is correct 16:9 at the phone's full resolution.
 */
private fun Modifier.squashForMirror(): Modifier = this.then(
    Modifier.layout { measurable, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        if (w <= 0 || h <= 0) {
            val placeable = measurable.measure(constraints)
            return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
        val targetW = mirrorStageWidthPx(h).coerceAtMost(w)
        if (targetW >= w) {
            // Screen is already 16:9 or narrower: nothing to pre-compensate.
            val placeable = measurable.measure(constraints)
            return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
        // Lay the stage out at the squashed width but at full height, then scale the
        // drawing back up to the real width. Content keeps its 16:9 geometry.
        val scale = w.toFloat() / targetW.toFloat()
        val placeable = measurable.measure(
            constraints.copy(minWidth = targetW, maxWidth = targetW, minHeight = h, maxHeight = h)
        )
        layout(w, h) {
            placeable.placeWithLayer(0, 0) {
                scaleX = scale
                scaleY = 1f
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
            }
        }
    }
)
