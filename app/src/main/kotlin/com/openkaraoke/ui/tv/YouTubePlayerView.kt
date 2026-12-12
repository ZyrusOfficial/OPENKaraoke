package com.openkaraoke.ui.tv

import android.annotation.SuppressLint
import android.graphics.Color
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt

/**
 * Hosts the official YouTube IFrame Player API inside a WebView.
 * No stream extraction is used. Synchronizes playback state and volume,
 * and invokes [onVideoEnded] when a song completes.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubePlayerView(
    videoId: String,
    isPlaying: Boolean,
    volume: Float,
    onVideoEnded: () -> Unit,
    modifier: Modifier = Modifier
) {
    val latestOnEnded by rememberUpdatedState(onVideoEnded)
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var playerReady by remember { mutableStateOf(false) }
    var loadedVideoId by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                loadUrl("about:blank")
                stopLoading()
                destroy()
            }
            webViewRef = null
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

    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(Color.BLACK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.cacheMode = WebSettings.LOAD_DEFAULT
                webChromeClient = WebChromeClient()
                webViewClient = WebViewClient()
                addJavascriptInterface(
                    object {
                        @JavascriptInterface
                        fun onReady() {
                            post { playerReady = true }
                        }

                        @JavascriptInterface
                        fun onEnded() {
                            post { latestOnEnded() }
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
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0">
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
                #player {
                    width: 100%;
                    height: 100%;
                }
            </style>
        </head>
        <body>
            <div id="player"></div>
            <script src="https://www.youtube.com/iframe_api"></script>
            <script>
                var player = null;
                var pendingVideo = '$initialVideoId';
                var pendingPlay = $autoplay;
                var pendingVolume = $initialVolume;

                function onYouTubeIframeAPIReady() {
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
                            origin: 'https://openkaraoke.app'
                        },
                        events: {
                            onReady: function(event) {
                                event.target.setVolume(pendingVolume);
                                if (pendingPlay) {
                                    event.target.playVideo();
                                }
                                if (window.KaraokeBridge) {
                                    window.KaraokeBridge.onReady();
                                }
                            },
                            onStateChange: function(event) {
                                if (event.data === YT.PlayerState.ENDED && window.KaraokeBridge) {
                                    window.KaraokeBridge.onEnded();
                                }
                            }
                        }
                    });
                }

                window.loadSong = function(videoId, shouldPlay) {
                    pendingVideo = videoId;
                    pendingPlay = shouldPlay;
                    if (!player || !player.loadVideoById) return;
                    if (shouldPlay) {
                        player.loadVideoById(videoId);
                    } else {
                        player.cueVideoById(videoId);
                    }
                };

                window.setPlaying = function(shouldPlay) {
                    pendingPlay = shouldPlay;
                    if (!player || !player.playVideo) return;
                    if (shouldPlay) {
                        player.playVideo();
                    } else {
                        player.pauseVideo();
                    }
                };

                window.setPlayerVolume = function(vol) {
                    pendingVolume = vol;
                    if (player && player.setVolume) {
                        player.setVolume(vol);
                    }
                };
            </script>
        </body>
        </html>
    """.trimIndent()
}
