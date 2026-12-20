package com.openkaraoke.ui.guest

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openkaraoke.audio.MicGain
import com.openkaraoke.model.QueueItem
import com.openkaraoke.model.RoomState
import com.openkaraoke.model.Song
import com.openkaraoke.room.RoomManager
import com.openkaraoke.ui.components.DetailRow
import com.openkaraoke.ui.components.Hairline
import com.openkaraoke.ui.components.QrBadge
import com.openkaraoke.ui.components.SecondaryAction
import com.openkaraoke.ui.components.SectionLabel
import com.openkaraoke.ui.components.SongSearchPanel
import com.openkaraoke.ui.components.SongThumbnail
import com.openkaraoke.ui.components.StatusPill
import com.openkaraoke.ui.components.Tone
import com.openkaraoke.ui.theme.OpenKaraokeTheme
import com.openkaraoke.ui.theme.Space
import com.openkaraoke.ui.theme.StagePalette
import com.openkaraoke.ui.theme.useRail
import com.openkaraoke.ui.theme.LocalWindowWidth
import kotlin.math.roundToInt

/**
 * Guest screen, redesigned.
 *
 * Three tabs, and the navigation adapts to the window: a bottom bar on a phone, a rail as
 * soon as there is width for one (that is the size-class rule from the adaptive docs —
 * the *window* decides, never the device).
 *
 * Roles are clearer than before:
 *  - **Songs** — search and add. This is what 90 % of guests do, so it is the default.
 *  - **Mic** — one giant, unambiguous control, a level meter, and an honest readout of
 *    what the microphone negotiated.
 *  - **Room** — what is playing, what is queued, who has master control, and how to leave.
 *
 * New: master control. A guest can type the host's PIN and get real transport controls.
 * Without it, the "ask for next" flow is kept, because most guests never need the PIN.
 */
