package com.openkaraoke.ui.tv

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.openkaraoke.ui.theme.StagePalette
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val TAG = "OpenKaraoke"

/** How long any single rendering mode may take before we escalate to the next one. */
private const val READY_TIMEOUT_MS = 10_000L

/** Page loads per rendering mode before escalating. */
private const val MAX_ATTEMPTS_PER_MODE = 2

/**
 * Rendering strategies, tried in order. Each one exists because of a documented
 * WebView/YouTube failure mode:
 *
 * 1. [API] – the normal YouTube IFrame *Player API* (YT.Player). Gives us events,
 *    pause/play and end-of-video detection.
 * 2. [PLAIN_IFRAME] – the bare `youtube.com/embed/...` iframe with `enablejsapi=1`,
 *    driven over `postMessage` instead of the JS API. Recovers from cases where
 *    `iframe_api` itself is blocked or never calls back.
 * 3. [NOCOOKIE] – the same embed on `youtube-nocookie.com`. Recovers from cookie /
 *    tracking-protection related "Video unavailable" blocks.
 * 4. [YOUTUBE_PAGE] – last resort, the real watch page inside the WebView. It shows
 *    YouTube's own error text (age restriction, region lock, …) instead of a black
 *    rectangle, so the failure is at least visible.
 *
 * If every mode fails, the host is told, and it tries a *different song* (alternate
 * backing track). See [onSongUnplayable] and [onVideoError].
 */
enum class PlaybackMode { API, PLAIN_IFRAME, NOCOOKIE, YOUTUBE_PAGE }

