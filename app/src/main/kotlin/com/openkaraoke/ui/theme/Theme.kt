package com.openkaraoke.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Colour system.
 *
 * Deliberately **not** a purple/indigo Compose default and deliberately not a gradient
 * showcase. Karaoke happens in a dark living room with a bright TV in it, so:
 *
 *  - surfaces are near-black with a warm cast, not blue-grey — a blue-grey panel next to a
 *    warm tungsten lamp reads as "cheap app";
 *  - there is exactly one accent (a signal red, the colour of a record button and a
 *    karaoke mic LED) and one supporting warm amber for "live/queued" states;
 *  - state is never carried by colour alone: every accent also has an icon or a label
 *    (accessibility checklist: no colour-only state).
 *
 * Contrast: body text `#F3EFEA` on `#0B0A0D` is ~17:1; secondary `#A9A29B` is ~7:1;
 * muted `#8C847D` is ~4.9:1 — all above the 4.5:1 floor. The accent is only used for
 * fills under white text (4.8:1), never for small text on a dark surface.
 */
object StagePalette {
    // Neutral ramp (warm, low chroma)
    val Obsidian = Color(0xFF0B0A0D)
    val Surface = Color(0xFF141216)
    val SurfaceElevated = Color(0xFF1D1A1F)
    val SurfaceSunken = Color(0xFF08070A)
    val Border = Color(0xFF332E36)
    val BorderStrong = Color(0xFF4A434E)

    // Accent: signal red. One accent, used sparingly.
    val Signal = Color(0xFFE23A4E)
    val SignalPressed = Color(0xFFB92A3C)
    val SignalMuted = Color(0x33E23A4E)

    // Support: amber for "queued / waiting", green for "connected / on key"
    val Amber = Color(0xFFF0A02A)
    val Emerald = Color(0xFF35C58C)

    val Error = Color(0xFFFF6B7A)

    /**
     * Back-compat aliases used by the TV stage and the WebView player, which were not part
     * of the redesign. Keeping them as names over the new tokens means the palette has one
     * source of truth instead of two reds that drift apart.
     */
    val Gold: Color get() = Amber
    val CrimsonError: Color get() = Error
    val OnError = Color(0xFF2A0509)

    val TextPrimary = Color(0xFFF3EFEA)
    val TextSecondary = Color(0xFFA9A29B)
    val TextMuted = Color(0xFF8C847D)
    val OnSignal = Color(0xFFFFFFFF)
}

val DarkColors = darkColorScheme(
    primary = StagePalette.Signal,
    onPrimary = StagePalette.OnSignal,
    primaryContainer = StagePalette.SignalMuted,
    onPrimaryContainer = Color(0xFFFFD9DD),
    secondary = StagePalette.Amber,
    onSecondary = Color(0xFF231500),
    secondaryContainer = Color(0x33F0A02A),
    onSecondaryContainer = Color(0xFFFFE2B8),
    tertiary = StagePalette.Emerald,
    onTertiary = Color(0xFF04231A),
    background = StagePalette.Obsidian,
    onBackground = StagePalette.TextPrimary,
    surface = StagePalette.Surface,
    onSurface = StagePalette.TextPrimary,
    surfaceVariant = StagePalette.SurfaceElevated,
    onSurfaceVariant = StagePalette.TextSecondary,
    outline = StagePalette.Border,
    outlineVariant = StagePalette.Border,
    error = StagePalette.Error,
    onError = StagePalette.OnError,
    errorContainer = Color(0x33FF6B7A),
    onErrorContainer = Color(0xFFFFDADD),
)

val LightColors = lightColorScheme(
    primary = StagePalette.Signal,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDADE),
    onPrimaryContainer = Color(0xFF3F0010),
    secondary = Color(0xFF8A5A00),
    onSecondary = Color.White,
    background = Color(0xFFFBF7F3),
    onBackground = Color(0xFF1B171C),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1B171C),
    surfaceVariant = Color(0xFFF2EDE8),
    onSurfaceVariant = Color(0xFF4C454B),
    outline = Color(0xFF7E757C),
    outlineVariant = Color(0xFFD8D0CA),
    error = Color(0xFFB3212F),
    onError = Color.White,
)

