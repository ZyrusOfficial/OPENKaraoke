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
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.openkaraoke.ui.theme.StagePalette
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val TAG = "OpenKaraoke"

/** How long the IFrame API may take before we reload the WebView. */
private const val READY_TIMEOUT_MS = 12_000L

/** Total page loads before we give up and show the manual retry UI. */
private const val MAX_ATTEMPTS = 3

private enum class PlayerStatus { LOADING, READY, FAILED }

/**
 * Hosts the official YouTube IFrame Player API inside a WebView.
 *
 * No stream extraction is used. Playback state and volume are synchronised, and
 * [onVideoEnded] fires when a song finishes.
 *
 * Robustness (a bare WebView flaps on some phones / webviews):
 * - the page is reloaded automatically if the IFrame API is not ready in time,
 * - a dead WebView renderer process is detected and recovers,
 * - a YouTube player error (deleted/private/embed-blocked video) is surfaced to the
 *   caller and shown as an overlay instead of a silent black rectangle,
 * - the video area always keeps a 16:9 shape so nothing is squashed.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubePlayerView(
    videoId: String,
    isPlaying: Boolean,
    volume: Float,
    onVideoEnded: () -> Unit,
    modifier: Modifier = Modifier,
    onVideoError: (String) -> Unit = {}
) {
    val latestOnEnded by rememberUpdatedState(onVideoEnded)
    val latestOnError by rememberUpdatedState(onVideoError)

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var status by remember(videoId) { mutableStateOf(PlayerStatus.LOADING) }
    var attempt by remember(videoId) { mutableStateOf(0) }
    var playerReady by remember(videoId) { mutableStateOf(false) }
    var loadedVideoId by remember(videoId) { mutableStateOf<String?>(null) }
    var errorMessage by remember(videoId) { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                loadUrl("about:blank")
                destroy()
            }
            webViewRef = null
        }
    }

    // Watchdog: if the API never becomes ready, reload the page (up to MAX_ATTEMPTS).
    LaunchedEffect(attempt, playerReady) {
        if (playerReady) return@LaunchedEffect
        delay(READY_TIMEOUT_MS)
        if (!playerReady) {
            if (attempt + 1 < MAX_ATTEMPTS) {
                Log.w(TAG, "YouTube IFrame not ready after ${READY_TIMEOUT_MS}ms, reload #${attempt + 2}")
                attempt += 1
            } else {
                Log.w(TAG, "YouTube IFrame failed after $MAX_ATTEMPTS attempts")
                errorMessage = "The video player did not start."
                status = PlayerStatus.FAILED
                latestOnError("Player did not start")
            }
        }
    }

    LaunchedEffect(playerReady, videoId, isPlaying) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!playerReady) return@LaunchedEffect
        val escapedId = videoId.replace("'", "")
        if (loadedVideoId != videoId) {
            loadedVideoId = videoId
            wv.evaluateJavascript("if (window.loadSong) window.loadSong('$escapedId', $isPlaying);", null)
        } else {
            wv.evaluateJavascript("if (window.setPlaying) window.setPlaying($isPlaying);", null)
        }
    }

    LaunchedEffect(playerReady, volume) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!playerReady) return@LaunchedEffect
        val volInt = (volume.coerceIn(0f, 1f) * 100f).roundToInt()
        wv.evaluateJavascript("if (window.setPlayerVolume) window.setPlayerVolume($volInt);", null)
    }

    Box(modifier = modifier.background(ComposeColor.Black)) {
        // key(attempt) throws the WebView away and builds a fresh one on retry.
        key(attempt) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        // Hardware layer + opaque background: a software-layered or
                        // transparent WebView renders black video on many devices.
                        setLayerType(View.LAYER_TYPE_HARDWARE, null)
                        setBackgroundColor(Color.BLACK)
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        setOnLongClickListener { true } // no long-press text selection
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
                        @Suppress("DEPRECATION")
                        settings.allowFileAccessFromFileURLs = false
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        }

                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                Log.i(TAG, "WebView page finished: $url")
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                super.onReceivedError(view, request, error)
                                val description = error?.description?.toString().orEmpty()
                                Log.w(TAG, "WebView error: $description url=${request?.url}")
                                // Only the main document failing is fatal; sub-resource
                                // failures (fonts, thumbnails) are ignored.
                                if (request?.isForMainFrame == true) {
                                    post {
                                        errorMessage = "Could not reach YouTube."
                                        if (attempt + 1 < MAX_ATTEMPTS) {
                                            attempt += 1
                                        } else {
                                            status = PlayerStatus.FAILED
                                            latestOnError(description)
                                        }
                                    }
                                }
                            }

                            // The WebView renderer can be killed under memory pressure.
                            // Signature changed in API 26; we target 28+.
                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                Log.e(TAG, "WebView renderer gone (crashed=${detail?.didCrash()}), rebuilding")
                                webViewRef = null
                                post {
                                    errorMessage = "The video engine restarted."
                                    if (attempt + 1 < MAX_ATTEMPTS) {
                                        playerReady = false
                                        status = PlayerStatus.LOADING
                                        attempt += 1
                                    } else {
                                        status = PlayerStatus.FAILED
                                        latestOnError("Renderer gone")
                                    }
                                }
                                return true // we handled it; do not kill the app
                            }
                        }

                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onReady() {
                                    Log.i(TAG, "YouTube IFrame player ready")
                                    post {
                                        playerReady = true
                                        status = PlayerStatus.READY
                                        errorMessage = null
                                    }
                                }

                                @JavascriptInterface
                                fun onEnded() {
                                    post { latestOnEnded() }
                                }

                                @JavascriptInterface
                                fun onError(code: Int) {
                                    Log.w(TAG, "YouTube player error code=$code")
                                    post {
                                        errorMessage = youtubeErrorMessage(code)
                                        status = PlayerStatus.FAILED
                                        latestOnError("YouTube error $code")
                                    }
                                }

                                @JavascriptInterface
                                fun onApiFailed() {
                                    Log.w(TAG, "YouTube IFrame API script failed to load")
                                    post {
                                        if (attempt + 1 < MAX_ATTEMPTS) {
                                            attempt += 1
                                        } else {
                                            errorMessage = "YouTube could not be reached."
                                            status = PlayerStatus.FAILED
                                            latestOnError("IFrame API failed")
                                        }
                                    }
                                }
                            },
                            "KaraokeBridge"
                        )

                        val html = buildYouTubeIFrameHtml(
                            initialVideoId = videoId.replace("'", ""),
                            initialVolume = (volume.coerceIn(0f, 1f) * 100f).roundToInt(),
                            autoplay = isPlaying
                        )
                        loadedVideoId = videoId
                        loadDataWithBaseURL("https://openkaraoke.app", html, "text/html", "utf-8", null)
                        webViewRef = this
                    }
                }
            )
        }

        if (status == PlayerStatus.LOADING) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ComposeColor(0xCC000000)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = StagePalette.Gold)
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = if (attempt == 0) "Loading video…" else "Retrying video… (${attempt + 1}/$MAX_ATTEMPTS)",
                        color = ComposeColor.White,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 22.sp)
                    )
                }
            }
        }

        if (status == PlayerStatus.FAILED) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ComposeColor(0xF2000000)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(28.dp)
                ) {
                    Text(
                        text = errorMessage ?: "This video could not be played.",
                        color = ComposeColor.White,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 26.sp),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Check this device's internet connection, or skip to the next song.",
                        color = StagePalette.TextSecondary,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp)
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    TextButton(
                        onClick = {
                            attempt = 0
                            playerReady = false
                            errorMessage = null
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
    else -> "YouTube reported an error (code $code)."
}

private fun buildYouTubeIFrameHtml(
    initialVideoId: String,
    initialVolume: Int,
    autoplay: Boolean
): String {
    val autoVal = if (autoplay) 1 else 0
    return """
        <!DOCTYPE html>
        <html>
        <head>
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
            <meta name="referrer" content="strict-origin-when-cross-origin">
            <style>
                html, body {
                    margin: 0;
                    padding: 0;
                    width: 100%;
                    height: 100%;
                    background: #000000;
                    overflow: hidden;
                }
                /* Keep the player in its native 16:9 frame and centre it, so a
                   differently-shaped container never squashes the picture. */
                #stage {
                    position: absolute;
                    inset: 0;
                    display: flex;
                    align-items: center;
                    justify-content: center;
                }
                #frame {
                    position: relative;
                    width: 100%;
                    aspect-ratio: 16 / 9;
                    max-height: 100%;
                }
                #player {
                    width: 100%;
                    height: 100%;
                }
                iframe { border: 0; }
            </style>
        </head>
        <body>
            <div id="stage"><div id="frame"><div id="player"></div></div></div>
            <script>
                var player = null;
                var pendingVideo = '$initialVideoId';
                var pendingPlay = $autoplay;
                var pendingVolume = $initialVolume;
                var apiLoaded = false;

                // Watchdog: the API script is fetched from youtube.com; on a flaky
                // connection the callback never fires and the stage stays black.
                setTimeout(function () {
                    if (!apiLoaded && window.KaraokeBridge && window.KaraokeBridge.onApiFailed) {
                        window.KaraokeBridge.onApiFailed();
                    }
                }, 9000);

                function onYouTubeIframeAPIReady() {
                    apiLoaded = true;
                    player = new YT.Player('player', {
                        width: '100%',
                        height: '100%',
                        videoId: pendingVideo,
                        playerVars: {
                            autoplay: $autoVal,
                            controls: 0,
                            rel: 0,
                            modestbranding: 1,
                            playsinline: 1,
                            iv_load_policy: 3,
                            fs: 0,
                            disablekb: 1,
                            origin: 'https://openkaraoke.app'
                        },
                        events: {
                            onReady: function (event) {
                                event.target.setVolume(pendingVolume);
                                if (pendingPlay) {
                                    event.target.playVideo();
                                }
                                if (window.KaraokeBridge) {
                                    window.KaraokeBridge.onReady();
                                }
                            },
                            onStateChange: function (event) {
                                if (event.data === YT.PlayerState.ENDED && window.KaraokeBridge) {
                                    window.KaraokeBridge.onEnded();
                                }
                            },
                            onError: function (event) {
                                if (window.KaraokeBridge) {
                                    window.KaraokeBridge.onError(event.data);
                                }
                            }
                        }
                    });
                }

                window.loadSong = function (videoId, shouldPlay) {
                    pendingVideo = videoId;
                    pendingPlay = shouldPlay;
                    if (!player || !player.loadVideoById) return;
                    if (shouldPlay) {
                        player.loadVideoById(videoId);
                    } else {
                        player.cueVideoById(videoId);
                    }
                };

                window.setPlaying = function (shouldPlay) {
                    pendingPlay = shouldPlay;
                    if (!player || !player.playVideo) return;
                    if (shouldPlay) {
                        player.playVideo();
                    } else {
                        player.pauseVideo();
                    }
                };

                window.setPlayerVolume = function (vol) {
                    pendingVolume = vol;
                    if (player && player.setVolume) {
                        player.setVolume(vol);
                    }
                };

                // If the IFrame API fails to load (offline / blocked), recover once the
                // page is back online instead of staying black forever.
                window.addEventListener('online', function () {
                    if (!player) { location.reload(); }
                });
            </script>
            <script src="https://www.youtube.com/iframe_api"
                    onerror="if (window.KaraokeBridge && window.KaraokeBridge.onApiFailed) window.KaraokeBridge.onApiFailed();"></script>
        </body>
        </html>
    """.trimIndent()
}
