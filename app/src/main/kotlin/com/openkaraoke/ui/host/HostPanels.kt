package com.openkaraoke.ui.host

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openkaraoke.model.QueueItem
import com.openkaraoke.model.RoomState
import com.openkaraoke.model.Song
import com.openkaraoke.ui.components.DetailRow
import com.openkaraoke.ui.components.Hairline
import com.openkaraoke.ui.components.QrBadge
import com.openkaraoke.ui.components.SecondaryAction
import com.openkaraoke.ui.components.SectionLabel
import com.openkaraoke.ui.components.SongThumbnail
import com.openkaraoke.ui.components.StatusPill
import com.openkaraoke.ui.components.Tone
import com.openkaraoke.ui.theme.Space
import com.openkaraoke.ui.theme.StagePalette

/**
 * The host's "what is happening right now" panel.
 *
 * Three states, each with its own layout rather than one layout with swapped text:
 * nothing playing (invitation), playing/paused (song + singer), and failed (what to do).
 */
@Composable
fun NowPlayingPanel(
    song: Song?,
    isPlaying: Boolean,
    videoError: String?,
    playbackFailed: Boolean,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        when {
            song == null -> Column(modifier = Modifier.padding(Space.lg)) {
                SectionLabel("Nothing playing")
                Spacer(Modifier.height(Space.sm))
                Text(
                    text = "Add the first song — it starts straight away on the TV.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            else -> Row(modifier = Modifier.padding(Space.md)) {
                SongThumbnail(
                    url = song.thumbnailUrl,
                    contentDescription = null,
                    modifier = Modifier.size(width = 96.dp, height = 72.dp)
                )
                Spacer(Modifier.width(Space.md))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusPill(
                            text = when {
                                playbackFailed -> "Unplayable"
                                isPlaying -> "Playing"
                                else -> "Paused"
                            },
                            tone = when {
                                playbackFailed -> Tone.Bad
                                isPlaying -> Tone.Live
                                else -> Tone.Wait
                            }
                        )
                        if (!song.addedBy.isNullOrBlank()) {
                            Spacer(Modifier.width(Space.sm))
                            Text(
                                text = "for ${song.addedBy}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.height(Space.xs))
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = song.channel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (videoError != null) {
                        Spacer(Modifier.height(Space.xs))
                        Text(
                            text = if (playbackFailed) {
                                "No playable copy was found. Skip when you're ready."
                            } else {
                                "Playback trouble — trying another copy. $videoError"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/** "The queue is held" — the loudest thing this screen can say, and it explains itself. */
@Composable
fun PlaybackHeldCard(onResume: () -> Unit, onSkip: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            Text(
                text = "Playback is on hold",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                text = "Several songs in a row couldn't play, so nothing was skipped — the queue " +
                    "is safe. Usually this is the Wi-Fi or YouTube. Check the connection, then resume.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                Button(onClick = onResume, shape = RoundedCornerShape(8.dp)) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Space.xs))
                    Text("Resume")
                }
                TextButton(onClick = onSkip) { Text("Skip this one") }
            }
        }
    }
}

@Composable
fun NextRequestCard(requester: String, onMoveOn: () -> Unit, onWait: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            Text(
                text = "$requester would like the next song",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                Button(onClick = onMoveOn, shape = RoundedCornerShape(8.dp)) {
                    Icon(Icons.Default.SkipNext, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Space.xs))
                    Text("Move on")
                }
                TextButton(onClick = onWait) { Text("Let it finish") }
            }
        }
    }
}

/**
 * Who is in the room, plus the master-control affordance.
 *
 * The chip list is deliberately plain: names, with a mic icon for anyone live. No avatars
 * (there are none), no initials-in-circles (they read as a stock template), no cards.
 *
 * When [onRemoveGuest] is supplied, each chip carries a remove affordance: the host must
 * be able to take someone out of the room without handing a phone to the master guest.
 * It opens the same two-step confirmation the master's list uses — removal is never one tap.
 */
@Composable
fun GuestStrip(
    roomState: RoomState,
    onOpenPin: () -> Unit,
    hasPin: Boolean,
    onRemoveGuest: (guestId: String, name: String) -> Unit = { _, _ -> },
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(vertical = Space.md), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            if (roomState.guests.isEmpty()) {
                Row(
                    modifier = Modifier.padding(horizontal = Space.lg),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(Space.sm))
                    Text(
                        text = "Guests who join will appear here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(Space.sm),
                    contentPadding = PaddingValues(horizontal = Space.lg),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(roomState.guests, key = { it.id }) { guest ->
                        val isMaster = roomState.masterGuestId == guest.id
                        Row(
                            modifier = Modifier
                                .background(
                                    if (isMaster) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                    RoundedCornerShape(999.dp)
                                )
                                .padding(horizontal = Space.md, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (guest.isMicOn) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = "Microphone live",
                                    tint = StagePalette.Emerald,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                            }
                            Text(
                                text = guest.name,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (isMaster) {
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = "Has master control",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                            Spacer(Modifier.width(2.dp))
                            IconButton(
                                onClick = { onRemoveGuest(guest.id, guest.name) },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Remove ${guest.name} from the room",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                    }
                }
            }

            Hairline()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.lg, vertical = Space.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (hasPin) "Master control is on" else "Master control is off",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (hasPin) {
                            "A guest can type your PIN to run the room from their phone."
                        } else {
                            "Only this phone can play, skip and change volume."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = onOpenPin, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(if (hasPin) "Change" else "Set PIN")
                }
            }
        }
    }
}

@Composable
fun InvitePanel(
    qrData: String,
    hostAddress: String,
    guestCount: Int,
    onHideQr: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
            SectionLabel("Invite")
            Row(verticalAlignment = Alignment.CenterVertically) {
                QrBadge(data = qrData, sizeDp = 112.dp)
                Spacer(Modifier.width(Space.lg))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (guestCount == 0) "Waiting for the first guest" else "$guestCount connected",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(Space.xs))
                    Text(
                        text = "Scan with any camera app, or type the address on the TV.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(Space.sm))
                    DetailRow(label = "Address", value = hostAddress, mono = true)
                }
            }
            TextButton(onClick = onHideQr, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Hide the code on the TV", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
fun QueueRow(
    item: QueueItem,
    isFirst: Boolean,
    onRemove: () -> Unit,
    onMoveUp: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Space.md, end = Space.xs, top = Space.sm, bottom = Space.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(26.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "${item.position + 1}",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(Space.sm))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.song.title,
                    style = MaterialTheme.typography.bodyLarge,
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
            if (!isFirst) {
                IconButton(onClick = onMoveUp) {
                    Icon(
                        imageVector = Icons.Default.ArrowUpward,
                        contentDescription = "Move ${item.song.title} up one place",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Remove ${item.song.title}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/**
 * Room settings, folded behind the Settings button.
 *
 * Everything here used to be a card above the queue. Nothing is removed — the TV output
 * switch, the stretch fix, the status-bar toggle, the microphone panic button, the
 * diagnostics dump and the new master-PIN controls all live here, in the order a host
 * debugs a problem: output first, then sound, then the details.
 */
@Composable
fun RoomSettingsPanel(
    roomState: RoomState,
    hasExternalTv: Boolean,
    tvOutputModeLabel: String,
    forceMirroredStage: Boolean,
    squashForMirror: Boolean,
    onToggleSquashForMirror: () -> Unit,
    onToggleStatus: () -> Unit,
    onToggleGuestMics: () -> Unit,
    onToggleOutputMode: () -> Unit,
    onShowStage: () -> Unit,
    onPreviewTv: () -> Unit,
    hasPin: Boolean,
    onOpenPinSettings: () -> Unit,
    onRevokeMaster: () -> Unit,
    displayDiagnostics: String,
) {
    /*
     * Split by *what the setting changes*, not by "group of five rows". The three groups
     * answer three different questions a host actually asks — where is the picture, what
     * comes out of the speakers, and who else can control this — and keeping them apart
     * means the guest-mic row can depend on guests existing without dragging the TV rows
     * into that condition. Nine toggles in one 170-line body was the version that would
     * rot first.
     */
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        SectionLabel("Room settings")

        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
                StageOutputSettings(
                    hasExternalTv = hasExternalTv,
                    tvOutputModeLabel = tvOutputModeLabel,
                    forceMirroredStage = forceMirroredStage,
                    onToggleOutputMode = onToggleOutputMode
                )
                Hairline()
                PictureSettings(
                    squashForMirror = squashForMirror,
                    onToggleSquashForMirror = onToggleSquashForMirror,
                    showStatus = roomState.showStatus,
                    onToggleStatus = onToggleStatus
                )
                if (roomState.guests.isNotEmpty()) {
                    Hairline()
                    GuestAudioSettings(
                        muted = roomState.guestMicMuted,
                        liveCount = roomState.guests.count { it.isMicOn },
                        guestCount = roomState.guestCount,
                        onToggleGuestMics = onToggleGuestMics
                    )
                }
                Hairline()
                MasterControlSettings(
                    roomState = roomState,
                    hasPin = hasPin,
                    onOpenPinSettings = onOpenPinSettings,
                    onRevokeMaster = onRevokeMaster
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            if (!hasExternalTv || forceMirroredStage) {
                SecondaryAction(
                    label = "Send stage to TV",
                    onClick = onShowStage,
                    modifier = Modifier.weight(1f)
                )
            }
            SecondaryAction(
                label = "Preview TV",
                onClick = onPreviewTv,
                modifier = Modifier.weight(1f)
            )
        }

        if (displayDiagnostics.isNotBlank()) {
            Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                Text(
                    text = displayDiagnostics,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(Space.md)
                )
            }
        }
    }
}

/** Which screen the stage is drawn on, and the stretch fix that belongs with it. */
@Composable
private fun StageOutputSettings(
    hasExternalTv: Boolean,
    tvOutputModeLabel: String,
    forceMirroredStage: Boolean,
    onToggleOutputMode: () -> Unit,
) {
    SettingRow(
        icon = {
            Icon(
                Icons.Default.Tv,
                contentDescription = null,
                tint = if (hasExternalTv && !forceMirroredStage) StagePalette.Emerald else StagePalette.Amber
            )
        },
        title = "Where the stage is drawn",
        body = tvOutputModeLabel.ifBlank { "TV output" },
        action = {
            TextButton(onClick = onToggleOutputMode) {
                Text(if (forceMirroredStage || !hasExternalTv) "Use TV" else "Use phone")
            }
        }
    )
}

/** What the TV itself shows: the stretch fix and the now-playing bar. */
@Composable
private fun PictureSettings(
    squashForMirror: Boolean,
    onToggleSquashForMirror: () -> Unit,
    showStatus: Boolean,
    onToggleStatus: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
        SettingRow(
            icon = {
                Icon(
                    Icons.Default.SwapHoriz,
                    contentDescription = null,
                    tint = if (squashForMirror) StagePalette.Emerald else MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            title = "Stretch fix",
            body = if (squashForMirror) {
                "On — the picture is pre-squashed so the TV restores 16:9"
            } else {
                "Off — turn on if the TV picture looks stretched"
            },
            action = {
                Switch(checked = squashForMirror, onCheckedChange = { onToggleSquashForMirror() })
            }
        )
        Hairline()
        SettingRow(
            icon = {
                Icon(
                    Icons.Default.Subtitles,
                    contentDescription = null,
                    tint = if (showStatus) StagePalette.Emerald else MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            title = "Now-playing bar on the TV",
            body = "Off keeps the video fullscreen. The QR badge is separate.",
            action = { Switch(checked = showStatus, onCheckedChange = { onToggleStatus() }) }
        )
    }
}

/** The room-wide guest microphone override. */
@Composable
private fun GuestAudioSettings(
    muted: Boolean,
    liveCount: Int,
    guestCount: Int,
    onToggleGuestMics: () -> Unit,
) {
    SettingRow(
        icon = {
            Icon(
                imageVector = if (muted) Icons.Default.MicOff else Icons.Default.Mic,
                contentDescription = null,
                tint = if (muted) MaterialTheme.colorScheme.error else StagePalette.Emerald
            )
        },
        title = "Guest microphones",
        body = if (muted) {
            "Muted at the speaker — nothing from singers is audible"
        } else {
            "$liveCount of $guestCount live"
        },
        action = {
            Switch(
                checked = !muted,
                onCheckedChange = { onToggleGuestMics() }
            )
        }
    )
}

/** The master PIN: whether it exists, who holds it now, and how to take it back. */
@Composable
private fun MasterControlSettings(
    roomState: RoomState,
    hasPin: Boolean,
    onOpenPinSettings: () -> Unit,
    onRevokeMaster: () -> Unit,
) {
    SettingRow(
        icon = {
            Icon(
                Icons.Default.Lock,
                contentDescription = null,
                tint = if (hasPin) StagePalette.Emerald else MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        title = "Master PIN",
        body = when {
            roomState.masterGuestName != null -> "${roomState.masterGuestName} is using it right now"
            hasPin -> "On — one guest at a time can type it to control the room"
            else -> "Off — only this phone controls the room"
        },
        action = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (roomState.masterGuestId != null) {
                    TextButton(onClick = onRevokeMaster) { Text("Revoke") }
                }
                TextButton(onClick = onOpenPinSettings) {
                    Text(if (hasPin) "Change" else "Set")
                }
            }
        }
    )
}

@Composable
private fun SettingRow(
    icon: @Composable () -> Unit,
    title: String,
    body: String,
    action: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.width(Space.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        action()
    }
}

@Composable
fun EndRoomDialog(guestCount: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("End this room?") },
        text = {
            Text(
                if (guestCount > 0) {
                    "$guestCount ${if (guestCount == 1) "guest is" else "guests are"} connected and the " +
                        "queue is dropped. Nobody's phone keeps playing."
                } else {
                    "The room closes and the queue is cleared."
                }
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("End room", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Keep hosting") } }
    )
}
