package com.openkaraoke.ui.lobby

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import com.openkaraoke.network.DiscoveryPacket
import com.openkaraoke.network.HostServer
import com.openkaraoke.network.LinkDiagnostics
import com.openkaraoke.ui.components.DetailRow
import com.openkaraoke.ui.components.EmptyState
import com.openkaraoke.ui.components.ErrorState
import com.openkaraoke.ui.components.Hairline
import com.openkaraoke.ui.components.PrimaryAction
import com.openkaraoke.ui.components.SecondaryAction
import com.openkaraoke.ui.components.SectionLabel
import com.openkaraoke.ui.components.StatusPill
import com.openkaraoke.ui.components.Tone
import com.openkaraoke.ui.theme.Space
import com.openkaraoke.ui.theme.StagePalette
import com.openkaraoke.ui.theme.contentMaxWidth
import com.openkaraoke.ui.theme.LocalWindowWidth
import com.openkaraoke.ui.theme.WindowWidth
import com.openkaraoke.youtube.ApiKeyPool

/**
 * The front door, redesigned.
 *
 * Structure instead of stacked cards: one page, a segmented Host/Join switch, and only the
 * panel for the chosen mode below it. The old screen showed every control at once, so a
 * guest had to read past the hosting instructions to find the join button — on a phone, at
 * a party, with the TV already showing a QR code.
 *
 * New in this rewrite:
 *  - **Nearby rooms**: the host's UDP beacon lists itself here, so joining is one tap
 *    instead of typing an IP address;
 *  - **Link diagnostics**: a failed join says *why* ("the host is on a different network
 *    than this phone") with what to do, instead of "connection failed";
 *  - **Multiple YouTube keys** in settings, each removable, with a note about why;
 *  - horizontal padding scales with the window and the column is width-capped.
 */