private enum class PlayerStatus { LOADING, READY, FAILED }

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubePlayerView(
    videoId: String,
    isPlaying: Boolean,
    volume: Float,
    onVideoEnded: () -> Unit,
    modifier: Modifier = Modifier,
    /** All rendering modes failed for this video (only fires once enough tries happened). */
    onSongUnplayable: (reason: String) -> Unit = {},
    /** Softer signal: a mode failed, but another fallback is being tried. */
    onVideoError: (String) -> Unit = {},
) {
    val latestOnEnded by rememberUpdatedState(onVideoEnded)
    val latestOnUnplayable by rememberUpdatedState(onSongUnplayable)
    val latestOnError by rememberUpdatedState(onVideoError)

    /*
     * The id travels into an iframe URL, an inline script and a loadUrl — every one of
     * those is a place a crafted id could break out of the markup. Restrict it to the
     * characters a YouTube id is made of before any of that happens; the wire already
     * validates ids, this is the last line before the WebView.
     */
    val safeVideoId = remember(videoId) {
        videoId.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }
    }

    var modeIndex by remember(videoId) { mutableStateOf(0) }
    val mode = PlaybackMode.entries[modeIndex]

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var status by remember(videoId) { mutableStateOf(PlayerStatus.LOADING) }
    var attempt by remember(videoId) { mutableStateOf(0) }
    var playerReady by remember(videoId) { mutableStateOf(false) }
    var loadedVideoId by remember(videoId) { mutableStateOf<String?>(null) }
    var message by remember(videoId) { mutableStateOf<String?>(null) }

    /** Move to the next rendering mode, or give up entirely. */
    fun escalate(reason: String) {
        playerReady = false
        attempt = 0
        if (modeIndex + 1 < PlaybackMode.entries.size) {
            modeIndex += 1
            status = PlayerStatus.LOADING
            message = "Trying another player (${modeIndex + 1}/${PlaybackMode.entries.size})…"
            Log.w(TAG, "Escalating to ${PlaybackMode.entries[modeIndex]} after: $reason")
            latestOnError(reason)
        } else {
            status = PlayerStatus.FAILED
            message = reason
            Log.w(TAG, "All playback modes failed for $videoId: $reason")
            latestOnUnplayable(reason)
        }
    }

    // Watchdog: escalate if this mode never becomes ready.
    LaunchedEffect(mode, attempt, playerReady) {
        if (playerReady) return@LaunchedEffect
        delay(READY_TIMEOUT_MS)
        if (!playerReady) {
            if (attempt + 1 < MAX_ATTEMPTS_PER_MODE && mode == PlaybackMode.API) {
                Log.w(TAG, "$mode not ready in ${READY_TIMEOUT_MS}ms, reloading")
                attempt += 1
            } else {
                escalate("The video player did not start.")
            }
        }
    }

    LaunchedEffect(mode, playerReady, videoId, isPlaying) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!playerReady) return@LaunchedEffect
        when (mode) {
            PlaybackMode.API -> {
                val escapedId = safeVideoId
                if (loadedVideoId != videoId) {
                    loadedVideoId = videoId
                    wv.evaluateJavascript(
                        "if (window.loadSong) window.loadSong('$escapedId', $isPlaying);", null
                    )
                } else {
                    wv.evaluateJavascript("if (window.setPlaying) window.setPlaying($isPlaying);", null)
                }
            }
            // Plain iframe modes are driven from inside the page (postMessage).
            PlaybackMode.PLAIN_IFRAME, PlaybackMode.NOCOOKIE ->
                wv.evaluateJavascript("if (window.setPlaying) window.setPlaying($isPlaying);", null)
            PlaybackMode.YOUTUBE_PAGE -> Unit
        }
    }

    LaunchedEffect(mode, playerReady, volume) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!playerReady || mode == PlaybackMode.YOUTUBE_PAGE) return@LaunchedEffect
        val volInt = (volume.coerceIn(0f, 1f) * 100f).roundToInt()
        wv.evaluateJavascript("if (window.setPlayerVolume) window.setPlayerVolume($volInt);", null)
    }

    Box(modifier = modifier.background(androidx.compose.ui.graphics.Color.Black)) {
        // The view lives inside the mode/attempt key, and its *own* DisposableEffect
        // owns destruction. Without that, swapping keys (escalate → new mode) replaced
        // the view while the factory silently overwrote webViewRef — the old WebView
        // was detached but never destroyed, leaking a full web engine per fallback.
        // FAILED drops the block too, which is how a crashed renderer gets destroyed
        // instead of lingering behind the overlay.
        if (status != PlayerStatus.FAILED) key(modeIndex, attempt) {
            // Per-key holder: survives recompositions of this key, dies with the key.
            val holder = remember { arrayOfNulls<WebView>(1) }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        setLayerType(View.LAYER_TYPE_HARDWARE, null)
                        setBackgroundColor(Color.BLACK)
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        setOnLongClickListener { true }
                        isVerticalScrollBarEnabled = false
                        isHorizontalScrollBarEnabled = false

                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        settings.setSupportZoom(false)
                        settings.builtInZoomControls = false
                        settings.allowFileAccess = true
                        settings.allowContentAccess = true
                        // Present a normal Chrome-on-Android identity: some embeds
                        // reject the default "wv" (WebView) user agent.
                        settings.userAgentString = settings.userAgentString
                            .replace("; wv", "")
                            .replace("Version/4.0 ", "")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        }

                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                Log.i(TAG, "[$mode] page finished: $url")
                                // The plain watch page cannot report PLAYING/ENDED via
                                // the API; poll the <video> element inside the page.
                                if (mode == PlaybackMode.YOUTUBE_PAGE) {
                                    post { status = PlayerStatus.READY; playerReady = true }
                                }
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                super.onReceivedError(view, request, error)
                                val description = error?.description?.toString().orEmpty()
                                Log.w(TAG, "[$mode] web error: $description url=${request?.url}")
                                if (request?.isForMainFrame == true) {
                                    post { escalate("Could not reach YouTube.") }
                                }
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                Log.e(TAG, "[$mode] renderer gone (crashed=${detail?.didCrash()})")
                                // Clear only if this is still the live view — a newer key
                                // may already have installed its own. The dead WebView is
                                // destroyed by the per-key DisposableEffect when the key
                                // changes (escalate) or the block leaves (FAILED).
                                if (view != null && webViewRef === view) webViewRef = null
                                post { escalate("The video engine restarted.") }
                                return true
                            }
                        }

                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onReady() {
                                    Log.i(TAG, "[$mode] player ready")
                                    post {
                                        playerReady = true
                                        status = PlayerStatus.READY
                                        message = null
                                        loadedVideoId = videoId
                                    }
                                }

                                @JavascriptInterface
                                fun onEnded() {
                                    post { latestOnEnded() }
                                }

                                @JavascriptInterface
                                fun onError(code: Int) {
                                    Log.w(TAG, "[$mode] player error $code")
                                    post {
                                        // 101/150 = embed blocked by the owner: a plain
                                        // iframe or no-cookie embed can still work, and if
                                        // not, a different video is needed.
                                        escalate(youtubeErrorMessage(code))
                                    }
                                }

                                @JavascriptInterface
                                fun onApiFailed() {
                                    Log.w(TAG, "[$mode] player script failed to load")
                                    post { escalate("The YouTube player script did not load.") }
                                }

                                @JavascriptInterface
                                fun onPlaying() {
                                    post { status = PlayerStatus.READY }
                                }
                            },
                            "KaraokeBridge"
                        )

                        val html = when (mode) {
                            PlaybackMode.API -> buildApiHtml(
                                videoId = safeVideoId,
                                volume = (volume.coerceIn(0f, 1f) * 100f).roundToInt(),
                                autoplay = isPlaying
                            )
                            PlaybackMode.PLAIN_IFRAME, PlaybackMode.NOCOOKIE -> buildIframeHtml(
                                videoId = safeVideoId,
                                host = if (mode == PlaybackMode.NOCOOKIE)
                                    "https://www.youtube-nocookie.com" else "https://www.youtube.com",
                                autoplay = isPlaying
                            )
                            PlaybackMode.YOUTUBE_PAGE ->
                                "https://www.youtube.com/watch?v=$safeVideoId"
                        }

                        if (mode == PlaybackMode.YOUTUBE_PAGE) {
                            loadUrl(html)
                        } else {
                            loadDataWithBaseURL(
                                "https://openkaraoke.app", html, "text/html", "utf-8", null
                            )
                        }
                        webViewRef = this
                    }.also { holder[0] = it }
                }
            )
            DisposableEffect(Unit) {
                onDispose {
                    val wv = holder[0]
                    holder[0] = null
                    if (wv != null) {
                        if (webViewRef === wv) webViewRef = null
                        runCatching {
                            wv.stopLoading()
                            (wv.parent as? ViewGroup)?.removeView(wv)
                            wv.destroy()
                        }
                    }
                }
            }
        }

        if (status == PlayerStatus.LOADING) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color(0xCC000000)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = StagePalette.Gold)
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = message ?: "Loading video…",
                        color = androidx.compose.ui.graphics.Color.White,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 22.sp)
                    )
                }
            }
        }

        if (status == PlayerStatus.FAILED) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color(0xF2000000)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(28.dp)
                ) {
                    Text(
                        text = message ?: "This video could not be played.",
                        color = androidx.compose.ui.graphics.Color.White,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 26.sp),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Trying another backing track, or skip to the next song.",
                        color = StagePalette.TextSecondary,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp)
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    TextButton(
                        onClick = {
                            modeIndex = 0
                            attempt = 0
                            playerReady = false
                            message = null
                            status = PlayerStatus.LOADING
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = StagePalette.Gold)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Try again", color = StagePalette.Gold)
                    }
                }
            }
        }
    }
}