/** TV scheme: same hues, but surfaces go fully black so the panel does not glow. */
val TvColors = darkColorScheme(
    primary = StagePalette.Signal,
    onPrimary = StagePalette.OnSignal,
    primaryContainer = StagePalette.SignalMuted,
    onPrimaryContainer = Color(0xFFFFD9DD),
    secondary = StagePalette.Amber,
    onSecondary = Color(0xFF231500),
    background = Color(0xFF000000),
    onBackground = StagePalette.TextPrimary,
    surface = Color(0xFF0A090C),
    onSurface = StagePalette.TextPrimary,
    surfaceVariant = Color(0xFF16141A),
    onSurfaceVariant = StagePalette.TextSecondary,
    outline = StagePalette.Border,
    outlineVariant = StagePalette.Border,
    error = StagePalette.Error,
    onError = StagePalette.OnError,
)

/**
 * Type scale.
 *
 * Phone: two sizes are enough for titles (a 22 sp section title and an 18 sp row title),
 * body at 15–16 sp for readability in a dim room, and a monospace face for anything the
 * user has to read off the screen and type elsewhere (IP address, room code, PIN).
 *
 * TV: the 10-foot rule — nothing below 24 sp, titles at 44–64 sp.
 */
private val Display = FontFamily.Default
private val Mono = FontFamily.Monospace

val AppTypography = Typography(
    displayLarge = TextStyle(fontFamily = Display, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp),
    displayMedium = TextStyle(fontFamily = Display, fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
    displaySmall = TextStyle(fontFamily = Display, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
    headlineLarge = TextStyle(fontFamily = Display, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    headlineMedium = TextStyle(fontFamily = Display, fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    headlineSmall = TextStyle(fontFamily = Display, fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontFamily = Display, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontFamily = Display, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontFamily = Display, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontFamily = Display, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = Display, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = Display, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontFamily = Display, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontFamily = Display, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontFamily = Display, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
)

val TvTypography = Typography(
    displayLarge = TextStyle(fontFamily = Display, fontSize = 72.sp, lineHeight = 80.sp, fontWeight = FontWeight.Bold),
    displayMedium = TextStyle(fontFamily = Display, fontSize = 56.sp, lineHeight = 64.sp, fontWeight = FontWeight.Bold),
    displaySmall = TextStyle(fontFamily = Display, fontSize = 44.sp, lineHeight = 52.sp, fontWeight = FontWeight.Bold),
    headlineLarge = TextStyle(fontFamily = Display, fontSize = 44.sp, lineHeight = 52.sp, fontWeight = FontWeight.SemiBold),
    headlineMedium = TextStyle(fontFamily = Display, fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontFamily = Display, fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontFamily = Display, fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontFamily = Display, fontSize = 28.sp, lineHeight = 36.sp),
    bodyMedium = TextStyle(fontFamily = Display, fontSize = 24.sp, lineHeight = 32.sp),
    bodySmall = TextStyle(fontFamily = Display, fontSize = 20.sp, lineHeight = 28.sp),
    labelLarge = TextStyle(fontFamily = Display, fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Medium),
)

/** Monospace style for IPs, room codes and PINs. Exposed so screens agree. */
val MonoStyle: TextStyle = TextStyle(fontFamily = Mono, fontSize = 14.sp, letterSpacing = 0.5.sp)

/**
 * App theme.
 *
 * Dynamic colour (Android 12+) is available but **off by default**: the whole point of
 * this design is a dark, warm stage look, and Material You would repaint the app in the
 * user's wallpaper hue — which is exactly the "generic" result the redesign was meant to
 * avoid. The parameter exists so it can be opted into later behind a setting.
 */
@Composable
fun OpenKaraokeTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicDarkColorScheme(context)
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content
    )
}

@Composable
fun TvTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = TvColors,
        typography = TvTypography,
        shapes = AppShapes,
        content = content
    )
}

/** True when the device is set to dark mode; kept for the light-scheme path. */
@Composable
fun useSystemDark(): Boolean = isSystemInDarkTheme()

/** Spacing scale, in dp. Every screen uses these, never raw numbers. */
object Space {
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val xxxl = 48.dp
}
