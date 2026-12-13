package com.openkaraoke.ui.tv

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
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.openkaraoke.model.RoomState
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
    onSongUnplayable: (String) -> Unit = {}
) {
    var controlsVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableStateOf(0) }

    // Auto-hide the control strip so it never ends up baked into the TV picture.
    LaunchedEffect(interactionTick) {
        if (controlsVisible) {
            delay(5000)
            controlsVisible = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        TvScreen(
            roomState = roomState,
            showQr = roomState.qrVisible,
            enablePlayer = true,
            onVideoEnded = onVideoEnded,
            videoError = videoError,
            onVideoError = onVideoError,
            onSongUnplayable = onSongUnplayable
        )

        // Transparent tap catcher ON TOP of the stage (and of the WebView), so
        // bringing the control strip back always works — an embedded WebView would
        // otherwise swallow every touch on the video area.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    controlsVisible = !controlsVisible
                    interactionTick++
                }
        )

        if (controlsVisible) {
            Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xE6101018),
                    border = BorderStroke(1.dp, StagePalette.Border),
                    modifier = Modifier.padding(bottom = 18.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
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
                        Spacer(modifier = Modifier.width(4.dp))
                        Surface(
                            onClick = onOpenControls,
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.height(40.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Tune,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Host Controls",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
