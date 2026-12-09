package com.openkaraoke.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val OpenKaraokeColors = darkColorScheme(
    primary = 0xFF9A124E.toInt(),
    primaryContainer = 0x339A124E.toInt(),
    background = 0xFF0A0A0B.toInt(),
    surface = 0xFF141417.toInt(),
    surfaceVariant = 0xFF1E1E22.toInt(),
    onPrimary = 0xFFFFFFFF.toInt(),
    onBackground = 0xFFFFFFFF.toInt(),
    onSurface = 0xFFFFFFFF.toInt(),
    onSurfaceVariant = 0xFFB0B0B8.toInt(),
    error = 0xFFFF1744.toInt(),
)

val TvColors = darkColorScheme(
    primary = 0xFF9A124E.toInt(),
    primaryContainer = 0x339A124E.toInt(),
    background = 0xFF050506.toInt(),
    surface = 0xFF0F0F11.toInt(),
    surfaceVariant = 0xFF1A1A1E.toInt(),
    onPrimary = 0xFFFFFFFF.toInt(),
    onBackground = 0xFFFFFFFF.toInt(),
    onSurface = 0xFFFFFFFF.toInt(),
    onSurfaceVariant = 0xFFB0B0B8.toInt(),
    error = 0xFFFF1744.toInt(),
)

@Composable
fun OpenKaraokeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) OpenKaraokeColors else lightColorScheme(
        primary = 0xFF9A124E.toInt(),
        background = 0xFFFFFFFF.toInt(),
        surface = 0xFFF5F5F5.toInt(),
    )
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography(
            displayLarge = TextStyle(fontSize = 48.sp, fontWeight = FontWeight.Bold),
            displayMedium = TextStyle(fontSize = 36.sp, fontWeight = FontWeight.Bold),
            titleLarge = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold),
            titleMedium = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Medium),
            bodyLarge = TextStyle(fontSize = 16.sp),
            bodyMedium = TextStyle(fontSize = 14.sp),
            labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
        ),
        content = content
    )
}

@Composable
fun TvTheme(
    content: @Composable () -> Unit
) {
    val colorScheme = TvColors
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography(
            displayLarge = TextStyle(fontSize = 56.sp, fontWeight = FontWeight.Bold),
            displayMedium = TextStyle(fontSize = 48.sp, fontWeight = FontWeight.Bold),
            // TV titles must be 48sp+ per UI STYLE spec
            titleLarge = TextStyle(fontSize = 48.sp, fontWeight = FontWeight.Bold),
            titleMedium = TextStyle(fontSize = 48.sp, fontWeight = FontWeight.Bold),
            // TV other text must be 28sp+ per UI STYLE spec
            bodyLarge = TextStyle(fontSize = 28.sp),
            bodyMedium = TextStyle(fontSize = 28.sp),
            labelLarge = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Medium),
        ),
        content = content
    )
}