private fun youtubeErrorMessage(code: Int): String = when (code) {
    2 -> "The video link is invalid."
    5 -> "The video player cannot play this format."
    100 -> "The video is unavailable or has been removed."
    101, 150 -> "The owner does not allow playing this video on other sites."
    153 -> "YouTube rejected the embed request."
    else -> "YouTube reported an error (code $code)."
}

/** Shared CSS: keeps the picture at 16:9 inside whatever box we are given. */
private const val STAGE_CSS = """
    html, body {
        margin: 0; padding: 0; width: 100%; height: 100%;
        background: #000000; overflow: hidden;
    }
    #stage { position: absolute; inset: 0; display: flex; align-items: center; justify-content: center; }
    #frame { position: relative; width: 100%; aspect-ratio: 16 / 9; max-height: 100%; }
    #player, #ytframe { width: 100%; height: 100%; }
    iframe { border: 0; }
"""

/**
 * Mode 1: the official IFrame Player API. `enablejsapi=1` and `origin` are required
 * for the API to talk to the frame at all; `host` lets us stay on youtube.com while
 * the page itself is served from a data URL.
 */
private fun buildApiHtml(videoId: String, volume: Int, autoplay: Boolean): String {
    // Last-line defence even though callers pass an already-filtered id: this string is
    // spliced into a <script> block, so only YouTube's id alphabet may survive.
    val id = videoId.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }
    return """
    <!DOCTYPE html>
    <html>
    <head>
        <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0">
        <meta name="referrer" content="strict-origin-when-cross-origin">
        <style>$STAGE_CSS</style>
    </head>
    <body>
        <div id="stage"><div id="frame"><div id="player"></div></div></div>
        <script>
            var player = null;
            var pendingVideo = '$id';
            var pendingPlay = ${if (autoplay) 1 else 0};
            var pendingVolume = $volume;
            var apiLoaded = false;

            setTimeout(function () {
                if (!apiLoaded && window.KaraokeBridge) window.KaraokeBridge.onApiFailed();
            }, 9000);

            function onYouTubeIframeAPIReady() {
                apiLoaded = true;
                player = new YT.Player('player', {
                    width: '100%',
                    height: '100%',
                    videoId: pendingVideo,
                    host: 'https://www.youtube.com',
                    playerVars: {
                        autoplay: ${if (autoplay) 1 else 0},
                        controls: 0, rel: 0, modestbranding: 1, playsinline: 1,
                        iv_load_policy: 3, fs: 0, disablekb: 1,
                        enablejsapi: 1,
                        origin: 'https://openkaraoke.app'
                    },
                    events: {
                        onReady: function (e) {
                            e.target.setVolume(pendingVolume);
                            if (pendingPlay) e.target.playVideo();
                            if (window.KaraokeBridge) window.KaraokeBridge.onReady();
                        },
                        onStateChange: function (e) {
                            if (!window.KaraokeBridge) return;
                            if (e.data === YT.PlayerState.ENDED) window.KaraokeBridge.onEnded();
                            if (e.data === YT.PlayerState.PLAYING) window.KaraokeBridge.onPlaying();
                        },
                        onError: function (e) { window.KaraokeBridge.onError(e.data); }
                    }
                });
            }

            window.loadSong = function (id, play) {
                pendingVideo = id; pendingPlay = play;
                if (!player || !player.loadVideoById) return;
                if (play) player.loadVideoById(id); else player.cueVideoById(id);
            };
            window.setPlaying = function (play) {
                pendingPlay = play;
                if (!player || !player.playVideo) return;
                if (play) player.playVideo(); else player.pauseVideo();
            };
            window.setPlayerVolume = function (v) {
                pendingVolume = v;
                if (player && player.setVolume) player.setVolume(v);
            };
            window.addEventListener('online', function () { if (!player) location.reload(); });
        </script>
        <script src="https://www.youtube.com/iframe_api"
                onerror="if (window.KaraokeBridge) window.KaraokeBridge.onApiFailed();"></script>
    </body>
    </html>
""".trimIndent()
}

