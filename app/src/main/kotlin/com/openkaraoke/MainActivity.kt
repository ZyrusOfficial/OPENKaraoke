package com.openkaraoke

import android.app.Presentation
import android.content.Context
import android.media.MediaRouter
import android.os.Bundle
import android.view.Display
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.theme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.openkaraoke.network.HostServer
import com.openkaraoke.ui.theme.OpenKaraokeTheme
import com.openkaraoke.ui.host.HostPhoneScreen
import com.openkaraoke.ui.guest.GuestPhoneScreen

/**
 * Main entry point. The app can run in two modes:
 *
 * 1. HOST — creates a room, shows a Presentation on the TV (Presentation API),
 *    runs a TCP server for guests, and shows remote controls on the phone.
 * 2. GUEST — scans the QR code, connects to the host, shows songs/mic/controls.
 *
 * The mode is selected by the user on first launch and stored in SharedPreferences.
 */
class MainActivity : ComponentActivity() {

    private var mediaRouter: MediaRouter? = null
    private var tvPresentation: TvPresentation? = null

    private var hostServer: HostServer? = null
    private var isHost: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        isHost = intent.getBooleanExtra("EXTRA_IS_HOST", true)

        setContent {
            OpenKaraokeTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = androidx.compose.material3.LocalColorScheme.current.background
                ) {
                    if (isHost) {
                        HostPhoneScreen(
                            isQrVisible = true,
                            onToggleQr = { /* toggle QR on TV */ },
                            onPlayPause = { /* toggle playback */ },
                            onSkip = { /* skip song */ },
                            onVolumeChanged = { level -> /* set volume */ },
                            onRemoveSong = { pos -> /* remove from queue */ },
                            onMoveSongUp = { pos -> /* move up in queue */ }
                        )
                    } else {
                        GuestPhoneScreen()
                    }
                }
            }
        }

        // Detect TV display and start server if host
        if (isHost) {
            setupMediaRouter()
            startHostServer(8080)
        }
    }

    private fun setupMediaRouter() {
        mediaRouter = getSystemService(Context.MEDIA_ROUTER_SERVICE) as MediaRouter
        val callback = object : MediaRouter.SimpleCallback() {
            override fun onRoutePresentationDisplayChanged(
                router: MediaRouter,
                route: MediaRouter.RouteInfo
            ) {
                val display = route.presentationDisplay
                if (display != null) {
                    showTvPresentation(display)
                } else {
                    dismissTvPresentation()
                }
            }
        }
        mediaRouter?.addCallback(
            MediaRouter.ROUTE_TYPE_LIVE_VIDEO,
            callback,
            MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN
        )
    }

    private fun showTvPresentation(display: Display) {
        dismissTvPresentation()
        tvPresentation = TvPresentation(this, display)
        tvPresentation?.show()
    }

    private fun dismissTvPresentation() {
        tvPresentation?.dismiss()
        tvPresentation = null
    }

    private fun startHostServer(port: Int) {
        hostServer = HostServer(
            context = this,
            port = port,
            onClientConnected = { clientId ->
                // Handle guest connected - broadcast room state
            },
            onClientDisconnected = { clientId ->
                // Handle guest disconnected
            },
            onClientMessage = { clientId, message ->
                // Handle message from guest
            }
        )
        hostServer?.start()
    }

    private fun stopHostServer() {
        hostServer?.stop()
        hostServer = null
    }

    override fun onDestroy() {
        stopHostServer()
        dismissTvPresentation()
        mediaRouter?.let { router ->
            // callbacks removed automatically when service is unbound
        }
        super.onDestroy()
    }
}

/**
 * Presentation shown on the external TV display. Uses the Presentation API
 * (android.app.Presentation) which renders on a secondary display separate
 * from the phone's screen.
 *
 * Since Presentation is a Dialog (not an Activity), we host Compose UI inside
 * a ComposeView added to a FrameLayout.
 */
class TvPresentation(context: Context, display: Display) : Presentation(context, display) {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val frameLayout = FrameLayout(context)
        val composeView = ComposeView(context)
        composeView.setContent {
            com.openkaraoke.ui.tv.TvScreen()
        }
        frameLayout.addView(
            composeView,
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        setContentView(frameLayout)
    }
}
