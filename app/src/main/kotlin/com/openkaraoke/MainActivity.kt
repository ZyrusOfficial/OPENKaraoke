package com.openkaraoke

import android.Manifest
import android.app.Presentation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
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
import com.openkaraoke.ui.tv.LocalStageScreen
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

/**
 * How the TV picture actually reaches the TV for the current host session.
 *
 * PRESENTATION      — a real secondary display exists; we draw the stage on it via
 *                     the Presentation API and the phone keeps its own UI. Ideal.
 * MIRRORED_STAGE    — no usable secondary display. Wired mirroring dongles (and
 *                     vendor apps like "Mirroring Tool") only duplicate the phone
 *                     framebuffer, so the stage must be drawn fullscreen on the
 *                     phone itself in landscape.
 */
private enum class TvOutputMode {
    PRESENTATION, MIRRORED_STAGE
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
    private var externalDisplayInfo by mutableStateOf("")
    private var tvOutputMode by mutableStateOf(TvOutputMode.MIRRORED_STAGE)
    private var showHostControlsSheet by mutableStateOf(false)

    /**
     * The TV/dongle stretches the phone picture back to 16:9. When true the mirrored
     * stage is pre-squashed to the phone's real panel so the TV geometry is right.
     */
    private var squashForMirror by mutableStateOf(false)

    /**
     * Manual override: render the stage on the phone even when Android reports a
     * secondary display. Needed because some wired dongle setups expose a display
     * that the hardware then ignores, leaving the TV on a plain screen mirror.
     */
    private var forceMirroredStage by mutableStateOf(false)

    /** Human-readable dump of what Android reports for displays — shown in host UI. */
    private var displayDiagnostics by mutableStateOf("")

    /** Last playback failure from the TV stage, surfaced in the host console. */
    private var videoError by mutableStateOf<String?>(null)

    /** True once the current song has been swapped for an alternate backing track. */
    private var fallbackSwapped by mutableStateOf(false)

    /**
     * Consecutive songs that failed to play at all. A dropped connection or a bad
     * network moment can fail several songs in a row; if that keeps up we stop
     * consuming the queue and pause automatic advance, so a flaky signal can never
     * eat through a whole playlist.
     */
    private var consecutiveFailures by mutableStateOf(0)

    /** Set when [consecutiveFailures] hits the limit: no more automatic skipping. */
    private var autoAdvancePaused by mutableStateOf(false)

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

        // Composables declared in onCreate closures capture these values.
        val activity = this
        savedApiKey = AppContainer.getSavedApiKey(this)
        forceMirroredStage = AppContainer.isForceMirroredStage(this)
        squashForMirror = AppContainer.isSquashForMirror(this)
        guestName = AppContainer.getSavedGuestName(this)
        localIpAddress = HostServer.getHostIpAddress(this)
        val lastHost = AppContainer.getLastHost(this)