@Composable
fun LobbyScreen(
    localIpAddress: String?,
    initialGuestName: String,
    initialHostAddress: String,
    /** The port this phone actually binds when hosting (8080 may already be taken). */
    hostPort: Int = HostServer.DEFAULT_PORT,
    apiKeys: List<String>,
    /** Live state of each key (ready / out of quota / rejected). */
    apiKeyStatuses: List<ApiKeyPool.KeyStatus> = emptyList(),
    isConnecting: Boolean,
    connectionError: String?,
    /** Set when the host or master removed this phone from a room. */
    removedReason: String? = null,
    onDismissRemoved: () -> Unit = {},
    linkProblem: LinkDiagnostics.Verdict?,
    nearbyRooms: List<DiscoveryPacket.Announcement>,
    hasPin: Boolean,
    discoveryListening: Boolean,
    /** Non-null when room scanning could not start (e.g. UDP port taken). */
    discoveryError: String? = null,
    onSaveApiKeys: (List<String>) -> Unit,
    onStartHost: (hostName: String) -> Unit,
    onScanQrJoin: (guestName: String) -> Unit,
    onManualJoin: (guestName: String, hostInput: String) -> Unit,
    onJoinNearby: (DiscoveryPacket.Announcement) -> Unit,
) {
    var displayName by remember { mutableStateOf(initialGuestName) }
    var hostInput by remember { mutableStateOf(initialHostAddress) }
    var mode by remember { mutableStateOf(LobbyMode.Host) }
    var showSettings by remember { mutableStateOf(false) }

    val widthClass = LocalWindowWidth.current
    val maxContent = contentMaxWidth(widthClass)
    val horizontal = if (widthClass == WindowWidth.Compact) Space.lg else Space.xl

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = maxContent)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = horizontal)
                .padding(top = Space.lg, bottom = Space.xxl),
            verticalArrangement = Arrangement.spacedBy(Space.lg)
        ) {
            LobbyHeader(onOpenSettings = { showSettings = true })

            DisplayNameField(
                value = displayName,
                onValueChange = { displayName = it },
                hint = if (mode == LobbyMode.Host) "Shown to guests as the host" else "Shown on the queue"
            )

            ModeSwitch(selected = mode, onSelect = { mode = it })

            if (mode == LobbyMode.Host) {
                HostPanel(
                    localIpAddress = localIpAddress,
                    hostPort = hostPort,
                    apiKeyCount = apiKeys.size,
                    hasPin = hasPin,
                    onStartHost = { onStartHost(displayName.trim().ifBlank { "Host" }) }
                )
            } else {
                JoinPanel(
                    displayName = displayName.ifBlank { "Guest" },
                    hostInput = hostInput,
                    hostPort = hostPort,
                    onHostInputChange = { hostInput = it },
                    isConnecting = isConnecting,
                    nearbyRooms = nearbyRooms,
                    discoveryListening = discoveryListening,
                    discoveryError = discoveryError,
                    onScanQr = { onScanQrJoin(displayName.trim().ifBlank { "Guest" }) },
                    onJoinManual = { onManualJoin(displayName.trim().ifBlank { "Guest" }, hostInput) },
                    onJoinNearby = onJoinNearby
                )
            }

            if (!removedReason.isNullOrBlank()) {
                // Distinct from a network error on purpose: nothing is broken and retrying
                // the same room will just get you removed again.
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(Space.lg),
                        verticalArrangement = Arrangement.spacedBy(Space.xs)
                    ) {
                        Text(
                            text = "Removed from the room",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = removedReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        TextButton(
                            onClick = onDismissRemoved,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("OK", color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
            }

            if (linkProblem != null && linkProblem.severity != LinkDiagnostics.Severity.OK) {
                ErrorState(
                    title = linkProblem.headline,
                    // Keep the OS's own words visible under the verdict: "refused" and
                    // "timed out" are two different causes, and hiding the detail made
                    // them look identical to whoever was holding the phone.
                    body = buildString {
                        append(linkProblem.advice.ifBlank { "Check the Wi-Fi on both phones, then try again." })
                        if (!connectionError.isNullOrBlank()) {
                            append("\n\nDetails: ")
                            append(connectionError)
                        }
                    },
                    retryLabel = if (mode == LobbyMode.Join) "Scan the QR instead" else "Try again",
                    onRetry = if (mode == LobbyMode.Join) {
                        { onScanQrJoin(displayName.trim().ifBlank { "Guest" }) }
                    } else null
                )
            } else if (!connectionError.isNullOrBlank()) {
                ErrorState(
                    title = "Couldn't join that room",
                    body = connectionError
                )
            }

            Spacer(Modifier.height(Space.sm))
            FooterNote()
        }
    }

    if (showSettings) {
        ApiKeysDialog(
            initialKeys = apiKeys,
            keyStatuses = apiKeyStatuses,
            onDismiss = { showSettings = false },
            onSave = { keys ->
                onSaveApiKeys(keys)
                showSettings = false
            }
        )
    }
}

private enum class LobbyMode { Host, Join }

@Composable
private fun LobbyHeader(onOpenSettings: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Mic,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(Modifier.width(Space.md))
            Column {
                Text(
                    text = "OPENKARAOKE",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Sing from your phone. Play on the TV.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        IconButton(onClick = onOpenSettings) {
            Icon(
                imageVector = Icons.Default.Settings,
                contentDescription = "Settings: YouTube keys",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DisplayNameField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= 24) onValueChange(it) },
        label = { Text("Your name") },
        placeholder = { Text("e.g. Alex") },
        supportingText = { Text(hint) },
        singleLine = true,
        shape = RoundedCornerShape(8.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth()
    )
}

/**
 * Host/Join switch.
 *
 * Hand-rolled rather than Material's segmented button so it works on the pinned Compose
 * version, and so the selected state is announced as a radio-group selection to TalkBack
 * (`selectableGroup` + `Role.RadioButton`) instead of being a colour difference.
 */
@Composable
private fun ModeSwitch(selected: LobbyMode, onSelect: (LobbyMode) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
            .padding(Space.xs)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(Space.xs)
    ) {
        ModeTab(
            label = "Host on this phone",
            icon = Icons.Default.Tv,
            active = selected == LobbyMode.Host,
            modifier = Modifier.weight(1f),
            onClick = { onSelect(LobbyMode.Host) }
        )
        ModeTab(
            label = "Join a room",
            icon = Icons.Default.Podcasts,
            active = selected == LobbyMode.Join,
            modifier = Modifier.weight(1f),
            onClick = { onSelect(LobbyMode.Join) }
        )
    }
}

@Composable
private fun ModeTab(
    label: String,
    icon: ImageVector,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val bg = if (active) MaterialTheme.colorScheme.primary else Color.Transparent
    val fg = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .background(bg, RoundedCornerShape(8.dp))
            .selectable(selected = active, onClick = onClick, role = Role.RadioButton)
            .padding(horizontal = Space.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(Space.sm))
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HostPanel(
    localIpAddress: String?,
    /** Port shown in the room-address row: the one this phone will really bind. */
    hostPort: Int,
    apiKeyCount: Int,
    hasPin: Boolean,
    onStartHost: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
        SectionLabel("This phone will be the stage")

        Text(
            text = "Connect this phone to the TV (cable, dongle or mirroring app), then start " +
                "the room. Everyone else joins from this screen and adds songs.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                DetailRow(
                    label = "Room address",
                    value = localIpAddress?.let { "$it:$hostPort" } ?: "No Wi-Fi — guests can't join",
                    mono = true,
                    valueColor = if (localIpAddress != null) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.error
                )
                Hairline()
                DetailRow(
                    label = "YouTube search",
                    value = when (apiKeyCount) {
                        0 -> "Off — links still work"
                        1 -> "1 key"
                        else -> "$apiKeyCount keys, rotating"
                    },
                    valueColor = if (apiKeyCount > 0) StagePalette.Emerald else StagePalette.Amber
                )
                Hairline()
                DetailRow(
                    label = "Master PIN",
                    value = if (hasPin) "Set — guests can unlock controls" else "Not set",
                    valueColor = if (hasPin) StagePalette.Emerald else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (localIpAddress == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(text = "No Wi-Fi", tone = Tone.Wait)
                Spacer(Modifier.width(Space.sm))
                Text(
                    text = "Turn on Wi-Fi before starting, or nobody can join.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        PrimaryAction(
            label = "Start the room",
            onClick = onStartHost,
            icon = {
                Icon(
                    imageVector = Icons.Default.Tv,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
        )
    }
}

@Composable
private fun JoinPanel(
    displayName: String,
    hostInput: String,
    /** Port the manual-join hint names as this phone's default. */
    hostPort: Int,
    onHostInputChange: (String) -> Unit,
    isConnecting: Boolean,
    nearbyRooms: List<DiscoveryPacket.Announcement>,
    discoveryListening: Boolean,
    discoveryError: String?,
    onScanQr: () -> Unit,
    onJoinManual: () -> Unit,
    onJoinNearby: (DiscoveryPacket.Announcement) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
        SectionLabel(
            text = "Rooms on this Wi-Fi",
            trailing = {
                if (discoveryListening) {
                    StatusPill(text = "Scanning", tone = Tone.Neutral)
                }
            }
        )

        if (nearbyRooms.isEmpty()) {
            EmptyState(
                title = when {
                    discoveryError != null -> "Room scanning is unavailable"
                    discoveryListening -> "No rooms announcing yet"
                    else -> "Room scanning is off"
                },
                body = discoveryError ?: "Ask the host to open the stage — the room shows up here within a few " +
                    "seconds. You can also scan the QR code on the TV.",
                icon = {
                    Icon(
                        imageVector = Icons.Default.Wifi,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(26.dp)
                    )
                }
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                nearbyRooms.forEach { room ->
                    NearbyRoomRow(room = room, enabled = !isConnecting, onClick = { onJoinNearby(room) })
                }
            }
        }

        SecondaryAction(
            label = "Scan the QR on the TV",
            onClick = onScanQr,
            enabled = !isConnecting,
            modifier = Modifier.fillMaxWidth(),
            icon = {
                Icon(
                    imageVector = Icons.Default.QrCodeScanner,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
        )

        SectionLabel("Or type the address")
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.sm)
        ) {
            OutlinedTextField(
                value = hostInput,
                onValueChange = onHostInputChange,
                label = { Text("Host address") },
                placeholder = { Text("192.168.1.50") },
                singleLine = true,
                shape = RoundedCornerShape(8.dp),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go
                ),
                keyboardActions = KeyboardActions(onGo = { onJoinManual() }),
                modifier = Modifier.weight(1f)
            )
            PrimaryAction(
                label = if (isConnecting) "Joining…" else "Join",
                onClick = onJoinManual,
                enabled = hostInput.isNotBlank(),
                loading = isConnecting,
                modifier = Modifier.widthIn(min = 96.dp, max = 132.dp)
            )
        }
        Text(
            text = "Port $hostPort unless the host's screen says otherwise.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun NearbyRoomRow(
    room: DiscoveryPacket.Announcement,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .clickable(enabled = enabled, onClick = onClick, role = Role.Button)
                .semantics { contentDescription = "Join ${room.hostName}'s room at ${room.address}" }
                .padding(horizontal = Space.lg, vertical = Space.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = room.hostName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${room.address}:${room.port}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusPill(text = "Join", tone = Tone.Live)
        }
    }
}

@Composable
private fun FooterNote() {
    Text(
        text = "OpenKaraoke plays backing tracks through the official YouTube player. " +
            "Nothing is downloaded or re-hosted.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/**
 * YouTube key management.
 *
 * Two things the old single-field dialog got wrong: it silently overwrote the previous
 * key, and it gave no reason why anyone would want another. Both are fixed here — keys
 * are a list, and the copy explains the daily quota in one sentence.
 */
@Composable
private fun ApiKeysDialog(
    initialKeys: List<String>,
    /** Quota/park state per key, so a dead key is visible instead of mysterious. */
    keyStatuses: List<ApiKeyPool.KeyStatus> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    // Keyed on initialKeys: the dialog outlives individual edits, and without the key a
    // reopening dialog kept showing the list from its first composition forever.
    val keys = remember(initialKeys) { mutableStateListOf<String>().also { it.addAll(initialKeys) } }
    var draft by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(setOf<Int>()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("YouTube search keys") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                Text(
                    text = "Search needs a YouTube Data API v3 key. Each key allows about 100 " +
                        "searches a day, so add two or three for a long night — the app rotates " +
                        "them and parks one that runs out.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (keys.isEmpty()) {
                    Text(
                        text = "No keys yet. Without one, guests can still paste YouTube links.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StagePalette.Amber
                    )
                } else {
                    keys.forEachIndexed { index, key ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${index + 1}. " + if (index in reveal) key else maskKey(key),
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                /* The pool already knows when a key is exhausted or
                                   invalid; hiding that made a working key look identical
                                   to a dead one in this exact dialog. */
                                keyStatuses.getOrNull(index)?.let { status ->
                                    val (label, colour) = when (status.state) {
                                        ApiKeyPool.State.HEALTHY -> "ready" to MaterialTheme.colorScheme.onSurfaceVariant
                                        ApiKeyPool.State.EXHAUSTED -> "out of quota — parked" to StagePalette.Amber
                                        ApiKeyPool.State.INVALID -> "rejected by Google — check it" to MaterialTheme.colorScheme.error
                                    }
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colour
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    reveal = if (index in reveal) reveal - index else reveal + index
                                }
                            ) {
                                Icon(
                                    imageVector = if (index in reveal) Icons.Default.VisibilityOff
                                    else Icons.Default.Visibility,
                                    contentDescription = if (index in reveal) "Hide key ${index + 1}"
                                    else "Show key ${index + 1}",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(onClick = { keys.removeAt(index) }) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Remove key ${index + 1}",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.trim() },
                    label = { Text("Add a key") },
                    placeholder = { Text("AIza…") },
                    singleLine = true,
                    shape = RoundedCornerShape(8.dp),
                    visualTransformation = if (reveal.contains(-1)) VisualTransformation.None
                    else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                if (draft.isNotBlank() && draft !in keys) keys.add(draft)
                                draft = ""
                            },
                            enabled = draft.isNotBlank() && draft !in keys
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Add this key"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Create one at console.cloud.google.com → APIs → YouTube Data API v3.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(keys.toList()) }) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** "AIzaSyB…9fQ2" — enough to tell two keys apart, not enough to use. */
private fun maskKey(key: String): String {
    if (key.length <= 12) return "••••••••"
    return key.take(6) + "…" + key.takeLast(4)
}