@Composable
fun GuestPhoneScreen(
    roomState: RoomState = RoomState(roomId = "DEMO"),
    guestName: String = "Guest",
    /** This phone's own guest id — identity for "you" in the member list, never the name. */
    guestId: String = "",
    hostAddress: String = "",
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    searchResults: List<Song> = emptyList(),
    isSearching: Boolean = false,
    searchError: String? = null,
    isMicOn: Boolean = false,
    micLevel: Float = 0f,
    micError: String? = null,
    micSourceLabel: String = "",
    micEchoCancel: Boolean = false,
    micNoiseSuppress: Boolean = false,
    micSampleRate: Int = 0,
    micNeedsHeadphones: Boolean = false,
    guestMicMuted: Boolean = false,
    /** Mic boost sent with each frame: 1 = unity, up to [MicGain.MAX_GAIN]. */
    micGain: Float = 1f,
    onMicGainChange: (Float) -> Unit = {},
    isReconnecting: Boolean = false,
    reconnectAttempt: Int = 0,
    linkRttMs: Long = 0,
    hasMasterControl: Boolean = false,
    masterMessage: String? = null,
    /** Tone for [masterMessage]: Good for grants, Bad for denials/transport errors. */
    masterMessageTone: Tone = Tone.Good,
    /** Where the last search actually ran; empty hides the note. */
    searchRouteNote: String = "",
    /** Master preference: spend this phone's own keys instead of the host's. */
    masterUsesOwnKeys: Boolean = false,
    onToggleMasterUsesOwnKeys: (Boolean) -> Unit = {},
    /**
     * True when any phone in the room (host included) can still run a YouTube
     * search — from the room's shared quota inventory. Keeps the YouTube section
     * offered even when the host itself has no keys.
     */
    youtubeQuotaAvailable: Boolean = false,
    /** Master-only: remove a guest from the room. */
    onKickGuest: (guestId: String, name: String) -> Unit = { _, _ -> },
    /** Post a one-liner to the TV stage (shown ~8 seconds, then cleared). */
    onSendMessage: (String) -> Unit = {},
    onRequestNext: () -> Unit = {},
    onSearchSongs: (String) -> Unit = {},
    /** The explicit "Search on YouTube instead" backup for a search already run. */
    onSearchYouTube: (String) -> Unit = {},
    onAddSong: (Song) -> Unit = {},
    /** Songs currently queued; shown so a full queue is visible before tapping Add. */
    queueCount: Int = -1,
    onToggleMic: () -> Unit = {},
    onPlayPause: () -> Unit = {},
    onSkip: () -> Unit = {},
    onVolumeChanged: (Float) -> Unit = {},
    onOpenMasterControl: () -> Unit = {},
    onLeaveRoom: () -> Unit = {},
) {
    OpenKaraokeTheme {
        var tab by remember { mutableStateOf(GuestTab.Songs) }
        val widthClass = LocalWindowWidth.current
        val rail = useRail(widthClass)

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                GuestTopBar(
                    roomState = roomState,
                    guestName = guestName,
                    hostAddress = hostAddress,
                    isMicOn = isMicOn,
                    linkRttMs = linkRttMs,
                    onLeaveRoom = onLeaveRoom
                )
            },
            bottomBar = {
                if (!rail) {
                    GuestBottomBar(
                        selected = tab,
                        isMicOn = isMicOn,
                        hasMaster = hasMasterControl,
                        onSelect = { tab = it }
                    )
                }
            }
        ) { padding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                if (rail) {
                    GuestRail(
                        selected = tab,
                        isMicOn = isMicOn,
                        hasMaster = hasMasterControl,
                        onSelect = { tab = it }
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .imePadding()
                ) {
                    if (isReconnecting) {
                        ReconnectBanner(attempt = reconnectAttempt)
                    }
                    if (guestMicMuted) {
                        Banner(
                            text = "The host muted all microphones. Your mic is off until they unmute.",
                            tone = Tone.Bad
                        )
                    }
                    // Shown whenever a message is set, not only while holding master
                    // control: transport denials (Tone.Bad) arrive precisely when the
                    // guest does *not* hold it, and hiding those made every denied tap
                    // look like a dead button.
                    if (masterMessage != null) {
                        Banner(text = masterMessage, tone = masterMessageTone)
                    }

                    when (tab) {
                        GuestTab.Songs -> SongSearchPanel(
                            query = searchQuery,
                            onQueryChange = onSearchQueryChange,
                            results = searchResults,
                            isSearching = isSearching,
                            errorMessage = searchError,
                            // A master borrows the host's keys, so *the host's* key state
                            // is what matters; a guest with no master control and no key
                            // can still paste a link.
                            hasYouTubeApiKey = roomState.hasYouTubeApiKey ||
                                masterUsesOwnKeys || youtubeQuotaAvailable,
                            onSearch = onSearchSongs,
                            onSearchYouTube = onSearchYouTube,
                            onAddSong = onAddSong,
                            helperNote = searchRouteNote,
                            queueCount = queueCount,
                            modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.md)
                        )

                        GuestTab.Mic -> MicTab(
                            isMicOn = isMicOn,
                            level = micLevel,
                            micError = micError,
                            echoCancel = micEchoCancel,
                            noiseSuppress = micNoiseSuppress,
                            sourceLabel = micSourceLabel,
                            sampleRate = micSampleRate,
                            needsHeadphones = micNeedsHeadphones,
                            hostMuted = guestMicMuted,
                            micGain = micGain,
                            onMicGainChange = onMicGainChange,
                            onToggleMic = onToggleMic
                        )

                        GuestTab.Room -> RoomTab(
                            roomState = roomState,
                            guestName = guestName,
                            guestId = guestId,
                            fallbackHostAddress = hostAddress,
                            hasMasterControl = hasMasterControl,
                            linkRttMs = linkRttMs,
                            masterUsesOwnKeys = masterUsesOwnKeys,
                            onToggleMasterUsesOwnKeys = onToggleMasterUsesOwnKeys,
                            onRequestNext = onRequestNext,
                            onPlayPause = onPlayPause,
                            onSkip = onSkip,
                            onVolumeChanged = onVolumeChanged,
                            onOpenMasterControl = onOpenMasterControl,
                            onKickGuest = onKickGuest,
                            onSendMessage = onSendMessage,
                            onLeaveRoom = onLeaveRoom
                        )
                    }
                }
            }
        }
    }
}

