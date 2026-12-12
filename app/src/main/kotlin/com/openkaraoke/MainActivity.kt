package com.openkaraoke

import android.Manifest
import android.app.Presentation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.openkaraoke.audio.AudioPlaybackService
import com.openkaraoke.di.AppContainer
import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import com.openkaraoke.model.RoomState
import com.openkaraoke.model.Song
import com.openkaraoke.network.GuestClient
import com.openkaraoke.network.HostServer
import com.openkaraoke.ui.guest.GuestPhoneScreen
import com.openkaraoke.ui.host.HostPhoneScreen
import com.openkaraoke.ui.lobby.LobbyScreen
import com.openkaraoke.ui.theme.OpenKaraokeTheme
import com.openkaraoke.ui.tv.TvScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.UUID

private enum class AppMode {
    LOBBY, HOST, GUEST
}

class MainActivity : ComponentActivity() {

    private var appMode by mutableStateOf(AppMode.LOBBY)

    // Shared UI state
    private var localIpAddress by mutableStateOf<String?>(null)
    private var savedApiKey by mutableStateOf("")
    private var guestId: String = UUID.randomUUID().toString()
    private var guestName by mutableStateOf("Guest")

    // Host state
    private var hostServer: HostServer? = null
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var tvPresentation: TvPresentation? = null
    private var hasExternalTv by mutableStateOf(false)

    // Guest state
    private var guestClient: GuestClient? = null
    private var guestRoomState by mutableStateOf(RoomState(roomId = "----"))
    private var connectedHostDisplay by mutableStateOf("")
    private var isConnectingGuest by mutableStateOf(false)
    private var connectionError by mutableStateOf<String?>(null)
    private var pendingGuestNameForScan: String = "Guest"

    // Search state (used by both Host and Guest)
    private var searchQuery by mutableStateOf("")
    private var searchResults by mutableStateOf<List<Song>>(emptyList())
    private var isSearching by mutableStateOf(false)
    private var searchError by mutableStateOf<String?>(null)
    private var activeSearchRequestId: String? = null

    // Mic state (Guest)
    private var isMicOn by mutableStateOf(false)
    private var micLevel by mutableFloatStateOf(0f)
    private var micError by mutableStateOf<String?>(null)