/**
 * Modes 2 and 3: a bare embed iframe controlled by `postMessage` — no `iframe_api`
 * script at all. `enablejsapi=1` makes the player emit `onStateChange` messages, so
 * we still detect playback, end-of-video and errors.
 */
private fun buildIframeHtml(videoId: String, host: String, autoplay: Boolean): String {
    val params = buildString {
        append("enablejsapi=1")
        append("&playsinline=1&controls=0&rel=0&modestbranding=1&iv_load_policy=3&fs=0")
        append("&origin=https%3A%2F%2Fopenkaraoke.app")
        // NOTE: no `mute` parameter. WebKit historically refuses the whole autoplay
        // attribute set when `mute` is present with a non-1 value, so `&mute=0` could
        // stop mode 2 from ever starting. Unmuted autoplay is fine after a user gesture.
        if (autoplay) append("&autoplay=1")
    }
    return """
        <!DOCTYPE html>
        <html>
        <head>
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0">
            <meta name="referrer" content="strict-origin-when-cross-origin">
            <style>$STAGE_CSS</style>
        </head>
        <body>
            <div id="stage"><div id="frame">
                <iframe id="ytframe"
                        src="$host/embed/$videoId?$params"
                        allow="autoplay; encrypted-media; picture-in-picture"
                        allowfullscreen></iframe>
            </div></div>
            <script>
                var frame = document.getElementById('ytframe');
                var origin = '$host';
                var ready = false;
                var playing = ${if (autoplay) "true" else "false"};

                function send(func, args) {
                    if (!frame || !frame.contentWindow) return;
                    frame.contentWindow.postMessage(
                        JSON.stringify({ event: 'command', func: func, args: args || [] }),
                        origin
                    );
                }

                // Ask the player to start reporting state.
                var listen = setInterval(function () {
                    if (!frame || !frame.contentWindow) return;
                    frame.contentWindow.postMessage(
                        JSON.stringify({ event: 'listening', id: 1, channel: 'widget' }), origin
                    );
                }, 250);

                window.setPlaying = function (play) {
                    playing = play;
                    send(play ? 'playVideo' : 'pauseVideo');
                };
                // Modes 2/3 drive the player over postMessage; volume must go the same
                // way or the host's slider silently does nothing on the fallback paths.
                window.setPlayerVolume = function (v) { send('setVolume', [v]); };

                window.addEventListener('message', function (e) {
                    if (e.origin !== origin) return;
                    var data;
                    try { data = JSON.parse(e.data); } catch (err) { return; }
                    if (!data || !data.event) return;
                    // First sign of life from the player.
                    if (!ready) {
                        ready = true;
                        if (window.KaraokeBridge) window.KaraokeBridge.onReady();
                        if (playing) send('playVideo');
                    }
                    if (data.event === 'onStateChange') {
                        if (data.info === 0 && window.KaraokeBridge) window.KaraokeBridge.onEnded();
                        if (data.info === 1 && window.KaraokeBridge) window.KaraokeBridge.onPlaying();
                    }
                    if (data.event === 'onError' && window.KaraokeBridge) {
                        window.KaraokeBridge.onError(data.info);
                    }
                });

                // If the embed never reported back, surface it so the app can escalate.
                setTimeout(function () {
                    if (!ready && window.KaraokeBridge) window.KaraokeBridge.onApiFailed();
                }, 9000);
            </script>
        </body>
        </html>
    """.trimIndent()
}