private enum class GuestTab(val label: String) {
    Songs("Songs"),
    Mic("Mic"),
    Room("Room"),
}

@Composable
private fun GuestTopBar(
    roomState: RoomState,
    guestName: String,
    hostAddress: String,
    isMicOn: Boolean,
    linkRttMs: Long,
    onLeaveRoom: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = Space.lg, end = Space.xs, top = Space.md, bottom = Space.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = roomState.currentSong?.title ?: "Room ${roomState.roomId}",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(roomState.hostName.ifBlank { "Host" })
                            append(" · ")
                            append(guestName)
                            if (hostAddress.isNotBlank()) {
                                append(" · ")
                                append(hostAddress)
                            }
                            if (linkRttMs > 0) {
                                append(" · ")
                                append("${linkRttMs}ms")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isMicOn) {
                    StatusPill(text = "Live", tone = Tone.Live, modifier = Modifier.padding(end = Space.sm))
                }
                IconButton(onClick = onLeaveRoom) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                        contentDescription = "Leave the room",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Hairline()
        }
    }
}

@Composable
private fun Banner(text: String, tone: Tone) {
    val color = when (tone) {
        Tone.Bad -> MaterialTheme.colorScheme.error
        Tone.Good -> StagePalette.Emerald
        Tone.Wait -> StagePalette.Amber
        Tone.Live -> MaterialTheme.colorScheme.primary
        Tone.Neutral -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(color = color.copy(alpha = 0.14f), modifier = Modifier.fillMaxWidth()) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = color,
            modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm)
        )
    }
}

@Composable
private fun ReconnectBanner(attempt: Int) {
    Surface(color = StagePalette.Amber.copy(alpha = 0.14f), modifier = Modifier.fillMaxWidth()) {
        Text(
            text = if (attempt <= 1) "Reconnecting to the host…"
            else "Still reconnecting (attempt $attempt). Check you're on the same Wi-Fi.",
            style = MaterialTheme.typography.bodySmall,
            color = StagePalette.Amber,
            modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm)
        )
    }
}

@Composable
private fun GuestBottomBar(
    selected: GuestTab,
    isMicOn: Boolean,
    hasMaster: Boolean,
    onSelect: (GuestTab) -> Unit,
) {
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        modifier = Modifier.navigationBarsPadding()
    ) {
        GuestTab.entries.forEach { item ->
            NavigationBarItem(
                selected = selected == item,
                onClick = { onSelect(item) },
                icon = { GuestTabIcon(item, isMicOn, hasMaster, selected == item) },
                label = { Text(item.label, style = MaterialTheme.typography.labelMedium) }
            )
        }
    }
}

@Composable
private fun GuestRail(
    selected: GuestTab,
    isMicOn: Boolean,
    hasMaster: Boolean,
    onSelect: (GuestTab) -> Unit,
) {
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxHeight()
    ) {
        Spacer(Modifier.height(Space.lg))
        GuestTab.entries.forEach { item ->
            NavigationRailItem(
                selected = selected == item,
                onClick = { onSelect(item) },
                icon = { GuestTabIcon(item, isMicOn, hasMaster, selected == item) },
                label = { Text(item.label, style = MaterialTheme.typography.labelSmall) }
            )
        }
    }
}

@Composable
private fun GuestTabIcon(tab: GuestTab, isMicOn: Boolean, hasMaster: Boolean, selected: Boolean) {
    val tint by animateColorAsState(
        targetValue = when {
            tab == GuestTab.Mic && isMicOn -> StagePalette.Emerald
            tab == GuestTab.Room && hasMaster -> MaterialTheme.colorScheme.primary
            selected -> LocalContentColor.current
            else -> LocalContentColor.current
        },
        label = "tabTint"
    )
    when (tab) {
        GuestTab.Songs -> Icon(Icons.Default.LibraryMusic, contentDescription = null, tint = tint)
        GuestTab.Mic -> Icon(
            imageVector = if (isMicOn) Icons.Default.Mic else Icons.Default.MicOff,
            contentDescription = if (isMicOn) "Microphone live" else null,
            tint = tint
        )
        GuestTab.Room -> Icon(
            imageVector = if (hasMaster) Icons.Default.Lock else Icons.Default.SettingsRemote,
            contentDescription = if (hasMaster) "You have master control" else null,
            tint = tint
        )
    }
}