    private val requestMicPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            micError = null
            enableMicStreaming()
        } else {
            micError = "Microphone permission is required to sing."
        }
    }

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Foreground service runs regardless, notification shown if granted
    }

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (!contents.isNullOrBlank()) {
            connectAsGuest(pendingGuestNameForScan, contents)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        savedApiKey = AppContainer.getSavedApiKey(this)
        guestName = AppContainer.getSavedGuestName(this)
        localIpAddress = HostServer.getHostIpAddress(this)
        val lastHost = AppContainer.getLastHost(this)

        setContent {
            OpenKaraokeTheme {
                val hostRoomState by AppContainer.getRoomManager().state.collectAsState()

                when (appMode) {
                    AppMode.LOBBY -> {
                        LobbyScreen(
                            localIpAddress = localIpAddress,
                            initialGuestName = guestName,
                            initialHostAddress = lastHost,
                            hasApiKey = savedApiKey.isNotBlank(),
                            savedApiKey = savedApiKey,
                            isConnecting = isConnectingGuest,
                            connectionError = connectionError,
                            onSaveApiKey = { key ->
                                AppContainer.saveApiKey(this, key)
                                savedApiKey = AppContainer.getSavedApiKey(this)
                            },
                            onStartHost = { name ->
                                AppContainer.saveGuestName(this, name)
                                guestName = name
                                startHostMode()
                            },
                            onScanQrJoin = { name ->
                                AppContainer.saveGuestName(this, name)
                                guestName = name
                                pendingGuestNameForScan = name
                                connectionError = null
                                launchQrScanner()
                            },
                            onManualJoin = { name, input ->
                                AppContainer.saveGuestName(this, name)
                                guestName = name
                                connectAsGuest(name, input)
                            }
                        )
                    }

                    AppMode.HOST -> {
                        HostPhoneScreen(
                            roomState = hostRoomState,
                            hasExternalTv = hasExternalTv,
                            searchQuery = searchQuery,
                            onSearchQueryChange = { searchQuery = it },
                            searchResults = searchResults,
                            isSearching = isSearching,
                            searchError = searchError,
                            onSearchSongs = { query -> performHostSearch(query) },
                            onAddSong = { song ->
                                val state = AppContainer.getRoomManager().addSong(song, guestName)
                                broadcastState(state)
                            },
                            onToggleQr = {
                                val state = AppContainer.getRoomManager().toggleQrVisible()
                                broadcastState(state)
                            },
                            onPlayPause = {
                                val state = AppContainer.getRoomManager().togglePlayPause()
                                broadcastState(state)
                            },
                            onSkip = {
                                val state = AppContainer.getRoomManager().skipOrNext()
                                broadcastState(state)
                            },
                            onVolumeChanged = { level ->
                                val state = AppContainer.getRoomManager().setVolume(level)
                                AppContainer.getAudioPlayer(this).setVolume(state.volume)
                                broadcastState(state)
                            },
                            onRemoveSong = { pos ->
                                val state = AppContainer.getRoomManager().removeSong(pos)
                                broadcastState(state)
                            },
                            onMoveSongUp = { pos ->
                                val state = AppContainer.getRoomManager().moveSongUp(pos)
                                broadcastState(state)
                            },
                            onVideoEnded = {
                                val state = AppContainer.getRoomManager().skipOrNext()
                                broadcastState(state)
                            },
                            onLeaveRoom = {
                                stopHostMode()
                            }
                        )
                    }

                    AppMode.GUEST -> {
                        GuestPhoneScreen(
                            roomState = guestRoomState,
                            guestName = guestName,
                            hostAddress = connectedHostDisplay,
                            searchQuery = searchQuery,
                            onSearchQueryChange = { searchQuery = it },
                            searchResults = searchResults,
                            isSearching = isSearching,
                            searchError = searchError,
                            isMicOn = isMicOn,
                            micLevel = micLevel,
                            micError = micError,
                            onSearchSongs = { query -> performGuestSearch(query) },
                            onAddSong = { song ->
                                guestClient?.send(ClientToHost.AddSong(song, guestId))
                            },
                            onToggleMic = { toggleGuestMic() },
                            onPlayPause = {
                                guestClient?.send(ClientToHost.PlayPause(guestId))
                            },
                            onSkip = {
                                guestClient?.send(ClientToHost.Skip(guestId))
                            },
                            onVolumeChanged = { level ->
                                guestRoomState = guestRoomState.copy(volume = level.coerceIn(0f, 1f))
                                guestClient?.send(ClientToHost.SetVolume(level, guestId))
                            },
                            onLeaveRoom = {
                                disconnectGuest()
                            }
                        )
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Host Mode
    // -------------------------------------------------------------------------

    private fun startHostMode() {
        clearSearchState()
        val ip = HostServer.getHostIpAddress(this) ?: "0.0.0.0"
        localIpAddress = ip

        val roomManager = AppContainer.getRoomManager()
        roomManager.reset()
        roomManager.updateHostInfo(
            hostIp = ip,
            hostPort = 8080,
            hasYouTubeApiKey = AppContainer.getYouTubeApi(this).hasKey()
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val serviceIntent = Intent(this, AudioPlaybackService::class.java)
        ContextCompat.startForegroundService(this, serviceIntent)

        val server = HostServer(
            context = applicationContext,
            port = 8080,
            onClientMessage = { clientId, message -> handleHostClientMessage(clientId, message) },
            onMicAudio = { _, pcm ->
                AppContainer.getAudioPlayer(applicationContext).writeFrame(pcm)
            },
            onClientConnected = { _ -> },
            onClientDisconnected = { clientId ->
                val updated = roomManager.disconnectClient(clientId)
                if (updated != null) {
                    broadcastState(updated)
                }
            }
        )
        hostServer = server
        server.start()

        setupExternalDisplays()
        appMode = AppMode.HOST
    }

    private fun stopHostMode() {
        teardownExternalDisplays()
        hostServer?.stop()
        hostServer = null
        stopService(Intent(this, AudioPlaybackService::class.java))
        AppContainer.getRoomManager().reset()
        clearSearchState()
        appMode = AppMode.LOBBY
    }

    private fun handleHostClientMessage(clientId: String, message: ClientToHost) {
        val rm = AppContainer.getRoomManager()
        when (message) {
            is ClientToHost.Join -> {
                val state = rm.joinGuest(clientId, message.guestId, message.guestName)
                hostServer?.sendToClient(clientId, HostToClient.Joined(message.guestId, state))
                broadcastState(state)
            }
            is ClientToHost.Leave -> {
                val state = rm.leaveGuest(message.guestId)
                broadcastState(state)
            }
            is ClientToHost.AddSong -> {
                val senderName = rm.guestNameFor(message.guestId)
                val state = rm.addSong(message.song, senderName)
                broadcastState(state)
            }
            is ClientToHost.RemoveSong -> {
                val state = rm.removeSong(message.position)
                broadcastState(state)
            }
            is ClientToHost.MoveSong -> {
                val state = rm.moveSong(message.fromPosition, message.toPosition)
                broadcastState(state)
            }
            is ClientToHost.PlayPause -> {
                val state = rm.togglePlayPause()
                broadcastState(state)
            }
            is ClientToHost.Skip -> {
                val state = rm.skipOrNext()
                broadcastState(state)
            }
            is ClientToHost.SetVolume -> {
                val state = rm.setVolume(message.level)
                AppContainer.getAudioPlayer(applicationContext).setVolume(state.volume)
                broadcastState(state)
            }
            is ClientToHost.MicToggle -> {
                val state = rm.setMicState(message.guestId, message.isOn)
                broadcastState(state)
            }
            is ClientToHost.MicAudio -> {
                AppContainer.getAudioPlayer(applicationContext).writeFrame(message.data)
            }
            is ClientToHost.RequestQr -> {
                val state = rm.setQrVisible(true)
                broadcastState(state)
            }
            is ClientToHost.SearchSongs -> {
                lifecycleScope.launch {
                    val result = runCatching {
                        val api = AppContainer.getYouTubeApi(applicationContext)
                        api.search(message.query).map { it.toSong() }
                    }
                    result.fold(
                        onSuccess = { songs ->
                            hostServer?.sendToClient(
                                clientId,
                                HostToClient.SearchResults(message.requestId, songs)
                            )
                        },
                        onFailure = { err ->
                            hostServer?.sendToClient(
                                clientId,
                                HostToClient.SearchResults(
                                    message.requestId,
                                    emptyList(),
                                    err.message ?: "Search failed"
                                )
                            )
                        }
                    )
                }
            }
        }
    }

    private fun broadcastState(state: RoomState) {
        hostServer?.broadcast(HostToClient.RoomStateUpdate(state))
    }

    private fun setupExternalDisplays() {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        displayManager = dm

        val refreshPresentation = {
            val displays = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            val target = displays.firstOrNull()
            if (target != null) {
                hasExternalTv = true
                if (tvPresentation?.display?.displayId != target.displayId) {
                    showTvPresentation(target)
                }
            } else {
                hasExternalTv = false
                dismissTvPresentation()
            }
        }

        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = refreshPresentation()
            override fun onDisplayRemoved(displayId: Int) = refreshPresentation()
            override fun onDisplayChanged(displayId: Int) = refreshPresentation()
        }
        displayListener = listener
        dm.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        refreshPresentation()
    }

    private fun teardownExternalDisplays() {
        displayListener?.let { listener ->
            displayManager?.unregisterDisplayListener(listener)
        }
        displayListener = null
        displayManager = null
        hasExternalTv = false
        dismissTvPresentation()
    }

    private fun showTvPresentation(display: Display) {
        dismissTvPresentation()
        tvPresentation = TvPresentation(
            outerActivity = this,
            display = display,
            roomStateFlow = AppContainer.getRoomManager().state,
            onVideoEnded = {
                val state = AppContainer.getRoomManager().skipOrNext()
                broadcastState(state)
            }
        ).apply { show() }
    }

    private fun dismissTvPresentation() {
        tvPresentation?.dismiss()
        tvPresentation = null
    }

    private fun performHostSearch(query: String) {
        if (query.isBlank()) return
        isSearching = true
        searchError = null
        lifecycleScope.launch {
            val res = runCatching {
                AppContainer.getYouTubeApi(applicationContext).search(query).map { it.toSong() }
            }
            withContext(Dispatchers.Main) {
                isSearching = false
                res.fold(
                    onSuccess = { searchResults = it },
                    onFailure = { searchError = it.message ?: "Search failed" }
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // Guest Mode
    // -------------------------------------------------------------------------

    private fun launchQrScanner() {
        val options = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Scan the QR code on the TV screen")
            setBeepEnabled(false)
            setOrientationLocked(false)
        }
        qrScanLauncher.launch(options)
    }

    private fun connectAsGuest(name: String, rawHostInput: String) {
        val parsed = parseHostAddress(rawHostInput)
        if (parsed == null) {
            connectionError = "Invalid host address. Expected e.g. 192.168.1.50:8080"
            return
        }
        val (hostIp, port) = parsed
        AppContainer.saveLastHost(this, "$hostIp:$port")
        clearSearchState()
        connectionError = null
        isConnectingGuest = true
        connectedHostDisplay = "$hostIp:$port"

        guestClient?.disconnect()
        val client = GuestClient(
            hostAddress = hostIp,
            port = port,
            onConnected = {
                isConnectingGuest = false
                appMode = AppMode.GUEST
                guestClient?.send(ClientToHost.Join(name.ifBlank { "Guest" }, guestId))
            },
            onServerMessage = { msg ->
                when (msg) {
                    is HostToClient.Joined -> {
                        guestRoomState = msg.roomState
                    }
                    is HostToClient.RoomStateUpdate -> {
                        guestRoomState = msg.roomState
                    }
                    is HostToClient.SearchResults -> {
                        if (msg.requestId == activeSearchRequestId) {
                            isSearching = false
                            searchResults = msg.songs
                            searchError = msg.error
                        }
                    }
                    is HostToClient.Error -> {
                        searchError = msg.message
                    }
                    is HostToClient.SongAdded -> Unit
                    is HostToClient.AudioConfig -> Unit
                }
            },
            onDisconnected = { reason ->
                isConnectingGuest = false
                disableMicStreaming(notifyHost = false)
                if (appMode == AppMode.GUEST) {
                    appMode = AppMode.LOBBY
                    connectionError = reason ?: "Disconnected from host"
                } else if (!reason.isNullOrBlank()) {
                    connectionError = reason
                }
            }
        )
        guestClient = client
        client.connect()
    }

    private fun disconnectGuest() {
        disableMicStreaming(notifyHost = true)
        guestClient?.send(ClientToHost.Leave(guestId))
        guestClient?.disconnect()
        guestClient = null
        clearSearchState()
        appMode = AppMode.LOBBY
    }

    private fun performGuestSearch(query: String) {
        if (query.isBlank()) return
        isSearching = true
        searchError = null

        val localApi = AppContainer.getYouTubeApi(applicationContext)
        // Direct YouTube URL/ID or local key can resolve immediately without round-tripping
        if (com.openkaraoke.youtube.YouTubeApi.extractVideoId(query) != null || localApi.hasKey()) {
            lifecycleScope.launch {
                val res = runCatching { localApi.search(query).map { it.toSong() } }
                withContext(Dispatchers.Main) {
                    isSearching = false
                    res.fold(
                        onSuccess = { searchResults = it },
                        onFailure = { searchError = it.message ?: "Search failed" }
                    )
                }
            }
            return
        }

        val reqId = UUID.randomUUID().toString()
        activeSearchRequestId = reqId
        guestClient?.send(ClientToHost.SearchSongs(query, reqId, guestId))
    }

    private fun toggleGuestMic() {
        if (isMicOn) {
            disableMicStreaming(notifyHost = true)
            return
        }
        val hasPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            enableMicStreaming()
        } else {
            requestMicPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun enableMicStreaming() {
        val streamer = AppContainer.getMicStreamer()
        streamer.onAudioFrame = { pcm ->
            guestClient?.sendAudio(pcm)
        }
        streamer.onAudioLevel = { level ->
            runOnUiThread { micLevel = level }
        }
        val started = streamer.start()
        if (started) {
            isMicOn = true
            micError = null
            guestClient?.send(ClientToHost.MicToggle(true, guestId))
        } else {
            isMicOn = false
            micError = "Could not initialize microphone."
        }
    }

    private fun disableMicStreaming(notifyHost: Boolean) {
        AppContainer.getMicStreamer().apply {
            onAudioFrame = null
            onAudioLevel = null
            stop()
        }
        if (isMicOn && notifyHost) {
            guestClient?.send(ClientToHost.MicToggle(false, guestId))
        }
        isMicOn = false
        micLevel = 0f
    }

    private fun clearSearchState() {
        searchQuery = ""
        searchResults = emptyList()
        isSearching = false
        searchError = null
        activeSearchRequestId = null
    }

    override fun onDestroy() {
        if (appMode == AppMode.HOST) {
            stopHostMode()
        } else if (appMode == AppMode.GUEST) {
            disconnectGuest()
        }
        AppContainer.shutdown()
        super.onDestroy()
    }

    companion object {
        fun parseHostAddress(input: String): Pair<String, Int>? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null
            return try {
                if (trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true)
                ) {
                    val uri = URI(trimmed)
                    val host = uri.host ?: return null
                    val port = if (uri.port > 0) uri.port else 8080
                    host to port
                } else if (trimmed.contains(":")) {
                    val parts = trimmed.split(":")
                    val host = parts[0].trim()
                    val port = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 8080
                    if (host.isEmpty()) null else host to port
                } else {
                    trimmed to 8080
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}

/**
 * Presentation shown on the external TV display via Android Presentation API.
 * Attaches the parent Activity's LifecycleOwner and SavedStateRegistryOwner so
 * ComposeView renders cleanly on Android 9 through Android 16.
 */
class TvPresentation(
    private val outerActivity: ComponentActivity,
    display: Display,
    private val roomStateFlow: StateFlow<RoomState>,
    private val onVideoEnded: () -> Unit
) : Presentation(outerActivity, display) {

    private var composeView: ComposeView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val frameLayout = FrameLayout(context)
        frameLayout.setViewTreeLifecycleOwner(outerActivity as LifecycleOwner)
        frameLayout.setViewTreeSavedStateRegistryOwner(outerActivity as SavedStateRegistryOwner)

        val cv = ComposeView(context).apply {
            setViewTreeLifecycleOwner(outerActivity)
            setViewTreeSavedStateRegistryOwner(outerActivity)
            setContent {
                val roomState by roomStateFlow.collectAsState()
                TvScreen(
                    roomState = roomState,
                    showQr = roomState.qrVisible,
                    enablePlayer = true,
                    onVideoEnded = onVideoEnded
                )
            }
        }
        composeView = cv
        frameLayout.addView(
            cv,
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        setContentView(frameLayout)
    }

    override fun onStop() {
        composeView?.disposeComposition()
        composeView = null
        super.onStop()
    }
}
