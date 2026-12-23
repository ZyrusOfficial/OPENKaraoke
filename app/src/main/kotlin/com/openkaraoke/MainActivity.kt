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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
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
import com.openkaraoke.audio.EchoSuppressor
import com.openkaraoke.audio.MicCodec
import com.openkaraoke.audio.MicEchoGate
import com.openkaraoke.audio.MicGain
import com.openkaraoke.audio.MicLinkController
import com.openkaraoke.audio.MicStreamer
import com.openkaraoke.catalog.LocalCatalogPlayer
import com.openkaraoke.catalog.LocalCatalogRanker
import com.openkaraoke.catalog.LocalSongRef
import com.openkaraoke.network.NetworkProtocol
import com.openkaraoke.di.AppContainer
import com.openkaraoke.model.ClientToHost
import com.openkaraoke.model.HostToClient
import com.openkaraoke.model.RoomState
import com.openkaraoke.model.Song
import com.openkaraoke.network.DiscoveryPacket
import com.openkaraoke.network.GuestClient
import com.openkaraoke.network.HostAddress
import com.openkaraoke.network.HostServer
import com.openkaraoke.network.LinkDiagnostics
import com.openkaraoke.network.RoomDiscovery
import com.openkaraoke.room.RoomManager
import com.openkaraoke.security.MasterControl
import com.openkaraoke.security.MasterSearchPolicy
import com.openkaraoke.security.PinStore
import com.openkaraoke.security.PinVault
import com.openkaraoke.synth.LyricsTimeline
import com.openkaraoke.ui.components.Tone
import com.openkaraoke.ui.security.MasterControlScreen
import com.openkaraoke.ui.security.PinOnboardingScreen
import com.openkaraoke.ui.theme.ProvideWindowSize
import com.openkaraoke.ui.theme.StagePalette
import com.openkaraoke.ui.guest.GuestPhoneScreen
import com.openkaraoke.ui.host.HostPhoneScreen
import com.openkaraoke.ui.lobby.LobbyScreen
import com.openkaraoke.ui.theme.OpenKaraokeTheme
import com.openkaraoke.ui.tv.LocalStageScreen
import com.openkaraoke.ui.tv.TvScreen
import com.openkaraoke.youtube.ApiKeyPool
import com.openkaraoke.youtube.QuotaInventory
import com.openkaraoke.youtube.SearchRouter
import com.openkaraoke.youtube.YouTubeApi
import com.openkaraoke.model.YouTubeQuota
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.withContext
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
    private var savedApiKeys by mutableStateOf<List<String>>(emptyList())
    private var guestId: String = UUID.randomUUID().toString()
    private var guestName by mutableStateOf("Guest")

    // Host state
    private var hostServer: HostServer? = null
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var tvPresentation: TvPresentation? = null
    private var hasExternalTv by mutableStateOf(false)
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

    /** Random per-session token carried in the join QR, used to route guests. */
    private var roomToken: String = ""
    /**
     * The token this phone used to *join* a room as a guest. Kept apart from [roomToken]
     * (the host's own token): enableMicStreaming re-Joins over the wire, and sending the
     * host's stale token from a phone that used to host gets the Join bounced with
     * "different room" — or worse, ejects a phone that had hosted earlier.
     */
    private var guestRoomToken: String = ""

    // --- networking reliability -------------------------------------------------
    /** The port the server actually bound (may differ from 8080 when it was taken). */
    private var boundHostPort: Int = HostServer.DEFAULT_PORT
    /** UDP beacon: announces the room while hosting, listens for one while joining. */
    private val discovery = RoomDiscovery()
    /** Rooms heard on the LAN, for the "connect automatically" list. */
    private var nearbyRooms by mutableStateOf<List<DiscoveryPacket.Announcement>>(emptyList())
    /** Plain-language reason the last join attempt failed. */
    private var linkProblem by mutableStateOf<LinkDiagnostics.Verdict?>(null)
    /** Round-trip time to the host, 0 until measured. */
    private var guestRttMs by mutableStateOf(0L)

    // --- PIN + master control ---------------------------------------------------
    private lateinit var pinStore: PinStore
    private val masterControl = MasterControl()
    /** True when the first-launch PIN screen has to run. */
    private var needsPinOnboarding by mutableStateOf(false)
    /** True while the host is editing the PIN in settings. */
    private var showPinEditor by mutableStateOf(false)
    /** Message shown to a guest after a master-control attempt. */
    private var masterMessage by mutableStateOf<String?>(null)
    /** Tone for [masterMessage]: Good for grants, Bad for denials/transport errors. */
    private var masterMessageTone by mutableStateOf(Tone.Good)
    private var masterDeniedRetryMs by mutableStateOf(0L)
    /** True when this guest currently holds master control. */
    private var hasMasterControl by mutableStateOf(false)
    /** Guest-side sheet asking for the host PIN. */
    private var showMasterSheet by mutableStateOf(false)
    /** Master preference: spend this phone's own YouTube keys instead of the host's. */
    private var masterUsesOwnKeys by mutableStateOf(false)
    /** One-line explanation of where the last search ran, shown under the field. */
    private var searchRouteNote by mutableStateOf("")
    /** How many keys the host said it used, for the note above. */
    private var hostKeyCount by mutableStateOf(0)
    /** Pending "remove this guest?" confirmation: id to name. */
    private var kickTarget by mutableStateOf<Pair<String, String>?>(null)
    /** Set when this guest was removed by the host/master; shown once in the lobby. */
    private var wasRemovedReason by mutableStateOf<String?>(null)

    /** Name of the guest who asked the host to move on, cleared when it is actioned. */
    private var pendingNextRequester by mutableStateOf<String?>(null)
    /**
     * Id behind [pendingNextRequester]. Clearing by name alone wrongly keeps (or wrongly
     * clears) priority when two guests share a display name.
     */
    private var pendingNextRequesterId: String? = null

    // Guest state
    private var guestClient: GuestClient? = null
    /**
     * Bumped whenever a new guest session starts or the old one is torn down. Callbacks
     * from a superseded [GuestClient] capture their generation and no-op when it has moved
     * on — otherwise a late onDisconnected from the old socket stomps the new session's
     * state (appMode back to LOBBY, mic force-stopped) while it is still connecting.
     */
    private var guestGeneration: Int = 0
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
    /** Sequence for host-mode searches (no wire id to compare against). */
    private var hostSearchSeq: Int = 0
    /**
     * Last SearchSongs timestamp per client socket. SearchSongs is the only message that
     * spends YouTube quota, so it — and only it — is rate-limited per client.
     */
    private val searchLastAtMs = ConcurrentHashMap<String, Long>()

    /** Host-side YouTube quota bookkeeping; also the source of the guest-facing snapshot. */
    private val youtubeInventory = QuotaInventory()

    /**
     * The room's quota inventory as this phone sees it — broadcast by the host,
     * refreshed locally while hosting. Drives YouTube availability in the search UI
     * and the live capacity line under the search bar.
     */
    private var youtubeQuota by mutableStateOf<List<YouTubeQuota>>(emptyList())

    /** Routed searches awaiting a member's `SearchExecuteResult`, keyed by requestId. */
    private val pendingSearchExec = ConcurrentHashMap<String, CompletableDeferred<List<Song>>>()

    /** The policy's route note before the live inventory line is appended. */
    private var routeNoteBase by mutableStateOf("")
    /** Live key inventory lines belong to YouTube notes only (see refreshSearchNote). */
    private var routeNoteInventory by mutableStateOf(false)

    /** Pending delayed clear of the current stage message (one at a time). */
    private var stageMessageClearJob: Job? = null

    // Mic state (Guest)
    private var isMicOn by mutableStateOf(false)
    /** Guest-side mic boost: scales PCM before it leaves this phone (see MicGain). */
    private var micGain by mutableStateOf(MicGain.DEFAULT_GAIN)
    private var micLevel by mutableFloatStateOf(0f)
    private var micError by mutableStateOf<String?>(null)
    /** What the mic actually negotiated (source, AEC/NS, sample rate) — shown to the user. */
    private var micCapture by mutableStateOf<MicStreamer.Capture?>(null)
    /** True when the guest is singing into the same speaker the room is playing from. */
    private var micNeedsHeadphones by mutableStateOf(false)
    /** Local leakage suppressor: only transmits frames that rise above the room. */
    private val micSuppressor = EchoSuppressor()
    /** Adaptive wire coding: PCM16 normally, ADPCM while the link is congested. */
    private val micLink = MicLinkController()

    // Reconnect state (Guest)
    private var isReconnectingGuest by mutableStateOf(false)
    private var reconnectAttempt by mutableStateOf(0)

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
        pinStore = PinStore(this)
        needsPinOnboarding = pinStore.needsOnboarding()
        masterUsesOwnKeys = AppContainer.masterUsesOwnKeys(this)
        savedApiKeys = AppContainer.getSavedApiKeys(this)
        forceMirroredStage = AppContainer.isForceMirroredStage(this)
        squashForMirror = AppContainer.isSquashForMirror(this)
        guestName = AppContainer.getSavedGuestName(this)
        micGain = AppContainer.getSavedMicGain(this)
        localIpAddress = HostServer.getHostIpAddress(this)
        val lastHost = AppContainer.getLastHost(this)

        // Catalog prefetch at HIGH priority — the feature the party feels first.
        // One dedicated thread raised above normal app priority so the index is
        // parsed and the accent-fold caches are built before the first search
        // instead of racing it: disk copy on later runs, the CI-bundled APK seed
        // on the very first, a parallel meta+gz pull when neither exists. Then
        // refresh() keeps the cache current in the background — searches never
        // wait on the network either way.
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
            runCatching {
                val repo = AppContainer.getCatalogRepository(applicationContext)
                val served = repo.ensureIndex()
                served?.foldedTitles()
                served?.foldedArtists()
                repo.refresh()
                // refresh may have swapped in a newer index — fold that too.
                val fresh = repo.loadedIndex()
                if (fresh != null && fresh !== served) {
                    fresh.foldedTitles()
                    fresh.foldedArtists()
                }
            }
        }, "catalog-prefetch").start()

        // Master control expires on its own after 8 h, and nothing else notices an
        // expiry: the grant vanishes from current() but masterClientId and the room's
        // masterGuestId keep claiming someone is in charge. Sweep once a minute and
        // tell the room when a grant dies quietly.
        lifecycleScope.launch {
            while (true) {
                delay(MASTER_TTL_SWEEP_MS)
                val server = hostServer ?: continue
                if (server.masterClientId == null) continue
                if (masterControl.current() != null) continue
                // current() already discarded the expired grant; now retire the rest.
                server.clearMaster()
                val state = AppContainer.getRoomManager().setMasterGuest(null)
                server.broadcast(HostToClient.MasterChanged(null, null))
                broadcastState(state)
            }
        }

        setContent {
            OpenKaraokeTheme {
              ProvideWindowSize { _ ->
                val hostRoomState by AppContainer.getRoomManager().state.collectAsState()

                // Rooms announced on this Wi-Fi. Collected here rather than inside the
                // lobby so the list survives a recomposition of the whole screen.
                val heardRooms by discovery.rooms.collectAsState()
                LaunchedEffect(heardRooms) { nearbyRooms = heardRooms }

                val hostConsole: @Composable () -> Unit = {
                    val consoleLyrics by localCatalogPlayer.lyrics.collectAsState()
                    val consoleLyricsPos by localCatalogPlayer.positionMs.collectAsState()
                    HostPhoneScreen(
                        roomState = hostRoomState,
                        lyrics = consoleLyrics,
                        lyricsPositionMs = consoleLyricsPos,
                        youtubeQuotaAvailable = youtubeQuota.any { it.available },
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
                        onToggleGuestMics = {
                            val state = AppContainer.getRoomManager().toggleGuestMicMuted()
                            AppContainer.getAudioPlayer(applicationContext)
                                .muteGuestPath(state.guestMicMuted)
                            broadcastState(state)
                        },
                        onSkip = {
                            clearPendingNextRequester()
                            val state = AppContainer.getRoomManager().skipOrNext()
                            broadcastState(state)
                            noteAdvance(state)
                        },
                        pendingNextRequester = pendingNextRequester,
                        onClearNextRequest = { clearPendingNextRequester() },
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
                        onSearchYouTube = { query -> performHostYouTubeSearch(query) },
                        queueCount = hostRoomState.queue.size,
                        onRemoveGuest = { targetId, name -> confirmKick(targetId, name) },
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
                            val state = AppContainer.getRoomManager().skipOrNext(RoomState.ADVANCE_SONG_ENDED)
                            broadcastState(state)
                            noteAdvance(state)
                        },
                        onLeaveRoom = {
                            showHostControlsSheet = false
                            stopHostMode()
                        },
                        onShowStage = { showHostControlsSheet = false },
                        hasPin = pinStore.hasPin(),
                        onOpenPinSettings = { showPinEditor = true },
                        onRevokeMaster = { revokeMasterControl() }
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

                // A local catalog song is played by the synth, never the YouTube
                // view (a local: id is not a video): hand the song over, mirror
                // play/pause and volume, and cut it when playback is flagged failed.
                LaunchedEffect(
                    hostRoomState.currentSong?.videoId,
                    hostRoomState.isPlaying,
                    hostRoomState.playbackFailed
                ) {
                    val song = hostRoomState.currentSong
                    if (song != null && LocalSongRef.isLocal(song.videoId)) {
                        localCatalogPlayer.setSong(song)
                        localCatalogPlayer.setPlaying(
                            hostRoomState.isPlaying && !hostRoomState.playbackFailed
                        )
                    } else {
                        localCatalogPlayer.setSong(null)
                    }
                }
                LaunchedEffect(hostRoomState.volume) {
                    localCatalogPlayer.setVolume(hostRoomState.volume)
                }

                // A playback failure belongs to one song; clear it when the song changes.
                val currentVideoId = hostRoomState.currentSong?.videoId
                LaunchedEffect(currentVideoId) {
                    videoError = null
                    fallbackSwapped = false
                    clearPendingNextRequester()
                }

                /**
                 * Feeds the echo gate a model of what the room is hearing.
                 *
                 * The host cannot measure its own speaker, but it does not need to: the
                 * backing track's level is (roughly) the room volume, modulated by
                 * whether the video is actually playing. A paused song means a silent
                 * room, which opens the gate completely — that is exactly what should
                 * happen between songs, when people talk.
                 */
                LaunchedEffect(hostRoomState.volume, hostRoomState.isPlaying, hostRoomState.currentSong?.videoId) {
                    val player = AppContainer.getAudioPlayer(applicationContext)
                    val emitting = hostRoomState.currentSong != null && hostRoomState.isPlaying &&
                        !hostRoomState.playbackFailed
                    // ~0.75 peak for a mastered track at 100% volume; the gate smooths it.
                    val level = if (emitting) (hostRoomState.volume * 0.75f) else 0f
                    player.reportHostLevel(level)
                }


                // Scan for rooms only while the user is actually choosing one. While
                // hosting we announce instead, and while singing we do neither.
                LaunchedEffect(appMode, needsPinOnboarding) {
                    if (appMode == AppMode.LOBBY && !needsPinOnboarding) {
                        val ip = HostServer.getHostIpAddress(activity)
                        if (ip != null) localIpAddress = ip
                        discovery.startListening(activity)
                    } else {
                        discovery.stopListening()
                    }
                }

                // The round-trip time lives on the client's IO thread, so poll it instead
                // of reading it during composition (that would show a frozen value).
                // Keyed on appMode, so entering GUEST starts a poll and leaving cancels it.
                LaunchedEffect(appMode) {
                    if (appMode != AppMode.GUEST) return@LaunchedEffect
                    while (true) {
                        val rtt = guestClient?.lastRttMs ?: 0L
                        if (rtt != guestRttMs) guestRttMs = rtt
                        kotlinx.coroutines.delay(2_000)
                    }
                }

                LaunchedEffect(tvOutputMode, showHostControlsSheet) {
                    if (appMode == AppMode.HOST) {
                        applyOrientationForTvOutput()
                        syncPresentationVisibility()
                    }
                }

                // Guest-side master control: a full-screen sheet, because it is a
                // deliberate, one-off action, not part of browsing songs.
                if (appMode == AppMode.GUEST && showMasterSheet) {
                    Dialog(
                        onDismissRequest = { showMasterSheet = false },
                        properties = DialogProperties(usePlatformDefaultWidth = false)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                        ) {
                            MasterControlScreen(
                                hostName = guestRoomState.hostName,
                                message = masterMessage,
                                retryAfterMs = masterDeniedRetryMs,
                                hasControl = hasMasterControl,
                                onRequestMaster = { pin ->
                                    masterMessage = null
                                    guestClient?.send(ClientToHost.RequestMaster(pin))
                                },
                                onReleaseMaster = {
                                    guestClient?.send(ClientToHost.ReleaseMaster(guestId))
                                    hasMasterControl = false
                                    masterMessage = null
                                    showMasterSheet = false
                                },
                                onDismiss = { showMasterSheet = false }
                            )
                        }
                    }
                }

                // Confirm removing a guest: the master is on a phone in a dark room, so
                // one tap must not end someone's turn.
                kickTarget?.let { (targetId, name) ->
                    AlertDialog(
                        onDismissRequest = { kickTarget = null },
                        title = { Text("Remove $name?") },
                        text = {
                            Text(
                                "They will be disconnected and have to scan the QR code again to " +
                                    "rejoin. Their queued songs stay in the queue."
                            )
                        },
                        confirmButton = {
                            // Same two-step confirmation either way; only the execution
                            // differs — a master's request rides the wire, the host's own
                            // removal runs locally (this phone *is* the host).
                            TextButton(
                                onClick = {
                                    if (appMode == AppMode.HOST) hostKick(targetId)
                                    else sendKick(targetId)
                                }
                            ) {
                                Text("Remove", color = MaterialTheme.colorScheme.error)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { kickTarget = null }) { Text("Keep them") }
                        }
                    )
                }

                // Host-side PIN editor (change / remove), reachable from room settings.
                if (showPinEditor) {
                    PinEditorDialog(
                        hasPin = pinStore.hasPin(),
                        onDismiss = { showPinEditor = false },
                        onSave = { pin ->
                            pinStore.setPin(pin)
                            showPinEditor = false
                            // A new code invalidates the old master and its throttle state.
                            revokeMasterControl()
                        },
                        onRemove = {
                            pinStore.clearPin()
                            showPinEditor = false
                            revokeMasterControl()
                        }
                    )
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
                        if (needsPinOnboarding) {
                            // First launch: one screen, one question. Everything else waits.
                            PinOnboardingScreen(
                                onPinCreated = { pin ->
                                    pinStore.setPin(pin)
                                    needsPinOnboarding = false
                                },
                                onSkip = {
                                    pinStore.skipSetup()
                                    needsPinOnboarding = false
                                }
                            )
                        } else LobbyScreen(
                            localIpAddress = localIpAddress,
                            initialGuestName = guestName,
                            initialHostAddress = lastHost,
                            // The room-address row and the manual-join hint must show the
                            // port this phone actually binds (8080 may already be taken),
                            // not a hard-coded default.
                            hostPort = boundHostPort,
                            apiKeys = savedApiKeys,
                            apiKeyStatuses = remember(savedApiKeys) {
                                AppContainer.getYouTubeApi(this).keyStatuses()
                            },
                            isConnecting = isConnectingGuest,
                            connectionError = connectionError,
                            removedReason = wasRemovedReason,
                            onDismissRemoved = { wasRemovedReason = null },
                            linkProblem = linkProblem,
                            nearbyRooms = nearbyRooms,
                            hasPin = pinStore.hasPin(),
                            discoveryListening = discovery.isListening,
                            discoveryError = discovery.listenError,
                            onSaveApiKeys = { keys ->
                                AppContainer.saveApiKeys(this, keys)
                                savedApiKeys = AppContainer.getSavedApiKeys(this)
                                notifyKeysChanged()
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
                            },
                            onJoinNearby = { room -> joinNearbyRoom(room) }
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
                            val stageLyrics by localCatalogPlayer.lyrics.collectAsState()
                            val stageLyricsPos by localCatalogPlayer.positionMs.collectAsState()
                            LocalStageScreen(
                                roomState = hostRoomState,
                                lyrics = stageLyrics,
                                lyricsPositionMs = stageLyricsPos,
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
                                    noteAdvance(state)
                                },
                                onVideoEnded = {
                                    val state = AppContainer.getRoomManager().skipOrNext(RoomState.ADVANCE_SONG_ENDED)
                                    broadcastState(state)
                                    noteAdvance(state)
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
                            guestId = guestId,
                            youtubeQuotaAvailable = youtubeQuota.any { it.available },
                            hostAddress = connectedHostDisplay,
                            searchQuery = searchQuery,
                            onSearchQueryChange = { searchQuery = it },
                            searchResults = searchResults,
                            isSearching = isSearching,
                            searchError = searchError,
                            isMicOn = isMicOn,
                            micLevel = micLevel,
                            micError = micError,
                            micSourceLabel = micCapture?.sourceName.orEmpty(),
                            micEchoCancel = micCapture?.echoCanceller == true,
                            micNoiseSuppress = micCapture?.noiseSuppressor == true,
                            micSampleRate = micCapture?.sampleRate ?: 0,
                            micNeedsHeadphones = micNeedsHeadphones,
                            guestMicMuted = guestRoomState.guestMicMuted,
                            isReconnecting = isReconnectingGuest,
                            reconnectAttempt = reconnectAttempt,
                            linkRttMs = guestRttMs,
                            hasMasterControl = hasMasterControl,
                            masterMessage = masterMessage,
                            masterMessageTone = masterMessageTone,
                            searchRouteNote = searchRouteNote,
                            masterUsesOwnKeys = masterUsesOwnKeys,
                            queueCount = guestRoomState.queue.size,
                            onToggleMasterUsesOwnKeys = { enabled ->
                                masterUsesOwnKeys = enabled
                                AppContainer.setMasterUsesOwnKeys(this, enabled)
                            },
                            onKickGuest = { targetId, name -> confirmKick(targetId, name) },
                            onSendMessage = { text ->
                                guestClient?.send(ClientToHost.ShowMessage(guestId, text))
                            },
                            onOpenMasterControl = { showMasterSheet = true },
                            onRequestNext = {
                                guestClient?.send(ClientToHost.NextRequest(guestId))
                            },
                            onSearchSongs = { query -> performGuestSearch(query) },
                            onSearchYouTube = { query -> hostSearchYouTube(query) },
                            onAddSong = { song ->
                                guestClient?.send(ClientToHost.AddSong(song, guestId))
                            },
                            micGain = micGain,
                            onMicGainChange = { value ->
                                micGain = value
                                AppContainer.saveMicGain(applicationContext, value)
                            },
                            onToggleMic = { toggleGuestMic() },
                            // The guest UI no longer offers transport controls; the host
                            // owns them (docs/AUDIT.md B6). Kept wired for the preview
                            // callbacks that still exist in the Compose signature.
                            onPlayPause = {
                                if (hasMasterControl) guestClient?.send(ClientToHost.PlayPause(guestId))
                            },
                            onSkip = {
                                if (hasMasterControl) guestClient?.send(ClientToHost.Skip(guestId))
                                else guestClient?.send(ClientToHost.NextRequest(guestId))
                            },
                            onVolumeChanged = { level ->
                                if (hasMasterControl) {
                                    guestClient?.send(ClientToHost.SetVolume(level, guestId))
                                }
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
        roomToken = UUID.randomUUID().toString().take(8)
        roomManager.updateHostInfo(
            hostIp = ip,
            hostPort = HostServer.DEFAULT_PORT,
            hasYouTubeApiKey = AppContainer.getYouTubeApi(this).hasKey(),
            roomToken = roomToken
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
            port = HostServer.DEFAULT_PORT,
            roomToken = roomToken,
            onClientMessage = { clientId, message -> handleHostClientMessage(clientId, message) },
            onMicAudio = { _, pcm, sampleRate ->
                // The gate and the format negotiation both live in the player: this is
                // the only entry point for microphone audio on the host.
                AppContainer.getAudioPlayer(applicationContext).offerGuestFrame(pcm, sampleRate)
            },
            onClientConnected = { _ -> },
            onClientDisconnected = { clientId, goneGuestId ->
                // A dropped socket takes its permissions with it: a guest who walks out of
                // range must type the PIN again before touching the room.
                pinStore.forgetClient(clientId)
                // Its search rate-limit slot goes with it: a fresh connection from the
                // same phone is a new client and should not inherit an old cooldown.
                searchLastAtMs.remove(clientId)
                // ...and so does its YouTube capacity: the router must never delegate
                // a search to a phone that is no longer in the room.
                if (goneGuestId != null) {
                    youtubeInventory.remove(goneGuestId)
                    broadcastQuotaInventory()
                }
                val lostMaster = masterControl.current()?.clientId == clientId
                if (lostMaster) {
                    masterControl.onClientGone(clientId)
                }
                val updated = roomManager.disconnectClient(clientId)
                if (updated != null) {
                    broadcastState(updated)
                }
                if (lostMaster) {
                    hostServer?.broadcast(HostToClient.MasterChanged(null, null))
                }
            }
        )
        hostServer = server
        server.start()

        boundHostPort = server.boundPort
        showHostControlsSheet = false
        // Clear stale playback errors first, *then* surface a bind failure. The order
        // matters: it used to be reversed, so "Could not open the room" was wiped the
        // instant it was set — and a dead room was still announced, putting a room in
        // every guest's Nearby list that nothing was listening on.
        videoError = null
        if (server.lastBindError != null) {
            videoError = "Could not open the room: ${server.lastBindError}"
        } else {
            // The bind may have walked past 8080 if something else held it. Everything
            // that shows or advertises an address must use the port that actually listens.
            roomManager.updateHostInfo(
                hostIp = ip,
                hostPort = boundHostPort,
                hasYouTubeApiKey = AppContainer.getYouTubeApi(this).hasKey(),
                roomToken = roomToken
            )
            discovery.startAnnouncing(
                roomId = roomManager.state.value.roomId,
                hostName = roomManager.state.value.hostName,
                port = boundHostPort,
                tokenFingerprint = roomTokenFingerprint(),
                localIp = ip,
                context = this
            )
        }
        fallbackSwapped = false
        consecutiveFailures = 0
        autoAdvancePaused = false
        setupExternalDisplays()
        appMode = AppMode.HOST
    }

    private fun stopHostMode() {
        teardownExternalDisplays()
        discovery.stopAnnouncing()
        masterControl.revoke()
        hostServer?.stop()
        hostServer = null
        stopService(Intent(this, AudioPlaybackService::class.java))
        AppContainer.getRoomManager().reset()
        // The host's token dies with the room. Leaving it set made a later guest-mode
        // mic re-Join send *this phone's old host token*, which the new host rejects
        // as "a different room" — ejecting the phone that had hosted earlier.
        roomToken = ""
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

    /**
     * Every guest message enters here, and every guest message is answered with the
     * identity the *socket* proved, never the one the payload claims.
     *
     * Authority rules (see docs/AUDIT.md B6): playlist edits and joining are open to
     * guests; transport control (play/pause/skip/volume) is the host's. A guest can only
     * ask for the next song, and only for the song that is playing.
     */
    private fun handleHostClientMessage(clientId: String, message: ClientToHost) {
        val rm = AppContainer.getRoomManager()
        val server = hostServer

        when (message) {
            is ClientToHost.Join -> {
                // Protocol gate first: an old guest must be told to update, not left in a
                // half-working connection that fails every message it does not know.
                if (message.protocolVersion < NetworkProtocol.MIN_SUPPORTED_VERSION) {
                    server?.sendToClient(
                        clientId,
                        HostToClient.JoinRejected(
                            reason = "This phone's OpenKaraoke is out of date. Update it, then join again.",
                            hostRoomId = rm.state.value.roomId,
                            needsUpdate = true
                        )
                    )
                    server?.disconnect(clientId)
                    return
                }
                // Room routing: a guest carrying another room's token must not land here.
                if (roomToken.isNotEmpty() &&
                    message.roomToken.isNotEmpty() &&
                    message.roomToken != roomToken
                ) {
                    server?.sendToClient(
                        clientId,
                        HostToClient.JoinRejected(
                            reason = "That QR code belongs to a different room.",
                            hostRoomId = rm.state.value.roomId
                        )
                    )
                    server?.disconnect(clientId)
                    return
                }
                val sampledRate = if (message.sampleRate > 0) {
                    message.sampleRate
                } else {
                    NetworkProtocol.PROTOCOL_SAMPLE_RATE
                }
                val previousSocket = server?.sessions?.bind(
                    clientId = clientId,
                    guestId = message.guestId,
                    guestName = message.guestName,
                    roomToken = message.roomToken.ifEmpty { null },
                    sampleRate = sampledRate
                )
                // A reconnect supersedes the stale socket rather than duplicating the guest.
                if (!previousSocket.isNullOrBlank() && previousSocket != clientId) {
                    server?.disconnect(previousSocket)
                }
                val state = rm.reconnectGuest(clientId, message.guestId, message.guestName)
                server?.sendToClient(
                    clientId,
                    HostToClient.Joined(
                        guestId = message.guestId,
                        roomState = state,
                        protocolVersion = NetworkProtocol.PROTOCOL_VERSION,
                    ),
                )
                broadcastState(state)
            }

            is ClientToHost.Leave -> {
                // Unjoined socket: ignore. Falling back to the payload's guestId would let
                // any connected socket evict anyone by naming them.
                val guestId = server?.sessions?.guestIdFor(clientId) ?: return
                rm.leaveGuest(guestId)
                broadcastState(rm.state.value)
            }

            is ClientToHost.AddSong -> {
                val guestId = server?.sessions?.guestIdFor(clientId) ?: return
                // The id travels with the song so a later authority check never has to
                // guess from a name. The socket's identity wins over the payload's claim.
                // Validate at the wire boundary: YouTube ids land in an iframe URL and
                // an inline script on the host's WebView, while catalog songs are
                // `local:` refs the host decodes itself — both must be well-formed,
                // neither may be arbitrary text.
                val videoId = message.song.videoId
                val wellFormed = if (LocalSongRef.isLocal(videoId)) {
                    LocalSongRef.decode(videoId) != null
                } else {
                    YouTubeApi.isValidVideoId(videoId)
                }
                if (!wellFormed) {
                    server?.sendToClient(clientId, HostToClient.Error("That video link is not valid."))
                    return
                }
                val roomNow = rm.state.value
                if (roomNow.currentSong != null && roomNow.queue.size >= RoomManager.MAX_QUEUE) {
                    server?.sendToClient(
                        clientId,
                        HostToClient.Error("The queue is full (${RoomManager.MAX_QUEUE} songs). Remove something first.")
                    )
                    return
                }
                val senderName = rm.guestNameFor(guestId) ?: "Guest"
                val state = rm.addSong(message.song, senderName, addedById = guestId)
                broadcastState(state)
            }

            /*
             * Host-authoritative transport, with one exception: the guest holding master
             * control (the one who typed the host's PIN) may drive the room. Everyone
             * else is told why, instead of being silently ignored — a dead button is the
             * most confusing answer this app can give.
             */
            is ClientToHost.PlayPause -> {
                if (masterControl.isHolder(clientId)) {
                    broadcastState(rm.togglePlayPause())
                } else {
                    server?.sendToClient(clientId, HostToClient.Error(masterControl.checkTransport(clientId).reason))
                }
            }

            is ClientToHost.Skip -> {
                if (masterControl.isHolder(clientId)) {
                    clearPendingNextRequester()
                    val advanced = rm.skipOrNext()
                    broadcastState(advanced)
                    noteAdvance(advanced)
                } else {
                    server?.sendToClient(clientId, HostToClient.Error(masterControl.checkTransport(clientId).reason))
                }
            }

            is ClientToHost.NextRequest -> {
                val guestId = server?.sessions?.guestIdFor(clientId) ?: return
                /*
                 * Only the guest who queued the current song may ask to move on — so the
                 * authority check compares *ids*, never display names. Two people called
                 * Alex must not be able to skip each other's songs.
                 */
                if (rm.isCurrentSongRequester(guestId)) {
                    pendingNextRequester = rm.guestNameFor(guestId) ?: "Guest"
                    pendingNextRequesterId = guestId
                }
            }

            is ClientToHost.SetVolume -> {
                if (masterControl.isHolder(clientId)) {
                    val state = rm.setVolume(message.level)
                    AppContainer.getAudioPlayer(applicationContext).setVolume(state.volume)
                    broadcastState(state)
                } else {
                    // Denials are never silent: a volume slider that does nothing makes
                    // the player think the host's phone is broken.
                    server?.sendToClient(clientId, HostToClient.Error(masterControl.checkTransport(clientId).reason))
                }
            }

            is ClientToHost.RequestMaster -> {
                val guestId = server?.sessions?.guestIdFor(clientId)
                if (guestId == null) {
                    server?.sendToClient(clientId, HostToClient.MasterDenied("Join the room first."))
                    return
                }
                val result = pinStore.attempt(clientId, message.pin)
                if (!result.granted) {
                    server?.sendToClient(
                        clientId,
                        HostToClient.MasterDenied(result.message, result.retryAfterMs)
                    )
                    return
                }
                val guestName = rm.guestNameFor(guestId)
                masterControl.grant(clientId, guestId, guestName)
                server?.setMaster(clientId)
                val state = rm.setMasterGuest(guestId)
                server?.sendToClient(clientId, HostToClient.MasterGranted(masterControl.current()?.expiresAtMs ?: 0))
                server?.broadcast(HostToClient.MasterChanged(guestId, guestName))
                broadcastState(state)
            }

            is ClientToHost.ReleaseMaster -> {
                if (masterControl.release(clientId)) {
                    server?.clearMaster()
                    val state = rm.setMasterGuest(null)
                    server?.broadcast(HostToClient.MasterChanged(null, null))
                    broadcastState(state)
                }
            }

            /*
             * Removing a member is the one *destructive* thing master control grants, so it
             * is gated harder than the transport buttons:
             *
             *  - only the current holder, checked against the socket (not the payload);
             *  - never the host's own phone, and never the master themselves;
             *  - the target is resolved through the session registry, so a guest that
             *    reconnected on a new socket is still the same person;
             *  - the removed phone is told *why* before the socket closes, so it stops
             *    reconnecting instead of treating it as a network glitch.
             */
            is ClientToHost.KickGuest -> {
                val decision = masterControl.checkTransport(clientId)
                if (!decision.allowed) {
                    server?.sendToClient(clientId, HostToClient.Error(decision.reason))
                    return
                }
                val targetGuestId = message.targetGuestId
                if (targetGuestId.isBlank()) return
                if (targetGuestId == masterControl.current()?.guestId) {
                    server?.sendToClient(clientId, HostToClient.Error("You can't remove yourself."))
                    return
                }
                val targetName = rm.guestNameFor(targetGuestId)
                if (targetName == null) {
                    // Already gone; no-op rather than an error, because two masters tapping
                    // at once is a normal race and not worth a scary message.
                    return
                }
                // Neutral wording: the kicker is another *guest* (master control), not
                // the host — blaming "the host" makes the removed phone accuse the wrong
                // person when it rejoins.
                val reasonText = message.reason.ifBlank { "You were removed from the room." }
                val targetSocket = server?.sessions?.clientIdForGuest(targetGuestId)
                if (targetSocket != null) {
                    server?.removeClient(targetSocket, reasonText)
                }
                // removeClient already unbound the session and fired onClientDisconnected,
                // which drops master control if it was theirs. Do the room bookkeeping even
                // when the socket was already half-open.
                val afterKick = rm.leaveGuest(targetGuestId)
                server?.broadcast(HostToClient.MasterChanged(afterKick.masterGuestId, afterKick.masterGuestName))
                broadcastState(afterKick)
                // Clear by id, not by name: two guests may share a display name, and the
                // wrong one would keep its "next" priority after the right one was removed.
                if (targetGuestId == pendingNextRequesterId) clearPendingNextRequester()
            }

            is ClientToHost.Ping -> Unit // answered by HostServer itself

            is ClientToHost.MicToggle -> {
                val guestId = server?.sessions?.guestIdFor(clientId) ?: return
                broadcastState(rm.setMicState(guestId, message.isOn))
            }

            is ClientToHost.ShowMessage -> {
                // Any guest may post to the stage; the host's screen shows it
                // for a few seconds, then the delayed clear retracts it (and
                // only it - a newer message posted meanwhile survives).
                if (message.text.isBlank()) return
                val state = rm.showStageMessage(message.text)
                broadcastState(state)
                stageMessageClearJob?.cancel()
                val postedAtMs = state.stageMessageAtMs
                stageMessageClearJob = lifecycleScope.launch {
                    delay(STAGE_MESSAGE_VISIBLE_MS)
                    broadcastState(rm.clearStageMessage(postedAtMs))
                }
            }

            is ClientToHost.SearchSongs -> {
                val guestId = server?.sessions?.guestIdFor(clientId) ?: return
                if (guestId.isBlank()) return
                // Rate-limit only the YouTube ladder — the half that spends real
                // quota and delegates to other members: one search per socket per
                // 1.5 s. A catalog answer is a ~10 ms local scan, and throttling
                // it made a guest's fast second search fail with "Hang on" — the
                // opposite of the fast search this feature exists to provide.
                if (message.youtube) {
                    val nowMs = System.currentTimeMillis()
                    val lastMs = searchLastAtMs[clientId] ?: 0L
                    if (nowMs - lastMs < SEARCH_MIN_INTERVAL_MS) {
                        server?.sendToClient(
                            clientId,
                            HostToClient.SearchResults(
                                requestId = message.requestId,
                                songs = emptyList(),
                                error = "Hang on — one search every couple of seconds.",
                                searchedByHost = true,
                                hostKeyCount = AppContainer.getYouTubeApi(applicationContext).keyCount()
                            )
                        )
                        return
                    }
                    searchLastAtMs[clientId] = nowMs
                }
                val query = message.query.take(200)
                lifecycleScope.launch {
                    val keyCount = hostPoolKeyCount()
                    if (!message.youtube) {
                        // Catalog first — the default answer is the local index:
                        // no quota, no keys, no member round trips. The ranker scans
                        // ~47k members and is pure CPU, so it runs on IO (this
                        // launch is Main); a broken index just contributes nothing.
                        val localSongs = runCatching {
                            withContext(Dispatchers.IO) {
                                AppContainer.getCatalogRepository(applicationContext)
                                    .awaitIndex()?.search(query, LocalCatalogRanker.DEFAULT_LIMIT)
                                    ?: emptyList()
                            }
                        }.getOrDefault(emptyList())
                        server?.sendToClient(
                            clientId,
                            HostToClient.SearchResults(
                                requestId = message.requestId,
                                songs = localSongs,
                                searchedByHost = true,
                                hostKeyCount = keyCount,
                                searchedBy = "catalog"
                            )
                        )
                        return@launch
                    }
                    // The explicit "Search on YouTube instead" backup: cache, this
                    // phone's keys, then delegation to the next member with capacity.
                    val outcome = withContext(Dispatchers.IO) {
                        searchRouter.search(query, server?.masterClientId)
                    }
                    broadcastQuotaInventory()
                    when (val result = outcome) {
                        is SearchRouter.Outcome.Served -> server?.sendToClient(
                            clientId,
                            HostToClient.SearchResults(
                                requestId = message.requestId,
                                songs = result.songs,
                                searchedByHost = result.searchedByHost,
                                hostKeyCount = keyCount,
                                searchedBy = result.searchedBy
                            )
                        )
                        is SearchRouter.Outcome.Exhausted -> server?.sendToClient(
                            clientId,
                            HostToClient.SearchResults(
                                requestId = message.requestId,
                                songs = emptyList(),
                                error = result.error,
                                searchedByHost = true,
                                hostKeyCount = keyCount
                            )
                        )
                    }
                }

                return
            }

            is ClientToHost.QuotaReport -> {
                val sid = server?.sessions?.guestIdFor(clientId) ?: return
                youtubeInventory.report(
                    guestId = sid,
                    name = message.name.ifBlank {
                        server?.sessions?.sessionFor(clientId)?.guestName ?: "Guest"
                    },
                    keyCount = message.keyCount,
                    healthyKeys = message.healthyKeys,
                    preferFirst = message.preferFirst
                )
                broadcastQuotaInventory()
                return
            }

            is ClientToHost.SearchExecuteResult -> {
                // A delegated search came home: hand it to the router's awaiting call.
                val pending = pendingSearchExec[message.requestId] ?: return
                val err = message.error
                if (err != null) {
                    pending.completeExceptionally(RuntimeException(err))
                } else {
                    pending.complete(message.songs)
                }
                return
            }
        }
    }

    private fun broadcastState(state: RoomState) {
        hostServer?.broadcast(HostToClient.RoomStateUpdate(state))
    }

    /**
     * Logs how the current song was advanced.
     *
     * `broadcastState` fires on every mutation, so the advance reason is not logged there;
     * this is called only by the paths that actually changed the song. "Song ended" and
     * "the master skipped it" used to look identical in the state *and* in the log, which
     * made the one question a host actually asks ("why did that song stop?") unanswerable.
     */
    private fun noteAdvance(state: RoomState) {
        val song = state.currentSong ?: return
        val how = when (state.lastAdvance) {
            RoomState.ADVANCE_SONG_ENDED -> "ended"
            RoomState.ADVANCE_SKIPPED -> "skipped"
            else -> "started"
        }
        Log.i(TAG, "Now playing ${song.title} ($how) for ${song.addedBy}")
    }

    private fun setupExternalDisplays() {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        displayManager = dm

        val refreshPresentation = {
            // Log ALL displays for diagnostics (helps identify dongle behaviour).
            val allDisplays = dm.getDisplays()
            val presentationDisplays = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            Log.i(TAG, "Displays: all=${allDisplays.size}, presentation=${presentationDisplays.size}")
            val player = AppContainer.getAudioPlayer(applicationContext)
            displayDiagnostics = buildString {
                append("all=${allDisplays.size} presentation=${presentationDisplays.size}")
                /*
                 * Audio health, which used to be measured and thrown away. A guest saying
                 * "you keep cutting out" is either a full jitter queue (dropped frames) or a
                 * wedged output that the render watchdog had to reset (timeouts) — two very
                 * different fixes, and until now the app could not tell them apart either.
                 */
                append("\naudio dropped=${player.droppedFrames()} resets=${player.renderTimeouts()}")
                append(" out=${"%.2f".format(player.hostOutputLevel)}")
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
                val info = "id=${target.displayId} ${target.name} ${target.mode?.physicalWidth}x${target.mode?.physicalHeight}"
                Log.i(TAG, "External TV selected: $info")
                // Skip auto-showing on displays the platform will reject anyway.
                val flag = (target.flags and Display.FLAG_PRESENTATION) != 0
                val private = (target.flags and Display.FLAG_PRIVATE) != 0
                if (tvPresentation?.display?.displayId != target.displayId && !private) {
                    Log.i(TAG, "Target display flagPresentation=$flag flagPrivate=$private")
                    showTvPresentation(target)
                }
            } else {
                hasExternalTv = false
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
                    val state = AppContainer.getRoomManager().skipOrNext(RoomState.ADVANCE_SONG_ENDED)
                    broadcastState(state)
                    noteAdvance(state)
                },
                lyricsFlow = localCatalogPlayer.lyrics,
                positionFlow = localCatalogPlayer.positionMs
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

        // A local catalog song has no YouTube identity to swap for: searching a
        // fallback for its title would be searching a video that does not exist.
        // Fail it in place, exactly like the "alternatives exhausted" case.
        if (LocalSongRef.isLocal(song.videoId)) {
            registerFailure()
            val state = rm.markCurrentSongFailed()
            broadcastState(state)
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

    /**
     * Local catalog playback. The synth runs on its own thread; its end/fail
     * callbacks land on the main thread (the player's scope is Main) and follow
     * the exact same contracts as the YouTube view's onVideoEnded /
     * onSongUnplayable - advance, broadcast, note; or the failure ladder.
     */
    private val localCatalogPlayer by lazy {
        AppContainer.getLocalCatalogPlayer(this).also { player ->
            player.endedCallback = LocalCatalogPlayer.EndedCallback {
                val rm = AppContainer.getRoomManager()
                val st = rm.state.value
                val song = st.currentSong
                if (song != null && LocalSongRef.isLocal(song.videoId) && st.isPlaying) {
                    val state = rm.skipOrNext(RoomState.ADVANCE_SONG_ENDED)
                    broadcastState(state)
                    noteAdvance(state)
                }
            }
            player.failedCallback = LocalCatalogPlayer.FailedCallback { reason ->
                handleUnplayableSong(reason)
            }
        }
    }

    /**
     * The room's YouTube search router: cache first, then the host's keys, then the
     * next member with capacity. Both the host's own search bar and every guest's
     * `SearchSongs` end here, so one query is ever answered by at most one API call.
     */
    private val searchRouter by lazy {
        SearchRouter(
            cache = AppContainer.getSearchCache(applicationContext),
            inventory = youtubeInventory,
            hostKeyCount = { hostPoolKeyCount() },
            hostHealthyKeys = { hostPoolHealthyKeys() },
            executeLocal = { query ->
                AppContainer.getYouTubeApi(applicationContext).search(query).map { it.toSong() }
            },
            executeRemote = ::dispatchRemoteSearch,
        )
    }

    private fun hostPoolKeyCount(): Int =
        AppContainer.getYouTubeApi(applicationContext).keyCount()

    private fun hostPoolHealthyKeys(): Int =
        AppContainer.getYouTubeApi(applicationContext)
            .keyStatuses().count { it.state == ApiKeyPool.State.HEALTHY }

    /**
     * Delegates a query to a member's phone: sends `ExecuteSearch` and suspends until
     * that phone answers with `SearchExecuteResult`. The router bounds the wait — a
     * dozing phone times out and the router moves to the next candidate.
     */
    private suspend fun dispatchRemoteSearch(guestId: String, query: String): List<Song> {
        val target = hostServer?.sessions?.clientIdForGuest(guestId)
            ?: error("That phone left the room.")
        val requestId = UUID.randomUUID().toString()
        val pending = CompletableDeferred<List<Song>>()
        pendingSearchExec[requestId] = pending
        try {
            val sent = hostServer?.sendToClient(
                target,
                HostToClient.ExecuteSearch(requestId, query)
            ) == true
            if (!sent) error("That phone is unreachable.")
            return pending.await()
        } finally {
            pendingSearchExec.remove(requestId)
        }
    }

    /** Publishes the current inventory to every phone (and to this phone's own UI). */
    private fun broadcastQuotaInventory() {
        youtubeInventory.tick()
        val entries = youtubeInventory.snapshot()
        youtubeQuota = entries
        hostServer?.broadcast(HostToClient.QuotaInventory(entries))
    }

    /** The live capacity line: "Host: 82 left · Alice: 40 left · Bob: no keys". */
    private fun inventoryNote(): String {
        if (youtubeQuota.isEmpty()) return ""
        return youtubeQuota.joinToString(" · ", prefix = "\n") { q ->
            val label = q.name.ifBlank { if (q.guestId.isEmpty()) "Host" else "Guest" }
            when {
                q.keyCount == 0 -> "$label: no keys"
                !q.available -> "$label: out"
                else -> "$label: ${q.remaining} left"
            }
        }
    }

    private fun refreshSearchNote() {
        // The live key inventory belongs to YouTube notes only — appending quota
        // lines under a catalog answer would contradict "no quota spent".
        searchRouteNote = routeNoteBase + (if (routeNoteInventory) inventoryNote() else "")
    }

    /** Human line for who answered: the catalog, the cache, this room's host, or a member's keys. */
    private fun searchedViaNote(searchedBy: String): String = when {
        searchedBy.isBlank() ->
            MasterSearchPolicy.describe(MasterSearchPolicy.Route.HOST, hasMasterControl)
        searchedBy == "catalog" -> MasterSearchPolicy.ANSWERED_CATALOG
        searchedBy == "cache" -> "From the room's search cache — no quota spent."
        searchedBy == "Host" -> "With the host's keys."
        else -> "With $searchedBy's keys."
    }

    /** Called after the key list changes so the room's inventory stays truthful. */
    private fun notifyKeysChanged() {
        if (hostServer != null) {
            youtubeInventory.refreshHost(hostPoolKeyCount(), hostPoolHealthyKeys())
            broadcastQuotaInventory()
        } else if (guestClient != null) {
            sendQuotaReport()
        }
    }

    /** Tells the host this phone's capacity (join, key change, after executing a search). */
    private fun sendQuotaReport() {
        val client = guestClient ?: return
        val api = AppContainer.getYouTubeApi(applicationContext)
        client.send(
            ClientToHost.QuotaReport(
                guestId = guestId,
                name = guestName.ifBlank { "Guest" },
                keyCount = api.keyCount(),
                healthyKeys = api.keyStatuses().count { it.state == ApiKeyPool.State.HEALTHY },
                preferFirst = masterUsesOwnKeys,
            )
        )
    }

    private fun performHostSearch(query: String) {
        if (query.isBlank()) return
        isSearching = true
        searchError = null
        // Host-side searches have no wire requestId to compare against, so a sequence
        // number stands in: an older search finishing late must not overwrite a newer one.
        val seq = ++hostSearchSeq
        // Catalog wording from the very first frame: the default search never
        // spends quota, so it must never claim it is searching YouTube.
        routeNoteBase = MasterSearchPolicy.SEARCHING_CATALOG
        routeNoteInventory = false
        refreshSearchNote()
        lifecycleScope.launch {
            // Catalog first: the default search answers from the local index only —
            // no keys, no quota, no YouTube round trip, so it is instant. The
            // YouTube half runs only when the user taps "Search on YouTube instead"
            // (performHostYouTubeSearch). A missing index just contributes nothing.
            val local = runCatching {
                withContext(Dispatchers.IO) {
                    AppContainer.getCatalogRepository(applicationContext)
                        .awaitIndex()?.search(query, LocalCatalogRanker.DEFAULT_LIMIT)
                        ?: emptyList()
                }
            }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) {
                if (seq != hostSearchSeq) return@withContext
                isSearching = false
                searchResults = local
                routeNoteInventory = false
                routeNoteBase = if (local.isEmpty()) "" else MasterSearchPolicy.ANSWERED_CATALOG
                refreshSearchNote()
            }
        }
    }

    /** The backup rung: the router's YouTube ladder, on explicit request only. */
    private fun performHostYouTubeSearch(query: String) {
        if (query.isBlank()) return
        isSearching = true
        searchError = null
        val seq = ++hostSearchSeq
        routeNoteBase = MasterSearchPolicy.SEARCHING_YOUTUBE
        routeNoteInventory = true
        refreshSearchNote()
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                searchRouter.search(query, hostServer?.masterClientId)
            }
            withContext(Dispatchers.Main) {
                if (seq != hostSearchSeq) return@withContext
                isSearching = false
                broadcastQuotaInventory()
                when (val result = outcome) {
                    is SearchRouter.Outcome.Served -> {
                        searchResults = result.songs
                        routeNoteInventory =
                            result.searchedBy != "catalog" && result.searchedBy != "cache"
                        routeNoteBase = searchedViaNote(result.searchedBy)
                        refreshSearchNote()
                    }
                    is SearchRouter.Outcome.Exhausted -> {
                        searchResults = emptyList()
                        searchError = result.error
                    }
                }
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
            connectionError = "That does not look like an address. Try 192.168.1.50, " +
                "or scan the QR code on the TV."
            linkProblem = LinkDiagnostics.Verdict(
                LinkDiagnostics.Severity.PROBLEM,
                "That is not an address this phone can dial.",
                "It should look like 192.168.1.50 or 192.168.1.50:8080."
            )
            return
        }
        val (hostIp, port) = parsed
        // Catch the two mistakes that are invisible on screen — different network, or the
        // guest's own address — before spending ten seconds on a TCP timeout.
        val comparison = LinkDiagnostics.compare(hostIp, localIpAddress)
        if (comparison.severity == LinkDiagnostics.Severity.PROBLEM) {
            // Still allowed: the addresses might be a hotspot we cannot introspect. The
            // warning is shown, not enforced, because being wrong here is worse than slow.
            linkProblem = comparison
        } else {
            linkProblem = null
        }
        AppContainer.saveLastHost(this, "$hostIp:$port")
        clearSearchState()
        connectionError = null
        isConnectingGuest = true
        connectedHostDisplay = "$hostIp:$port"
        discovery.stopListening()

        guestClient?.disconnect()
        // Invalidate the old session's callbacks *before* the new one exists: the old
        // client's onDisconnected/onServerMessage can still fire on its own thread after
        // disconnect() returns, and without this they stomp the session that replaced them.
        guestGeneration++
        val gen = guestGeneration
        val requestedRoom = parseRoomToken(rawHostInput).orEmpty()
        guestRoomToken = requestedRoom
        val client = GuestClient(
            hostAddress = hostIp,
            port = port,
            roomToken = requestedRoom,
            guestId = guestId,
            guestName = name.ifBlank { "Guest" },
            sampleRate = AppContainer.getMicStreamer().currentSampleRate(),
            onConnected = {
                if (gen == guestGeneration) {
                    isConnectingGuest = false
                    isReconnectingGuest = false
                    linkProblem = null
                    appMode = AppMode.GUEST
                    // A reconnect re-sent the constructor's Join — sampled when the session
                    // started, so possibly a stale rate after a mic rate switch — and the
                    // host clears isMicOn on *every* Join (see reconnectGuest). If the mic
                    // is live, re-assert both or the badge lies while audio keeps flowing.
                    val streamer = AppContainer.getMicStreamer()
                    if (streamer.isActive()) {
                        guestClient?.send(
                            ClientToHost.Join(
                                guestName = guestName,
                                guestId = guestId,
                                roomToken = guestRoomToken,
                                sampleRate = streamer.currentSampleRate(),
                                protocolVersion = NetworkProtocol.PROTOCOL_VERSION
                            )
                        )
                        guestClient?.send(ClientToHost.MicToggle(true, guestId))
                    }
                }
            },
            onReconnecting = { attempt ->
                if (gen == guestGeneration) {
                    isReconnectingGuest = true
                    reconnectAttempt = attempt
                }
            },
            onServerMessage = { msg ->
                if (gen == guestGeneration) applyGuestMessage(msg)
            },
            onDisconnected = { reason ->
                if (gen == guestGeneration) {
                    isConnectingGuest = false
                    isReconnectingGuest = false
                    // Capture is bound to the socket: the host would drop the frames anyway,
                    // and a hot mic with no receiver is exactly how feedback starts.
                    disableMicStreaming(notifyHost = false)
                    if (appMode == AppMode.GUEST) {
                        appMode = AppMode.LOBBY
                        connectionError = reason ?: "Disconnected from host"
                        // The OS's own reason decides the verdict: refused means the
                        // host answered and nothing is listening; timeout means the
                        // packets never arrived (AP isolation). Blaming the router
                        // for a refused connect sends the user to the wrong place.
                        linkProblem = LinkDiagnostics.afterFailure(
                            LinkDiagnostics.compare(hostIp, localIpAddress),
                            reason
                        )
                    } else if (!reason.isNullOrBlank()) {
                        connectionError = reason
                        linkProblem = LinkDiagnostics.afterFailure(
                            LinkDiagnostics.compare(hostIp, localIpAddress),
                            reason
                        )
                    }
                }
            }
        )
        guestClient = client
        client.connect()
    }

    /**
     * Applies one host→guest message to the UI state.
     *
     * Extracted from the [GuestClient] constructor lambda so the connect path can
     * generation-guard it: a message delivered by a superseded session must not
     * stomp the state of the session that replaced it.
     */
    private fun applyGuestMessage(msg: HostToClient) {
        when (msg) {
            is HostToClient.Joined -> {
                guestRoomState = msg.roomState
                // The host tells us its version here: below v3 it would play
                // ADPCM frames as raw PCM, so the mic link stays uncompressed.
                micLink.hostProtocolVersion = msg.protocolVersion
                // Offer this phone's key capacity to the room's inventory right away.
                sendQuotaReport()
            }
            is HostToClient.RoomStateUpdate -> {
                guestRoomState = msg.roomState
            }
            is HostToClient.SearchResults -> {
                if (msg.requestId == activeSearchRequestId) {
                    isSearching = false
                    searchResults = msg.songs
                    searchError = msg.error
                    if (msg.hostKeyCount > 0) hostKeyCount = msg.hostKeyCount
                    // The note follows the answer: which door it came through (cache,
                    // the host, or another member's keys) plus the live inventory.
                    routeNoteInventory =
                        msg.searchedBy != "catalog" && msg.searchedBy != "cache"
                    routeNoteBase = searchedViaNote(msg.searchedBy)
                    refreshSearchNote()
                }
            }
            is HostToClient.ExecuteSearch -> {
                // The router picked this phone: run the query on our own keys and
                // send the answer home. The report that follows keeps the room's
                // inventory truthful about whatever we just spent.
                val query = msg.query.take(200)
                lifecycleScope.launch {
                    // The API call is blocking HTTP under the hood: on IO, or this
                    // phone's own UI freezes for the full round-trip every time the
                    // host delegates a search to it.
                    val result = runCatching {
                        withContext(Dispatchers.IO) {
                            AppContainer.getYouTubeApi(applicationContext)
                                .search(query).map { it.toSong() }
                        }
                    }
                    sendQuotaReport()
                    guestClient?.send(
                        result.fold(
                            onSuccess = { songs ->
                                ClientToHost.SearchExecuteResult(msg.requestId, songs, null)
                            },
                            onFailure = { err ->
                                ClientToHost.SearchExecuteResult(
                                    msg.requestId,
                                    emptyList(),
                                    err.message ?: "Search failed"
                                )
                            }
                        )
                    )
                }
            }
            is HostToClient.QuotaInventory -> {
                youtubeQuota = msg.entries
                refreshSearchNote()
            }
            is HostToClient.Error -> {
                // Transport/permission denials belong on the Room banner, not
                // under the search field — a kicked-refusal rendered as
                // "Search failed" makes the search look broken.
                masterMessage = msg.message
                masterMessageTone = Tone.Bad
            }
            is HostToClient.Pong -> Unit // measured inside GuestClient
            is HostToClient.MasterGranted -> {
                hasMasterControl = true
                masterMessage = "You have master control. Play, skip and volume are on your phone now."
                masterMessageTone = Tone.Good
                masterDeniedRetryMs = 0
            }
            is HostToClient.MasterDenied -> {
                hasMasterControl = false
                masterMessage = msg.reason
                masterMessageTone = Tone.Bad
                masterDeniedRetryMs = msg.retryAfterMs
            }
            is HostToClient.MasterChanged -> {
                // Somebody else's PIN beat ours, or they handed it back.
                if (msg.guestId == null || msg.guestId != guestId) {
                    hasMasterControl = false
                    // Drop the stale "you have master control" banner too — the
                    // banner shows whenever a message is set, so a surviving good
                    // message would lie after the grant is gone.
                    masterMessage = null
                }
            }
            is HostToClient.Removed -> {
                /*
                * Being removed is *not* a network failure. Without this branch the
                * guest would reconnect with jittered backoff, re-join the same
                * room, and the master would have to remove them twelve times.
                * So: stop reconnecting, say why, and land in the lobby.
                */
                wasRemovedReason = msg.reason.ifBlank { "You were removed from the room." }
                hasMasterControl = false
                masterMessage = null
                disableMicStreaming(notifyHost = false)
                guestClient?.leaveForGood()
                guestClient = null
                isConnectingGuest = false
                isReconnectingGuest = false
                appMode = AppMode.LOBBY
            }
            is HostToClient.JoinRejected -> {
                // A different room owns this QR, or this APK is too old.
                connectionError = msg.reason
                linkProblem = LinkDiagnostics.Verdict(
                    LinkDiagnostics.Severity.PROBLEM,
                    msg.reason,
                    if (msg.needsUpdate) "Install the newest APK from the release page, then join again."
                    else "Scan the QR code that is on the TV right now."
                )
                guestClient?.disconnect()
                guestClient = null
                appMode = AppMode.LOBBY
            }
        }
    }

    private fun disconnectGuest() {
        guestGeneration++ // any callback still in flight from this session is now stale
        disableMicStreaming(notifyHost = true)
        guestClient?.send(ClientToHost.Leave(guestId))
        guestClient?.disconnect()
        guestClient = null
        hasMasterControl = false
        masterMessage = null
        masterDeniedRetryMs = 0
        linkProblem = null
        clearSearchState()
        appMode = AppMode.LOBBY
    }

    /**
     * Two-step removal.
     *
     * Removing someone is irreversible from their side (they have to re-scan), and the
     * master is holding a phone, in a dark room, possibly mid-song. A single accidental tap
     * on "Remove" next to a name must not end someone's turn, so the request goes through a
     * confirmation that names the person.
     */
    private fun confirmKick(targetGuestId: String, name: String) {
        kickTarget = targetGuestId to name
    }

    private fun sendKick(targetGuestId: String) {
        guestClient?.send(
            ClientToHost.KickGuest(
                targetGuestId = targetGuestId,
                guestId = guestId,
                // Neutral: the kicker is the master guest, not the host. Blaming "the
                // host" in the removed phone's own lobby text accuses the wrong person.
                reason = "You were removed from the room."
            )
        )
        kickTarget = null
    }

    /**
     * Host-side member removal: this phone *is* the room, so it does the same bookkeeping
     * the KickGuest handler does on the wire, directly. Reachable from the guest strip
     * in the host console via the shared [kickTarget] confirmation dialog.
     */
    private fun hostKick(targetGuestId: String) {
        kickTarget = null
        val server = hostServer ?: return
        val rm = AppContainer.getRoomManager()
        val targetName = rm.guestNameFor(targetGuestId) ?: return
        val targetSocket = server.sessions.clientIdForGuest(targetGuestId)
        if (targetSocket != null) {
            // Queues the neutral "Removed" frame and flushes it before the socket dies.
            server.removeClient(targetSocket, "You were removed from the room.")
        }
        val afterKick = rm.leaveGuest(targetGuestId)
        server.broadcast(HostToClient.MasterChanged(afterKick.masterGuestId, afterKick.masterGuestName))
        broadcastState(afterKick)
        if (targetGuestId == pendingNextRequesterId) clearPendingNextRequester()
        Log.i(TAG, "Host removed guest $targetName ($targetGuestId)")
    }

    /**
     * Drops whoever holds master control and tells every guest.
     *
     * Used when the PIN changes, when the host revokes it by hand, and when the room ends.
     * The guest's own UI flips back to "ask the host" on the broadcast, so the host never
     * has to chase someone down.
     */
    private fun revokeMasterControl() {
        if (masterControl.current() == null && hostServer?.masterClientId == null) return
        masterControl.revoke()
        hostServer?.clearMaster()
        val state = AppContainer.getRoomManager().setMasterGuest(null)
        hostServer?.broadcast(HostToClient.MasterChanged(null, null))
        broadcastState(state)
    }

    /** Fingerprint of the room token, the only part of it that is ever broadcast. */
    private fun roomTokenFingerprint(): String {
        if (roomToken.isEmpty()) return ""
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(roomToken.toByteArray())
        return digest.take(4).joinToString("") { "%02x".format(it) }
    }

    /** Called by the lobby when a room beacon is tapped. */
    private fun joinNearbyRoom(room: DiscoveryPacket.Announcement) {
        pendingGuestNameForScan = guestName
        discovery.stopListening()
        connectAsGuest(guestName, "${room.address}:${room.port}")
    }

    /**
     * A guest's search.
     *
     * The routing decision is [MasterSearchPolicy]'s, not an inline `if`, because there are
     * four cases that look similar and one of them (a master who prefers their own keys but
     * has none) must fall back rather than fail:
     *
     *  - a pasted link/video id resolves locally on any phone, no network, no keys;
     *  - a plain guest asks the host, which is the only path that works without a key;
     *  - a master asks the host by default, borrowing the room's quota;
     *  - a master who switched "use my own keys" on spends their own, if they have one.
     */
    private fun performGuestSearch(query: String) {
        if (query.isBlank()) return
        isSearching = true
        searchError = null
        // Every search claims the id up front — including LOCAL ones, which never hit
        // the wire. Without that, a local search left the previous host-search id in
        // place, so a late answer to the *old* query passed the guard and clobbered the
        // fresh local results.
        val reqId = UUID.randomUUID().toString()
        activeSearchRequestId = reqId

        val route = MasterSearchPolicy.route(query)
        // Default = catalog: say so before the answer lands. YouTube wording is
        // reserved for the explicit "Search on YouTube instead" fallback.
        routeNoteBase = if (route == MasterSearchPolicy.Route.LOCAL) {
            MasterSearchPolicy.describe(route, hasMasterControl)
        } else {
            MasterSearchPolicy.SEARCHING_CATALOG
        }
        routeNoteInventory = false
        refreshSearchNote()

        if (route == MasterSearchPolicy.Route.LOCAL) {
            // A pasted link or bare id: resolves on this phone with no API call and
            // no keys — never routed, never cached, never counted against anyone.
            val localApi = AppContainer.getYouTubeApi(applicationContext)
            lifecycleScope.launch {
                // Links and bare ids resolve without I/O, but any fall-through to
                // the API does HTTP — keep it off Main either way.
                val res = runCatching {
                    withContext(Dispatchers.IO) { localApi.search(query).map { it.toSong() } }
                }
                withContext(Dispatchers.Main) {
                    // The user may have typed something else while this ran.
                    if (reqId != activeSearchRequestId) return@withContext
                    isSearching = false
                    res.fold(
                        onSuccess = { searchResults = it },
                        onFailure = { searchError = it.message ?: "Search failed" }
                    )
                }
            }
            return
        }

        hostSearch(query)
    }

    /**
     * Asks the host's router to answer. The router spends the host's keys first and
     * falls through to the next member with capacity — this phone's own keys are part
     * of that inventory via [sendQuotaReport], not a separate path.
     */
    private fun hostSearch(query: String) {
        val reqId = UUID.randomUUID().toString()
        activeSearchRequestId = reqId
        routeNoteBase = MasterSearchPolicy.SEARCHING_CATALOG
        routeNoteInventory = false
        refreshSearchNote()
        guestClient?.send(ClientToHost.SearchSongs(query, reqId, guestId))
    }

    /**
     * The guest's explicit "Search on YouTube instead" backup: same bar, but the
     * host runs the router ladder (quota keys) instead of the catalog answer.
     */
    private fun hostSearchYouTube(query: String) {
        if (query.isBlank()) return
        val reqId = UUID.randomUUID().toString()
        activeSearchRequestId = reqId
        routeNoteBase = MasterSearchPolicy.SEARCHING_YOUTUBE
        routeNoteInventory = true
        refreshSearchNote()
        guestClient?.send(ClientToHost.SearchSongs(query, reqId, guestId, youtube = true))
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

    /**
     * Starts capture and streaming.
     *
     * The guest phone does two things beyond reading the mic:
     *  1. asks for the communication audio path (the only one with a chance of hardware
     *     echo cancellation, see [MicStreamer]),
     *  2. runs a local leakage suppressor so a room full of speaker bleed does not get
     *     transmitted at all — the host's gate then only has to deal with real voice.
     */
    private fun enableMicStreaming() {
        val streamer = AppContainer.getMicStreamer()
        val suppressor = micSuppressor
        suppressor.reset()

        streamer.onAudioLevel = { level ->
            runOnUiThread { micLevel = level }
        }
        streamer.onAudioFrame = { pcm ->
            val frameLevel = MicEchoGate.rms(pcm)
            // Transmit only when the frame is the singer rather than the room.
            if (suppressor.shouldTransmit(frameLevel)) {
                // Adaptive compression: the transport's conflation counter says
                // whether the wire is keeping up; ADPCM costs a quarter of the
                // bytes and only engages when a v3 host can decode it.
                val (sent, conflated) = guestClient?.micStats() ?: (0L to 0L)
                val codec = micLink.chooseCodec(sent, conflated)
                // Guest-side volume: the gate above stays tuned to the raw mic,
                // and the boost runs before encode (encodeAudioFrame copies, so
                // MicGain's scratch buffer is free to reuse).
                val boosted = MicGain.boost(pcm, micGain)
                guestClient?.sendAudio(MicCodec.encode(codec, boosted))
            }
        }

        val started = streamer.start(this)
        if (started) {
            isMicOn = true
            micError = null
            micCapture = streamer.capture
            micNeedsHeadphones = !hasHeadphonesOrBluetooth()
            // Join *first*: the host resets isMicOn on every Join (a reconnect re-Join
            // included), so a MicToggle sent before it is silently undone — the badge
            // would say off while the frames keep flowing. The Join also refreshes the
            // host's view of this session's capture format, and must carry the *guest's*
            // room token (not this phone's stale host token) plus the protocol version.
            guestClient?.send(
                ClientToHost.Join(
                    guestName = guestName,
                    guestId = guestId,
                    roomToken = guestRoomToken,
                    sampleRate = streamer.currentSampleRate(),
                    protocolVersion = NetworkProtocol.PROTOCOL_VERSION
                )
            )
            guestClient?.send(
                ClientToHost.MicToggle(true, guestId)
            )
        } else if (streamer.isActive() || streamer.isStarting()) {
            // A start is already in flight (fast double tap). Leave the existing state
            // alone: the first call owns isMicOn and micError, and overwriting them here
            // would flash "could not open the microphone" on a mic that is about to work.
            isMicOn = true
            micError = null
        } else {
            isMicOn = false
            micError = if (ContextCompat.checkSelfPermission(
                    this, Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                "Could not open the microphone. Another app may be using it."
            } else {
                "Microphone permission is required to sing."
            }
        }
    }

    /**
     * True when audio is not coming out of the same speaker the mic is pointed at.
     * Wired headset or A2DP is enough; otherwise the guest is told why feedback happens.
     */
    /**
     * Whether audio is currently leaving through headphones or Bluetooth.
     *
     * `isWiredHeadsetOn` is deprecated *and* unreliable: since Android 6+ it only reports a
     * headset with a microphone, and many USB-C and dongle headsets report false. So this
     * asks the modern route — the audio framework's own output device list — and only then
     * falls back to the deprecated flags.
     *
     * The result is used for a *warning*, never a hard block, precisely because "unknown"
     * is a real answer here: telling someone they need headphones when they already have
     * them is worse than the echo the warning is trying to prevent.
     */
    private fun hasHeadphonesOrBluetooth(): Boolean {
        val am = getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return false
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            val routedElsewhere = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
                .any { device ->
                    when (device.type) {
                        android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                        android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
                        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                        android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
                        android.media.AudioDeviceInfo.TYPE_HEARING_AID,
                        android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
                        android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
                        else -> false
                    }
                }
            if (routedElsewhere) return true
        }
        @Suppress("DEPRECATION")
        return am.isWiredHeadsetOn || am.isBluetoothA2dpOn
    }

    private fun disableMicStreaming(notifyHost: Boolean) {
        AppContainer.getMicStreamer().apply {
            onAudioFrame = null
            onAudioLevel = null
            stop()
        }
        micSuppressor.reset()
        if (isMicOn && notifyHost) {
            guestClient?.send(ClientToHost.MicToggle(false, guestId))
        }
        isMicOn = false
        micLevel = 0f
        micCapture = null
        micNeedsHeadphones = false
    }

    private fun clearSearchState() {
        searchQuery = ""
        searchResults = emptyList()
        isSearching = false
        searchError = null
        activeSearchRequestId = null
        // Invalidate any in-flight host-mode search: its completion checks this counter.
        hostSearchSeq++
    }

    /** Clears the pending "next" request by both name and id — always as a pair. */
    private fun clearPendingNextRequester() {
        pendingNextRequester = null
        pendingNextRequesterId = null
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
        discovery.stop()
        // A configuration change recreates the activity without finishing it: the shared
        // audio player and mic streamer must survive that, or rotating the phone mid-song
        // kills the audio. Only a real teardown releases them.
        if (isFinishing) {
            AppContainer.shutdown()
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "OpenKaraoke"

        /** One *YouTube* SearchSongs per socket per this interval — quota is the
         * scarce resource. Catalog searches are deliberately not throttled. */
        private const val SEARCH_MIN_INTERVAL_MS = 1_500L

        /** How long a guest's stage message stays on the TV. */
        private const val STAGE_MESSAGE_VISIBLE_MS = 8_000L

        /** How often the master-control TTL sweep runs while hosting. */
        private const val MASTER_TTL_SWEEP_MS = 60_000L

        /**
         * How many songs may fail back-to-back before automatic skipping stops.
         * Three allows one genuinely broken video plus a fallback miss, while still
         * catching a dead connection long before the queue is consumed.
         */
        private const val MAX_CONSECUTIVE_FAILURES = 3

        /** Delegates to the unit-tested parser in [com.openkaraoke.network.HostAddress]. */
        fun parseHostAddress(input: String): Pair<String, Int>? =
            HostAddress.parse(input)?.let { it.host to it.port }

        fun parseRoomToken(input: String): String? = HostAddress.roomToken(input)
    }
}

/**
 * Change or remove the host PIN after onboarding.
 *
 * Deliberately small and self-explaining: a host opens this mid-party because a guest
 * asked for control, so it must not read like a security questionnaire.
 */
@Composable
private fun PinEditorDialog(
    hasPin: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onRemove: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (hasPin) "Change the master PIN" else "Set a master PIN") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "A guest can type this on their own phone to play, skip and change " +
                        "volume. Only one guest can hold it at a time, and it ends when they " +
                        "disconnect.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = {
                        pin = it.filter { c -> c.isDigit() }.take(PinVault.MAX_LENGTH)
                        error = null
                    },
                    label = { Text("New PIN (${PinVault.MIN_LENGTH}–${PinVault.MAX_LENGTH} digits)") },
                    singleLine = true,
                    shape = RoundedCornerShape(8.dp),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword
                    ),
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation()
                )
                if (pin.length >= PinVault.MIN_LENGTH && PinVault.isTooObvious(pin)) {
                    Text(
                        text = "Easy to guess — fine for a living room, weak for a public bar.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StagePalette.Amber
                    )
                }
                if (error != null) {
                    Text(
                        text = error!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    when {
                        pin.length < PinVault.MIN_LENGTH ->
                            error = "Use at least ${PinVault.MIN_LENGTH} digits."
                        else -> onSave(pin)
                    }
                }
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (hasPin) {
                    TextButton(onClick = onRemove) {
                        Text("Turn off", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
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
    private val onVideoEnded: () -> Unit,
    /** Lyrics of the current local catalog song (null = title card). */
    private val lyricsFlow: StateFlow<LyricsTimeline?> = MutableStateFlow(null),
    /** Playback clock for the lyric wipe. */
    private val positionFlow: StateFlow<Long> = MutableStateFlow(0L)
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
                val lyrics by lyricsFlow.collectAsState()
                val lyricsPositionMs by positionFlow.collectAsState()
                TvScreen(
                    roomState = roomState,
                    showQr = roomState.qrVisible,
                    enablePlayer = true,
                    onVideoEnded = onVideoEnded,
                    lyrics = lyrics,
                    lyricsPositionMs = lyricsPositionMs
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