@Composable
private fun MicTab(
    isMicOn: Boolean,
    level: Float,
    micError: String?,
    echoCancel: Boolean,
    noiseSuppress: Boolean,
    sourceLabel: String,
    sampleRate: Int,
    needsHeadphones: Boolean,
    hostMuted: Boolean,
    micGain: Float,
    onMicGainChange: (Float) -> Unit,
    onToggleMic: () -> Unit,
) {
    val animatedLevel by animateFloatAsState(
        targetValue = if (isMicOn) level.coerceIn(0f, 1f) else 0f,
        label = "micLevel"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(Space.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.xl)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(Space.lg))
            val ringAlpha = if (isMicOn) 0.20f + animatedLevel * 0.30f else 0.10f
            val buttonColor = when {
                hostMuted -> MaterialTheme.colorScheme.surfaceVariant
                isMicOn -> StagePalette.Emerald
                else -> MaterialTheme.colorScheme.primary
            }
            Box(
                modifier = Modifier
                    .size(180.dp)
                    .clip(CircleShape)
                    .background((if (isMicOn) StagePalette.Emerald else MaterialTheme.colorScheme.primary).copy(alpha = ringAlpha)),
                contentAlignment = Alignment.Center
            ) {
                IconButton(
                    onClick = onToggleMic,
                    enabled = !hostMuted,
                    modifier = Modifier
                        .size(132.dp)
                        .clip(CircleShape),
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = buttonColor,
                        contentColor = Color.White,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                ) {
                    Icon(
                        imageVector = if (isMicOn) Icons.Default.Mic else Icons.Default.MicOff,
                        contentDescription = if (isMicOn) "Microphone is live. Tap to mute."
                        else "Microphone is muted. Tap to sing.",
                        modifier = Modifier.size(54.dp)
                    )
                }
            }

            Spacer(Modifier.height(Space.lg))
            Text(
                text = when {
                    hostMuted -> "Muted by the host"
                    isMicOn -> "You're live"
                    else -> "Microphone muted"
                },
                style = MaterialTheme.typography.headlineSmall,
                color = when {
                    hostMuted -> MaterialTheme.colorScheme.error
                    isMicOn -> StagePalette.Emerald
                    else -> MaterialTheme.colorScheme.onSurface
                }
            )
            Spacer(Modifier.height(Space.xs))
            Text(
                text = when {
                    hostMuted -> "All microphones are off for now. The host can turn them back on."
                    isMicOn -> "Tap to mute. Only your voice above the room's noise is sent."
                    else -> "Tap to sing through the room's speakers."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (!micError.isNullOrBlank()) {
                Spacer(Modifier.height(Space.md))
                Text(
                    text = micError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
            }
        }

        // Level meter: horizontal, thin, with a label. Not a giant card.
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SectionLabel("Input level")
                Text(
                    text = if (isMicOn) "${(animatedLevel * 100).roundToInt()}%" else "Off",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(Space.sm))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .semantics { contentDescription = "Input level ${(animatedLevel * 100).roundToInt()} percent" }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(animatedLevel)
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            when {
                                animatedLevel > 0.85f -> MaterialTheme.colorScheme.error
                                animatedLevel > 0.6f -> StagePalette.Amber
                                else -> StagePalette.Emerald
                            }
                        )
                )
            }
        }

        // Guest-side volume: AudioRecord has no gain API on any Android version,
        // so the boost scales PCM before it leaves this phone (see MicGain). The
        // input-level meter above stays raw — it reports the mic, not the boost.
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SectionLabel("Mic volume")
                Text(
                    text = "${(micGain * 10).roundToInt() / 10f}\u00d7",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(Space.xs))
            Slider(
                value = micGain,
                onValueChange = onMicGainChange,
                valueRange = MicGain.MIN_GAIN..MicGain.MAX_GAIN,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "Scales your voice before it leaves this phone. Raise it if the " +
                    "room hears you too softly.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Honest readout of the negotiated capture. "Echo cancellation: off" explains a
        // howl far better than silence does.
        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                Text(
                    text = "How your voice is captured",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    StatusPill(text = if (echoCancel) "Echo cancel on" else "Echo cancel off", tone = if (echoCancel) Tone.Good else Tone.Wait)
                    StatusPill(text = if (noiseSuppress) "Noise filter on" else "Noise filter off", tone = if (noiseSuppress) Tone.Good else Tone.Wait)
                }
                if (sourceLabel.isNotBlank() || sampleRate > 0) {
                    DetailRow(
                        label = "Capture",
                        value = buildString {
                            if (sourceLabel.isNotBlank()) append(sourceLabel)
                            if (sampleRate > 0) {
                                if (isNotEmpty()) append(" · ")
                                append("${sampleRate / 1000} kHz")
                            }
                        },
                        mono = true
                    )
                }
                Text(
                    text = if (needsHeadphones) {
                        "You're singing into the same speaker the song comes out of, so some of " +
                            "the track will be picked up. Headphones fix it completely."
                    } else {
                        "Your voice goes straight to the room speaker. Nothing is played back on " +
                            "this phone, and the room gate filters out the backing track."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (needsHeadphones) StagePalette.Amber else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(Space.xl))
    }
}

