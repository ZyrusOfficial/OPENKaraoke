package com.openkaraoke.ui.theme

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Window size classes, hand-rolled.
 *
 * `androidx.compose.material3.adaptive` would do this, but it needs a `androidx.window`
 * dependency and a Compose BOM bump that this project does not otherwise need — for
 * four breakpoints that is a bad trade, and the guidance is explicit that **size classes
 * describe the window, not the device**. So: read the constraints once, derive the class,
 * pass it down via a CompositionLocal. Nothing asks "is this a tablet", and a phone in
 * split-screen or a foldable changing posture gets the right layout automatically.
 *
 * Breakpoints are the Material 3 ones: <600 compact, 600–840 medium, 840–1200 expanded,
 * ≥1200 large.
 */
enum class WindowWidth { Compact, Medium, Expanded, Large }

val LocalWindowWidth = compositionLocalOf { WindowWidth.Compact }

fun widthClassFor(width: Dp): WindowWidth = when {
    width < 600.dp -> WindowWidth.Compact
    width < 840.dp -> WindowWidth.Medium
    width < 1200.dp -> WindowWidth.Expanded
    else -> WindowWidth.Large
}

/**
 * Provides [LocalWindowWidth] to [content] and hands it the max width so a screen can
 * also cap its own content column on a wide window.
 */
@Composable
fun ProvideWindowSize(content: @Composable (maxWidth: Dp) -> Unit) {
    BoxWithConstraints {
        val widthClass = widthClassFor(maxWidth)
        CompositionLocalProvider(LocalWindowWidth provides widthClass) {
            content(maxWidth)
        }
    }
}

/**
 * Widest a reading column should get. On a large window, a form stretched to 1600 dp is
 * unreadable ("responsive at 1440" from the frontend checklist), so screens clamp.
 */
fun contentMaxWidth(widthClass: WindowWidth): Dp = when (widthClass) {
    WindowWidth.Compact -> 600.dp
    WindowWidth.Medium -> 680.dp
    WindowWidth.Expanded -> 820.dp
    WindowWidth.Large -> 920.dp
}

/** True when a navigation rail / side sheet is better than a bottom bar. */
fun useRail(widthClass: WindowWidth): Boolean =
    widthClass == WindowWidth.Expanded || widthClass == WindowWidth.Large

