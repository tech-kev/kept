package de.techkev.kept.watch.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme

private val KeptScheme = ColorScheme(
    primary = Color(0xFFFBBC04),
    primaryDim = Color(0xFFE0A800),
    primaryContainer = Color(0xFF41331C),
    onPrimary = Color(0xFF202124),
    onPrimaryContainer = Color(0xFFFEEFC3),
    surfaceContainer = Color(0xFF2D2E30),
    surfaceContainerLow = Color(0xFF202124),
    surfaceContainerHigh = Color(0xFF3C4043),
    onSurface = Color(0xFFE8EAED),
    onSurfaceVariant = Color(0xFFBDC1C6)
)

@Composable
fun WatchTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = KeptScheme, content = content)

/** Farben einer Notiz auf der Uhr. Weiß gilt als Standard, sonst blendet die Uhr im Dunkeln. */
data class NoteTint(val container: Color, val text: Color, val secondary: Color) {
    companion object {
        private val Default = NoteTint(Color(0xFF2D2E30), Color(0xFFE8EAED), Color(0xFFBDC1C6))

        fun of(hex: String?): NoteTint {
            val rgb = hex?.removePrefix("#")?.toIntOrNull(16)?.takeIf { it != 0xFFFFFF } ?: return Default
            val red = rgb shr 16 and 0xFF
            val green = rgb shr 8 and 0xFF
            val blue = rgb and 0xFF
            // Gleiche Grenze wie src/app/utils/note-appearance.ts.
            val dark = 0.299 * red + 0.587 * green + 0.114 * blue < 128
            return NoteTint(
                Color(red, green, blue),
                if (dark) Color(0xFFE8EAED) else Color(0xFF202124),
                if (dark) Color(0xFFBDC1C6) else Color(0xFF4A4D51)
            )
        }
    }
}