@Composable
private fun RoomTab(
    roomState: RoomState,
    guestName: String,
    /** This phone's guest id — the member list marks "you" by id, never by name. */
    guestId: String,
    fallbackHostAddress: String,
    hasMasterControl: Boolean,
    linkRttMs: Long,
    masterUsesOwnKeys: Boolean,
    onToggleMasterUsesOwnKeys: (Boolean) -> Unit,
    onRequestNext: () -> Unit,
    onPlayPause: () -> Unit,
    onSkip: () -> Unit,
    onVolumeChanged: (Float) -> Unit,
    onOpenMasterControl: () -> Unit,
    onKickGuest: (guestId: String, name: String) -> Unit,
    onSendMessage: (String) -> Unit,
    onLeaveRoom: () -> Unit,
) {
    /*
     * Four panels, four questions: what is playing, what can I do about it, who is here,
     * and is my link healthy. This used to be one ~360-line composable holding all of them
     * plus the master-key switch and the invite code, which meant every change to any one
     * of them risked the other three.
     */
    val hostAddress = roomState.hostIp.ifBlank { fallbackHostAddress.fallbackHost() }
    val qrData = "http://$hostAddress:${roomState.hostPort}/join" +
        if (roomState.roomToken.isNotBlank()) "?room=${roomState.roomToken}" else ""

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(Space.lg),
        verticalArrangement = Arrangement.spacedBy(Space.md)
    ) {
        item(key = "now") {
            NowPlayingCard(roomState)
        }

        item(key = "controls") {
            GuestRoomControls(
                roomState = roomState,
                hasMasterControl = hasMasterControl,
                onRequestNext = onRequestNext,
                onPlayPause = onPlayPause,
                onSkip = onSkip,
                onVolumeChanged = onVolumeChanged,
                onOpenMasterControl = onOpenMasterControl
            )
        }

        item(key = "stage-message") {
            StageMessageComposer(onSend = onSendMessage)
        }

        item(key = "members-label") {
            SectionLabel("In the room · ${roomState.guestCount}")
        }

        item(key = "members") {
            MembersList(
                roomState = roomState,
                selfGuestId = guestId,
                hasMasterControl = hasMasterControl,
                onKickGuest = onKickGuest
            )
        }

        if (hasMasterControl) {
            item(key = "master-keys") {
                MasterKeyPreference(
                    usesOwnKeys = masterUsesOwnKeys,
                    onToggle = onToggleMasterUsesOwnKeys
                )
            }
        }

        item(key = "queue-label") {
            SectionLabel(if (roomState.queue.isEmpty()) "Up next" else "Up next · ${roomState.queue.size}")
        }

        if (roomState.queue.isEmpty()) {
            item(key = "queue-empty") {
                Text(
                    text = "The queue is empty. Add a song from the Songs tab.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(roomState.queue, key = { "${it.position}_${it.song.videoId}" }) { item ->
                QueueRow(item)
            }
        }

        item(key = "invite") {
            InvitePanel(hostAddress = hostAddress, hostPort = roomState.hostPort, qrData = qrData)
        }

        item(key = "connection") {
            ConnectionPanel(
                hostAddress = hostAddress,
                linkRttMs = linkRttMs,
                guestName = guestName,
                onLeaveRoom = onLeaveRoom
            )
        }
    }
}