        setContent {
            OpenKaraokeTheme {
                val hostRoomState by AppContainer.getRoomManager().state.collectAsState()

                val hostConsole: @Composable () -> Unit = {
                    HostPhoneScreen(
                        roomState = hostRoomState,
                        hasExternalTv = hasExternalTv,
                        tvOutputModeLabel = when {
                            hasExternalTv && !forceMirroredStage ->
                                "TV connected — stage is drawn on the TV"
                            hasExternalTv ->
                                "Dongle mirrors the phone screen — stage is drawn on this device"
                            else ->
                                "No secondary display — this dongle mirrors the phone screen"
                        },
                        forceMirroredStage = forceMirroredStage,
                        squashForMirror = squashForMirror,
                        onToggleSquashForMirror = {
                            squashForMirror = !squashForMirror
                            AppContainer.setSquashForMirror(activity, squashForMirror)
                        },
                        onToggleStatus = {
                            val state = AppContainer.getRoomManager().toggleShowStatus()
                            broadcastState(state)
                        },
                        displayDiagnostics = displayDiagnostics,
                        videoError = videoError,
                        autoAdvancePaused = autoAdvancePaused,
                        onResumePlayback = {
                            registerSuccess()
                            val state = AppContainer.getRoomManager().togglePlayPause()
                            broadcastState(state)
                        },
                        onToggleOutputMode = {
                            forceMirroredStage = !forceMirroredStage
                            AppContainer.setForceMirroredStage(activity, forceMirroredStage)
                            tvOutputMode =
                                if (forceMirroredStage || !hasExternalTv) TvOutputMode.MIRRORED_STAGE
                                else TvOutputMode.PRESENTATION
                            if (!forceMirroredStage && hasExternalTv) {
                                displayManager?.let { dm ->
                                    dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
                                        .firstOrNull()
                                        ?.let { showTvPresentation(it) }
                                }
                            }
                            if (forceMirroredStage) dismissTvPresentation()
                            applyOrientationForTvOutput()
                        },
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
                            AppContainer.getAudioPlayer(activity).setVolume(state.volume)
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
                            showHostControlsSheet = false
                            stopHostMode()
                        },
                        onShowStage = { showHostControlsSheet = false }
                    )
                }

                // The stage/controls split and the forced landscape only apply to the
                // mirrored-stage path; Presentation mode leaves the phone portrait.
                // A song that actually starts playing clears the failure budget.
                LaunchedEffect(hostRoomState.playbackFailed, hostRoomState.isPlaying) {
                    if (!hostRoomState.playbackFailed && hostRoomState.isPlaying &&
                        hostRoomState.currentSong != null
                    ) {
                        registerSuccess()
                    }
                }

                // A playback failure belongs to one song; clear it when the song changes.
                val currentVideoId = hostRoomState.currentSong?.videoId
                LaunchedEffect(currentVideoId) {
                    videoError = null
                    fallbackSwapped = false
                }


                LaunchedEffect(tvOutputMode, showHostControlsSheet) {
                    if (appMode == AppMode.HOST) {
                        applyOrientationForTvOutput()
                        syncPresentationVisibility()
                    }
                }

                // Open the host console inside its own dialog window. That window
                // naturally takes focus from the (subdued) main window, and no
                // Presentation is active while the console is up, so Android's rule
                // "no presentation on the display showing the focused task" holds.
                if (appMode == AppMode.HOST && showHostControlsSheet) {
                    Dialog(
                        onDismissRequest = { showHostControlsSheet = false },
                        properties = DialogProperties(usePlatformDefaultWidth = false)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(androidx.compose.ui.graphics.Color.Black)
                        ) {
                            hostConsole()
                        }
                    }
                }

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
                        // The stage stays mounted for the whole host session so the
                        // YouTube WebView is never torn down/reloaded when the console
                        // opens (that would restart the current song).
                        if (tvOutputMode == TvOutputMode.MIRRORED_STAGE) {
                            // No secondary display we can draw on: the phone screen IS the
                            // TV feed (a mirroring dongle / MediaProjection duplicate).
                            // The stage stays mounted underneath so opening the console
                            // never reloads the YouTube player.
                            LocalStageScreen(
                                roomState = hostRoomState,
                                onOpenControls = { showHostControlsSheet = true },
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
                                onVideoEnded = {
                                    val state = AppContainer.getRoomManager().skipOrNext()
                                    broadcastState(state)
                                },
                                onVideoError = { message ->
                                    videoError = message
                                    Log.w(TAG, "Stage video error: $message")
                                },
                                onSongUnplayable = { reason -> handleUnplayableSong(reason) },
                                videoError = videoError,
                                squashForMirror = squashForMirror,
                                onToggleStatus = {
                                    val state = AppContainer.getRoomManager().toggleShowStatus()
                                    broadcastState(state)
                                }
                            )
                        } else {
                            hostConsole()
                        }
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

