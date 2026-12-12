package com.openkaraoke.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object StagePalette {
    val Obsidian = Color(0xFF09090E)
    val Surface = Color(0xFF13131C)
    val SurfaceElevated = Color(0xFF1C1C28)
    val Border = Color(0xFF2B2B3C)
    val RoseAccent = Color(0xFFE11D62)
    val RoseDark = Color(0xFF9A124E)
    val Gold = Color(0xFFF59E0B)
    val Emerald = Color(0xFF10B981)
    val CrimsonError = Color(0xFFFF3B5C)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFB4B4C6)
    val TextMuted = Color(0xFF7A7A8E)
}

val OpenKaraokeColors = darkColorScheme(
    primary = StagePalette.RoseAccent,
    onPrimary = StagePalette.TextPrimary,
    primaryContainer = Color(0x33E11D62),
    onPrimaryContainer = Color(0xFFFFD9E3),
    secondary = StagePalette.Gold,
    onSecondary = Color(0xFF1A1200),
    background = StagePalette.Obsidian,
    onBackground = StagePalette.TextPrimary,
    surface = StagePalette.Surface,
    onSurface = StagePalette.TextPrimary,
    surfaceVariant = StagePalette.SurfaceElevated,
    onSurfaceVariant = StagePalette.TextSecondary,
    outline = StagePalette.Border,
    outlineVariant = StagePalette.Border,
    error = StagePalette.CrimsonError,
    onError = StagePalette.TextPrimary,
)

val TvColors = darkColorScheme(
    primary = StagePalette.RoseAccent,
    onPrimary = StagePalette.TextPrimary,
    primaryContainer = Color(0x33E11D62),
    onPrimaryContainer = Color(0xFFFFD9E3),
    secondary = StagePalette.Gold,
    onSecondary = Color(0xFF1A1200),
    background = Color(0xFF050508),
    onBackground = StagePalette.TextPrimary,
    surface = Color(0xFF0F0F16),
    onSurface = StagePalette.TextPrimary,
    surfaceVariant = Color(0xFF181822),
    onSurfaceVariant = StagePalette.TextSecondary,
    outline = StagePalette.Border,
    outlineVariant = StagePalette.Border,
    error = StagePalette.CrimsonError,
    onError = StagePalette.TextPrimary,
)

@Composable
fun OpenKaraokeTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = OpenKaraokeColors,
        typography = Typography(
            displayLarge = TextStyle(fontSize = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
            displayMedium = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold),
            titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold),
            titleMedium = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
            bodyLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Normal),
            bodyMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal),
            bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal),
            labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
        ),
        content = content
    )
}

@Composable
fun TvTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = TvColors,
        typography = Typography(
            displayLarge = TextStyle(fontSize = 56.sp, fontWeight = FontWeight.Bold),
            displayMedium = TextStyle(fontSize = 48.sp, fontWeight = FontWeight.Bold),
            // TV titles 48sp+ for 10-foot viewing
            titleLarge = TextStyle(fontSize = 48.sp, fontWeight = FontWeight.Bold),
            titleMedium = TextStyle(fontSize = 36.sp, fontWeight = FontWeight.SemiBold),
            // TV body text 28sp+
            bodyLarge = TextStyle(fontSize = 28.sp),
            bodyMedium = TextStyle(fontSize = 28.sp),
            labelLarge = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Medium),
        ),
        content = content
    )
}