/**
 * Type a line for the TV: "Happy birthday!" lands on the stage for ~8 seconds
 * (KARA-OKAY's message-to-the-screen, same phone-to-stage model).
 */
@Composable
private fun StageMessageComposer(onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.sm)
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { if (it.length <= RoomManager.STAGE_MESSAGE_MAX_CHARS) text = it },
            placeholder = { Text("Message for the screen") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        Button(
            onClick = {
                val message = text.trim()
                if (message.isNotEmpty()) {
                    onSend(message)
                    text = ""
                }
            },
            enabled = text.isNotBlank()
        ) {
            Text("Send")
        }
    }
}

/** What is on right now, or an honest empty state. */
@Composable
private fun NowPlayingCard(roomState: RoomState) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface) {
        val song = roomState.currentSong
        if (song == null) {
            Column(modifier = Modifier.padding(Space.lg)) {
                Text(
                    text = "Nothing is playing",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Add something in the Songs tab and it starts right away.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Row(modifier = Modifier.padding(Space.md), verticalAlignment = Alignment.CenterVertically) {
                SongThumbnail(
                    url = song.thumbnailUrl,
                    contentDescription = null,
                    modifier = Modifier.size(width = 88.dp, height = 66.dp)
                )
                Spacer(Modifier.width(Space.md))
                Column(modifier = Modifier.weight(1f)) {
                    StatusPill(
                        text = if (roomState.isPlaying) "Playing" else "Paused",
                        tone = if (roomState.isPlaying) Tone.Live else Tone.Wait
                    )
                    Spacer(Modifier.height(Space.xs))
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

/**
 * Transport for the master, a request for everyone else.
 *
 * The asymmetry is the point: a guest with no PIN gets exactly one button, because that is
 * exactly one power. Showing them a disabled Play/Skip pair would suggest they are one tap
 * from control, and they are not — the host has to hand it over.
 */
@Composable
private fun GuestRoomControls(
    roomState: RoomState,
    hasMasterControl: Boolean,
    onRequestNext: () -> Unit,
    onPlayPause: () -> Unit,
    onSkip: () -> Unit,
    onVolumeChanged: (Float) -> Unit,
    onOpenMasterControl: () -> Unit,
) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface) {
        Column(modifier = Modifier.padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
            SectionLabel(if (hasMasterControl) "Your controls" else "Room controls")

            if (hasMasterControl) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    Button(
                        onClick = onPlayPause,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                    ) {
                        Text(if (roomState.isPlaying) "Pause" else "Play")
                    }
                    OutlinedButton(
                        onClick = onSkip,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                    ) {
                        Icon(Icons.Default.SkipNext, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Space.xs))
                        Text("Skip")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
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
                    )
                    Text(
                        text = "${(roomState.volume * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(40.dp)
                    )
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    Button(
                        onClick = onRequestNext,
                        enabled = roomState.currentSong != null,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                    ) {
                        Icon(Icons.Default.SkipNext, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Space.xs))
                        Text("Ask for next")
                    }
                    SecondaryAction(
                        label = "Unlock",
                        onClick = onOpenMasterControl,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = "The host runs playback. \"Ask for next\" sends them a request. " +
                        "If they gave you the PIN, unlock to control the room yourself.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (roomState.masterGuestName != null && !hasMasterControl) {
                Hairline()
                Text(
                    text = "${roomState.masterGuestName} has master control right now.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Who is in the room, and — for the master only — who can be removed. */
@Composable
private fun MembersList(
    roomState: RoomState,
    /** Id of this phone's guest. Compared by id, never by display name: two guests may
     * share a name, and the name-compare version marked the *other* "Alex" as "(you)"
     * and hid the remove button in the wrong place. */
    selfGuestId: String,
    hasMasterControl: Boolean,
    onKickGuest: (guestId: String, name: String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        roomState.guests.forEach { guest ->
            val isSelf = guest.id == selfGuestId
            val isMasterGuest = roomState.masterGuestId == guest.id
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (guest.isMicOn) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Microphone live",
                        tint = StagePalette.Emerald,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(Space.xs))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isSelf) "${guest.name} (you)" else guest.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isMasterGuest) {
                        Text(
                            text = "Has master control",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                /*
                 * The remove button exists only for the master, and never for yourself or
                 * the current master. Stopping short of that is deliberate: this is the one
                 * destructive control in the app, and a guest seeing a disabled "remove"
                 * next to every name would read as a threat.
                 */
                if (hasMasterControl && !isSelf && !isMasterGuest) {
                    TextButton(
                        onClick = { onKickGuest(guest.id, guest.name) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = "Remove",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

/** The master's opt-in: spend my quota, not the host's. */
@Composable
private fun MasterKeyPreference(usesOwnKeys: Boolean, onToggle: (Boolean) -> Unit) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface) {
        Column(modifier = Modifier.padding(Space.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Use my own YouTube keys",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (usesOwnKeys) {
                            "Searches run on this phone. Needs a key saved in Settings."
                        } else {
                            "Searches run on the host's keys — nothing spent from yours."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = usesOwnKeys, onCheckedChange = onToggle)
            }
        }
    }
}

@Composable
private fun QueueRow(item: QueueItem) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "${item.position + 1}",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(24.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.song.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.song.addedBy?.let { "Added by $it" } ?: item.song.channel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** The QR code, folded away until asked for. */
@Composable
private fun InvitePanel(hostAddress: String, hostPort: Int, qrData: String) {
    var showQr by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        SectionLabel("Invite someone")
        SecondaryAction(
            label = if (showQr) "Hide the code" else "Show the room code",
            onClick = { showQr = !showQr },
            modifier = Modifier.fillMaxWidth(),
            icon = { Icon(Icons.Default.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp)) }
        )
        if (showQr) {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                QrBadge(data = qrData, sizeDp = 168.dp, label = "$hostAddress:$hostPort")
            }
        }
    }
}

/** Link health and the way out. */
@Composable
private fun ConnectionPanel(
    hostAddress: String,
    linkRttMs: Long,
    guestName: String,
    onLeaveRoom: () -> Unit,
) {
    Column {
        SectionLabel("Connection")
        DetailRow(label = "Host", value = hostAddress, mono = true)
        DetailRow(
            label = "Round trip",
            value = if (linkRttMs > 0) "$linkRttMs ms" else "measuring…",
            mono = true,
            valueColor = when {
                linkRttMs == 0L -> MaterialTheme.colorScheme.onSurfaceVariant
                linkRttMs < 60 -> StagePalette.Emerald
                linkRttMs < 150 -> StagePalette.Amber
                else -> MaterialTheme.colorScheme.error
            }
        )
        DetailRow(label = "You are", value = guestName)
        Spacer(Modifier.height(Space.md))
        TextButton(
            onClick = onLeaveRoom,
            modifier = Modifier.heightIn(min = 48.dp)
        ) {
            Text("Leave the room", color = MaterialTheme.colorScheme.error)
        }
    }
}

/** "192.168.1.50:8080" or a bare IP → the host part. */
private fun String.fallbackHost(): String =
    if (isBlank()) "" else substringBefore(':')
