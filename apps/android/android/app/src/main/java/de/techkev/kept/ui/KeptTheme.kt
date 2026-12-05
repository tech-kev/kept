package de.techkev.kept.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Farben der nativen Bildschirme, angelehnt an das Kept-Frontend. */
object KeptColors {
    val Yellow = Color(0xFFFBBC04)
    val YellowSoft = Color(0xFFFEEFC3)
    val Blue = Color(0xFF1A73E8)
    val DarkSurface = Color(0xFF202124)
    val DarkCard = Color(0xFF2D2E30)
}

private val LightScheme = lightColorScheme(
    primary = KeptColors.Blue,
    onPrimary = Color.White,
    secondary = KeptColors.Yellow,
    secondaryContainer = KeptColors.YellowSoft,
    onSecondaryContainer = Color(0xFF3C4043),
    background = Color(0xFFFFFBF6),
    surface = Color.White,
    surfaceContainer = Color(0xFFF8F4EC),
    onSurface = Color(0xFF202124),
    onSurfaceVariant = Color(0xFF5F6368),
    outline = Color(0xFFDADCE0),
    error = Color(0xFFD93025)
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF062E6F),
    secondary = KeptColors.Yellow,
    secondaryContainer = Color(0xFF41331C),
    onSecondaryContainer = KeptColors.YellowSoft,
    background = KeptColors.DarkSurface,
    surface = KeptColors.DarkCard,
    surfaceContainer = Color(0xFF28292C),
    onSurface = Color(0xFFE8EAED),
    onSurfaceVariant = Color(0xFF9AA0A6),
    outline = Color(0xFF5F6368),
    error = Color(0xFFF28B82)
)

@Composable
fun KeptTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkScheme else LightScheme,
        content = content
    )
}
