package com.openkaraoke.ui.guest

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.openkaraoke.model.*
import com.openkaraoke.network.HostServer
import com.openkaraoke.ui.components.QrBadge
import com.openkaraoke.ui.theme.OpenKaraokeTheme

/**
 * Guest phone screen with 3 tabs: Songs, Mic, Controls.
 * Portrait layout, bottom tab bar.
 */
@Composable
fun GuestPhoneScreen() {
    OpenKaraokeTheme {
        var selectedTab by remember { mutableIntStateOf(0) }

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            bottomBar = {
                GuestBottomNavigation(selectedTab = selectedTab, onTabSelected = { selectedTab = it })
            }
        ) { padding ->
            when (selectedTab) {
                0 -> SongsTab(modifier = Modifier.padding(padding))
                1 -> MicTab(modifier = Modifier.padding(padding))
                2 -> ControlsTab(modifier = Modifier.padding(padding))
            }
        }
    }
}

/** Songs tab - search bar, results with Add button */
@Composable
fun SongsTab(modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxSize()) {
        TextField(
            value = "",
            onValueChange = {},
            label = { Text(text = "Search songs") },
            leadingIcon = { Icon(imageVector = Icons.Default.Search, contentDescription = null) },
            modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
        )

        Text(
            text = "Results",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize()
        ) {
            items(songs) { song ->
                SongRow(song = song)
            }
        }
    }
}

private val songs = listOf(
    Song("dQw4w9WgXcQ", "Never Gonna Give You Up (Karaoke)", "Karaoke Channel", "https://via.placeholder.com/480x360"),
    Song("j5-yKhDd64s", "Bohemian Rhapsody (Karaoke Version)", "Karaoke Hits", "https://via.placeholder.com/480x360"),
    Song("kffacxfA7G4", "Shape of You - Karaoke", "Sing King Karaoke", "https://via.placeholder.com/480x360")
)

@Composable
private fun SongRow(song: Song) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        ImagePlaceholder(modifier = Modifier.size(56.dp))
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp)
        ) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2
            )
            Text(
                text = song.channel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Button(onClick = {}) {
            Text(text = "Add")
        }
    }
}

@Composable
private fun ImagePlaceholder(modifier: Modifier) {
    Box(
        modifier = modifier.background(Color(0xFF333333))
    )
}

/** Mic tab - big mic button, level meter, clear on/off state */
@Composable
fun MicTab(modifier: Modifier = Modifier) {
    var isMicOn by remember { mutableStateOf(false) }
    val level by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(32.dp))

        // Mic level meter
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Mic level",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(80.dp)
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(12.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Box(
                    modifier = Modifier
                        .width((level * 200).coerceAtMost(200f).dp)
                        .background(if (isMicOn) MaterialTheme.colorScheme.primary else Color.Gray)
                )
            }
        }

        Spacer(modifier = Modifier.height(48.dp))

        // Big mic button - color + icon + words
        val buttonColor = if (isMicOn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        val icon = if (isMicOn) Icons.Default.MicOff else Icons.Default.Mic
        val label = if (isMicOn) "Mic on" else "Mic off"
        val contentDesc = if (isMicOn) "Tap to stop mic" else "Tap to start mic"

        Column(
            modifier = Modifier.size(120.dp)
        ) {
            IconButton(
                onClick = { isMicOn = !isMicOn },
                modifier = Modifier
                    .size(100.dp)
                    .align(Alignment.CenterHorizontally),
                colors = IconButtonDefaults.iconButtonColors(containerColor = buttonColor)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDesc,
                    tint = Color.White
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = if (isMicOn) "Tap to stop mic" else "Tap to start mic",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

/** Controls tab - volume slider, skip, pause, show/hide QR */
@Composable
fun ControlsTab(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val ipAddress by remember { mutableStateOf(HostServer.getHostIpAddress(context) ?: "0.0.0.0") }
    val qrData = "http://$ipAddress:8080/join"
    var isQrVisible by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = "Controls",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(bottom = 16.dp)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Volume",
                style = MaterialTheme.typography.bodyMedium
            )
            Slider(
                value = 0.7f,
                onValueChange = {},
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spaceBetween
        ) {
            Button(onClick = {}, modifier = Modifier.weight(1f).height(56.dp)) {
                Icon(imageVector = Icons.Default.Pause, contentDescription = "Pause")
            }
            Button(onClick = {}, modifier = Modifier.weight(1f).height(56.dp)) {
                Icon(imageVector = Icons.Default.SkipNext, contentDescription = "Skip")
            }
        }
        Spacer(modifier = Modifier.height(16.dp))

        Button(onClick = { isQrVisible = !isQrVisible }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Text(text = if (isQrVisible) "Hide QR" else "Show QR")
        }

        if (isQrVisible) {
            Spacer(modifier = Modifier.height(16.dp))
            QrBadge(data = qrData, sizeDp = 120.dp)
        }
    }
}

/** Bottom tab navigation */
@Composable
private fun GuestBottomNavigation(
    selectedTab: Int,
    onTabSelected: (Int) -> Unit
) {
    NavigationBar(
        modifier = Modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.surface,
        selectedTabIndex = selectedTab,
        elevated = true
    ) {
        NavigationBarItem(
            icon = { Icon(imageVector = Icons.Default.LibraryMusic, contentDescription = "Songs") },
            label = { Text(text = "Songs") },
            selected = selectedTab == 0,
            onClick = { onTabSelected(0) }
        )
        NavigationBarItem(
            icon = { Icon(imageVector = Icons.Default.Mic, contentDescription = "Mic") },
            label = { Text(text = "Mic") },
            selected = selectedTab == 1,
            onClick = { onTabSelected(1) }
        )
        NavigationBarItem(
            icon = { Icon(imageVector = Icons.Default.RemoteControl, contentDescription = "Controls") },
            label = { Text(text = "Controls") },
            selected = selectedTab == 2,
            onClick = { onTabSelected(2) }
        )
    }
}

/** Previews */
@Composable
fun GuestPhoneScreenPreview() {
    GuestPhoneScreen()
}
