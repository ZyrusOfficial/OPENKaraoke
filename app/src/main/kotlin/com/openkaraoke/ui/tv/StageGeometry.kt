package com.openkaraoke.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Pure layout math for the TV stage, extracted so it can be unit-tested without a
 * device or an emulator.
 */
object StageGeometry {

    /** Broadcast-standard 16:9. */
    const val TARGET_ASPECT = 16f / 9f

    /**
     * Size of the largest 16:9 rectangle that fits inside a [widthDp] x [heightDp]
     * container.
     *
     * A host phone in landscape is typically taller than 16:9 (e.g. 2400x1080 is
     * 2.22:1), so a video stretched to fill the whole screen is squashed
     * vertically. Letterboxing it keeps the picture undistorted and puts the spare
     * space into predictable black bars.
     */
    fun letterbox(widthDp: Float, heightDp: Float): Pair<Float, Float> {
        if (widthDp <= 0f || heightDp <= 0f) return 0f to 0f
        val containerAspect = widthDp / heightDp
        return if (containerAspect > TARGET_ASPECT) {
            // Wider than 16:9 → bars left/right; height is the limiter.
            (heightDp * TARGET_ASPECT) to heightDp
        } else {
            // Taller than 16:9 → bars top/bottom; width is the limiter.
            widthDp to (widthDp / TARGET_ASPECT)
        }
    }

    /** Total vertical black bar space (top + bottom) for a container, in dp. */
    fun verticalBarDp(widthDp: Float, heightDp: Float): Float {
        if (widthDp <= 0f || heightDp <= 0f) return 0f
        return (heightDp - letterbox(widthDp, heightDp).second).coerceAtLeast(0f)
    }

    /** Total horizontal black bar space (left + right) for a container, in dp. */
    fun horizontalBarDp(widthDp: Float, heightDp: Float): Float {
        if (widthDp <= 0f || heightDp <= 0f) return 0f
        return (widthDp - letterbox(widthDp, heightDp).first).coerceAtLeast(0f)
    }

    /** Share of the container height that ends up as bars, 0..100. */
    fun barPercent(widthDp: Float, heightDp: Float): Int {
        if (widthDp <= 0f || heightDp <= 0f) return 0
        return (verticalBarDp(widthDp, heightDp) / heightDp * 100f).roundToInt()
    }
}

/**
 * Centres [content] in a true 16:9 box inside the available space and paints the
 * remaining letterbox area black.
 *
 * This is the "compress it so it doesn't look stretched" fix: the stage is always
 * laid out at 16:9 within the real screen bounds, so neither the video nor the
 * overlays get squeezed to the phone's taller aspect ratio.
 */
@Composable
fun SixteenNineStage(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    BoxWithConstraints(modifier) {
        val (boxW, boxH) = StageGeometry.letterbox(maxWidth.value, maxHeight.value)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            if (boxW > 0f && boxH > 0f) {
                Box(modifier = Modifier.size(boxW.dp, boxH.dp)) {
                    content()
                }
            }
        }
    }
}

/**
 * Width, in pixels, of the stage when it has to be pre-distorted for a mirroring
 * path that stretches the phone frame back to 16:9.
 *
 * We lay the whole 16:9 UI out at this width (and at the screen's full height),
 * then draw it across the phone's real width. On the phone the picture is
 * therefore distorted to fill the whole panel (no black bars, no 16:9 box), and
 * the TV/dongle's stretch puts it back to correct geometry.
 */
fun mirrorStageWidthPx(screenHeightPx: Int): Int =
    (screenHeightPx * StageGeometry.TARGET_ASPECT).roundToInt()