        showHostControlsSheet = false
        videoError = null
        fallbackSwapped = false
        consecutiveFailures = 0
        autoAdvancePaused = false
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
        showHostControlsSheet = false
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        appMode = AppMode.LOBBY
    }

    /**
     * Keeps the Activity orientation in sync with the TV output path.
     *
     * MIRRORED_STAGE forces landscape: the phone framebuffer is what the dongle
     * sends to the TV, so the TV picture is literally the phone screen. In
     * PRESENTATION mode the stage lives on the TV and the phone stays portrait.
     */
    private fun applyOrientationForTvOutput() {
        // The stage is the phone screen whenever there is no presentation display
        // (or the user forced it). While the console dialog is open the phone shows
        // the console, so let it rotate back to portrait.
        val stageOnPhone = tvOutputMode == TvOutputMode.MIRRORED_STAGE && !showHostControlsSheet
        val target = if (stageOnPhone) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (requestedOrientation != target) {
            requestedOrientation = target
        }
        applyImmersiveMode(stageOnPhone)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Immersive flags get cleared by dialogs / permission prompts / app switches.
        if (appMode == AppMode.HOST && tvOutputMode == TvOutputMode.MIRRORED_STAGE) {
            applyImmersiveMode(hasFocus && !showHostControlsSheet)
        }
    }

    /**
     * In the mirrored-stage path the phone framebuffer is the TV picture, so the
     * status/navigation bars would be mirrored onto the TV too. Hide them while the
     * stage owns the screen and restore them for the host console.
     */
    private fun applyImmersiveMode(enabled: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enabled) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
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
            // Log ALL displays for diagnostics (helps identify dongle behaviour).
            val allDisplays = dm.getDisplays()
            val presentationDisplays = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            Log.i(TAG, "Displays: all=${allDisplays.size}, presentation=${presentationDisplays.size}")
            displayDiagnostics = buildString {
                append("all=${allDisplays.size} presentation=${presentationDisplays.size}")
                allDisplays.forEach { d ->
                    val flagP = (d.flags and Display.FLAG_PRESENTATION) != 0
                    append("\n#${d.displayId} ${d.name} ")
                    append("flags=${d.flags}")
                    append(if (flagP) " PRESENTATION" else "")
                    append(" ${d.mode?.physicalWidth}x${d.mode?.physicalHeight}")
                    Log.i(TAG, "  display id=${d.displayId} name=${d.name} valid=${d.isValid} " +
                        "flags=${d.flags} size=${d.mode?.physicalWidth}x${d.mode?.physicalHeight}")
                }
            }

            // Prefer official presentation displays, but fall back to ANY secondary
            // display. Some wired dongles (USB-C→HDMI / MHL) and OEM skins do not set
            // FLAG_PRESENTATION even though the display is usable for Presentation.
            // See: https://developer.android.com/reference/android/app/Presentation
            // and https://developer.android.com/reference/android/hardware/display/DisplayManager
            val target = presentationDisplays.firstOrNull()
                ?: allDisplays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.isValid }

            if (target != null) {
                hasExternalTv = true
                externalDisplayInfo = "id=${target.displayId} ${target.name} ${target.mode?.physicalWidth}x${target.mode?.physicalHeight}"
                Log.i(TAG, "External TV selected: $externalDisplayInfo")
                // Skip auto-showing on displays the platform will reject anyway.
                val flag = (target.flags and Display.FLAG_PRESENTATION) != 0
                val private = (target.flags and Display.FLAG_PRIVATE) != 0
                if (tvPresentation?.display?.displayId != target.displayId && !private) {
                    Log.i(TAG, "Target display flagPresentation=$flag flagPrivate=$private")
                    showTvPresentation(target)
                }
            } else {
                hasExternalTv = false
                externalDisplayInfo = ""
                Log.i(TAG, "No external display found — using mirrored-stage fallback")
                dismissTvPresentation()
            }

            // Presentation only counts as the TV path if a usable secondary display
            // exists. Wired dongles expose nothing for us to draw on, so we fall back
            // to rendering the stage on the phone.
            tvOutputMode = if (!forceMirroredStage && hasExternalTv && !showHostControlsSheet) {
                TvOutputMode.PRESENTATION
            } else {
                TvOutputMode.MIRRORED_STAGE
            }
            if (forceMirroredStage) {
                // Keep the phone-rendered stage; don't draw a presentation on top of it.
                dismissTvPresentation()
            }
            if (showHostControlsSheet) {
                // Presentation is not allowed while the host console owns the
                // foreground: Android dismisses it (and can throw). Re-shown when the
                // console closes by syncPresentationVisibility().
                dismissTvPresentation()
            }
            Log.i(TAG, "TV output mode = $tvOutputMode")
            applyOrientationForTvOutput()
        }

        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {
                Log.i(TAG, "onDisplayAdded id=$displayId")
                refreshPresentation()
            }
            override fun onDisplayRemoved(displayId: Int) {
                Log.i(TAG, "onDisplayRemoved id=$displayId")
                refreshPresentation()
            }
            override fun onDisplayChanged(displayId: Int) {
                Log.i(TAG, "onDisplayChanged id=$displayId")
                refreshPresentation()
            }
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
        externalDisplayInfo = ""
        tvOutputMode = TvOutputMode.MIRRORED_STAGE
        dismissTvPresentation()
    }

    private fun showTvPresentation(display: Display) {
        dismissTvPresentation()
        try {
            tvPresentation = TvPresentation(
                outerActivity = this,
                display = display,
                roomStateFlow = AppContainer.getRoomManager().state,
                onVideoEnded = {
                    val state = AppContainer.getRoomManager().skipOrNext()
                    broadcastState(state)
                }
            ).apply { show() }
            Log.i(TAG, "TvPresentation shown on display ${display.displayId}")
        } catch (e: WindowManager.InvalidDisplayException) {
            // Display was removed, is private, or is not a public presentation
            // display (Android 11+ blocks TYPE_PRESENTATION on those).
            Log.w(TAG, "InvalidDisplayException showing presentation: ${e.message}", e)
            tvPresentation = null
            hasExternalTv = false
            tvOutputMode = TvOutputMode.MIRRORED_STAGE
            applyOrientationForTvOutput()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show TvPresentation", e)
            tvPresentation = null
            hasExternalTv = false
            tvOutputMode = TvOutputMode.MIRRORED_STAGE
            applyOrientationForTvOutput()
        }
    }

    /**
     * Shows the presentation again after the host console closes, or dismisses it
     * while the console is open (Android forbids a presentation on the display that
     * hosts the focused task).
     */
    private fun syncPresentationVisibility() {
        if (forceMirroredStage) {
            dismissTvPresentation()
            return
        }
        if (showHostControlsSheet || appMode != AppMode.HOST) {
            dismissTvPresentation()
            return
        }
        val dm = displayManager ?: return
        val target = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).firstOrNull()
            ?: dm.getDisplays().firstOrNull {
                it.displayId != Display.DEFAULT_DISPLAY && it.isValid &&
                    (it.flags and Display.FLAG_PRIVATE) == 0
            }
            ?: return
        if (tvPresentation?.display?.displayId != target.displayId) {
            showTvPresentation(target)
        }
    }

    private fun dismissTvPresentation() {
        try {
            tvPresentation?.dismiss()
        } catch (_: Exception) {
            // Already dismissed / window gone — ignore.
        }
        tvPresentation = null
    }

    /**
     * Called when every rendering mode in the player failed for the current video.
     *
     * Fallback ladder:
     * 1. swap the song for an alternate backing track of the same tune (YouTube
     *    search, different video), at most once per song,
     * 2. otherwise mark it unplayable so the TV shows a static message and the host
     *    can skip — an unattended room keeps moving instead of staring at black.
     */
    private fun handleUnplayableSong(reason: String) {
        val rm = AppContainer.getRoomManager()
        val song = rm.state.value.currentSong ?: return
        videoError = reason

        if (autoAdvancePaused) {
            // We already decided the queue must not be consumed automatically.
            // Flag the song so the host sees it, but do not touch the queue.
            Log.w(TAG, "Auto-advance paused; holding on ${song.videoId} ($reason)")
            val held = rm.markCurrentSongFailed()
            broadcastState(held)
            return
        }

        if (!fallbackSwapped) {
            fallbackSwapped = true
            lifecycleScope.launch {
                val api = AppContainer.getYouTubeApi(applicationContext)
                val alternatives = runCatching { api.findFallbacks(song) }.getOrDefault(emptyList())
                withContext(Dispatchers.Main) {
                    val next = alternatives.firstOrNull()
                    if (next != null) {
                        Log.i(TAG, "Falling back to alternate video ${next.videoId} for ${song.videoId}")
                        val state = rm.replaceCurrentSong(
                            song.copy(
                                videoId = next.videoId,
                                title = next.title.ifBlank { song.title },
                                channel = next.channel.ifBlank { song.channel },
                                thumbnailUrl = next.thumbnailUrl.ifBlank { song.thumbnailUrl },
                                fallbackAttempt = song.fallbackAttempt + 1
                            )
                        )
                        videoError = null
                        broadcastState(state)
                    } else {
                        registerFailure()
                        val state = rm.markCurrentSongFailed()
                        broadcastState(state)
                    }
                }
            }
            return
        }

        registerFailure()
        val state = rm.markCurrentSongFailed()
        broadcastState(state)
    }

    /**
     * Counts a song that could not be played. After [MAX_CONSECUTIVE_FAILURES] in a
     * row we stop skipping automatically — the most likely cause is the network or
     * YouTube being down, and silently consuming the queue would destroy the night.
     */
    private fun registerFailure() {
        consecutiveFailures += 1
        if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
            autoAdvancePaused = true
            Log.w(
                TAG,
                "$consecutiveFailures songs failed in a row — pausing automatic skipping. " +
                    "Check the connection, then use Resume to continue."
            )
        }
    }

    /** Called when a song actually starts playing, or when the host resumes manually. */
    private fun registerSuccess() {
        consecutiveFailures = 0
        autoAdvancePaused = false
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

    override fun onBackPressed() {
        // While the stage owns the phone screen in mirrored mode, Back should
        // return to the host controls instead of leaving the room.
        if (appMode == AppMode.HOST && showHostControlsSheet) {
            showHostControlsSheet = false
            return
        }
        if (appMode == AppMode.HOST && tvOutputMode == TvOutputMode.MIRRORED_STAGE) {
            showHostControlsSheet = true
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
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
        private const val TAG = "OpenKaraoke"

        /**
         * How many songs may fail back-to-back before automatic skipping stops.
         * Three allows one genuinely broken video plus a fallback miss, while still
         * catching a dead connection long before the queue is consumed.
         */
        private const val MAX_CONSECUTIVE_FAILURES = 3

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
 *
 * Key details (see https://developer.android.com/reference/android/app/Presentation):
 * - Presentation is a Dialog bound to a specific [Display]. It must be created with
 *   the display's own [Context] for correct metrics/density.
 * - ComposeView outside an Activity needs ViewTree owners installed on the WINDOW ROOT
 *   (the decor/content root), not just on the ComposeView itself. The window recomposer
 *   resolves owners from the root view. Missing owners → black screen or
 *   "ViewTreeLifecycleOwner not found" crash.
 * - The Presentation window must be opaque + hardware-accelerated, otherwise WebView
 *   video renders black (audio only). See YouTubePlayerView for the WebView side.
 */
class TvPresentation(
    private val outerActivity: ComponentActivity,
    display: Display,
    private val roomStateFlow: StateFlow<RoomState>,
    private val onVideoEnded: () -> Unit
) : Presentation(outerActivity, display) {

    private var composeView: ComposeView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // Must be requested before any content is attached to the window.
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)

        // Fullscreen, keep screen on, opaque black background. Without an opaque
        // background the window can appear greyed/transparent when Compose content
        // hasn't laid out yet.
        window?.let { w ->
            w.setBackgroundDrawableResource(android.R.color.black)
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            w.setFormat(PixelFormat.OPAQUE)
        }

        // Window root: FrameLayout becomes the content view root.
        // Install ALL THREE ViewTree owners here (lifecycle, saved-state, viewmodel).
        // Compose resolves the window recomposer from this root.
        val frameLayout = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            setViewTreeLifecycleOwner(outerActivity as LifecycleOwner)
            setViewTreeSavedStateRegistryOwner(outerActivity as SavedStateRegistryOwner)
            setViewTreeViewModelStoreOwner(outerActivity as ViewModelStoreOwner)
        }

        val cv = ComposeView(context).apply {
            setBackgroundColor(Color.BLACK)
            // Also set on the ComposeView itself for safety (older Compose versions
            // resolve from the view rather than the root).
            setViewTreeLifecycleOwner(outerActivity)
            setViewTreeSavedStateRegistryOwner(outerActivity)
            setViewTreeViewModelStoreOwner(outerActivity)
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

    override fun onStart() {
        super.onStart()
        Log.i("OpenKaraoke", "TvPresentation onStart display=${display.displayId}")
    }

    override fun onStop() {
        // Do NOT dispose the composition here: Dialog.onStop also fires when the
        // activity is merely backgrounded, and disposing would leave a frozen/blank
        // image on the TV after resuming. The ComposeView's default strategy tears
        // the composition down when the window view is actually detached.
        Log.i("OpenKaraoke", "TvPresentation onStop display=${display.displayId}")
        super.onStop()
    }
}
