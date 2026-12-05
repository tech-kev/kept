package de.techkev.kept.plugins

import android.graphics.Color
import android.os.Build
import androidx.core.view.WindowCompat
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin

/**
 * Färbt die Navigationsleiste passend zur geöffneten Notiz ein (aufgerufen von
 * web/kept-android-shell.js) und stellt den Ausgangszustand danach wieder her.
 */
@CapacitorPlugin(name = "KeptSystemUi")
class KeptSystemUiPlugin : Plugin() {

    private data class BarState(
        val color: Int,
        val dividerColor: Int,
        val contrastEnforced: Boolean,
        val lightIcons: Boolean
    )

    private var saved: BarState? = null

    @Suppress("DEPRECATION")
    @PluginMethod
    fun setNavigationBar(call: PluginCall) {
        val css = call.getString("color") ?: return call.reject("color is required")
        val darkIcons = call.getBoolean("darkIcons", false) ?: false
        val opaque = call.getBoolean("opaque", true) ?: true
        val parsed = parseCssColor(css) ?: return call.reject("invalid color: $css")
        val color = if (opaque) Color.rgb(Color.red(parsed), Color.green(parsed), Color.blue(parsed)) else parsed

        activity.runOnUiThread {
            val window = activity.window
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (saved == null) {
                saved = BarState(
                    color = window.navigationBarColor,
                    dividerColor = if (Build.VERSION.SDK_INT >= 28) window.navigationBarDividerColor else 0,
                    contrastEnforced = Build.VERSION.SDK_INT >= 29 && window.isNavigationBarContrastEnforced,
                    lightIcons = controller.isAppearanceLightNavigationBars
                )
            }
            window.navigationBarColor = color
            if (Build.VERSION.SDK_INT >= 28) window.navigationBarDividerColor = Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            controller.isAppearanceLightNavigationBars = darkIcons
            call.resolve()
        }
    }

    @Suppress("DEPRECATION")
    @PluginMethod
    fun resetNavigationBar(call: PluginCall) {
        activity.runOnUiThread {
            saved?.let { state ->
                val window = activity.window
                window.navigationBarColor = state.color
                if (Build.VERSION.SDK_INT >= 28) window.navigationBarDividerColor = state.dividerColor
                if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = state.contrastEnforced
                WindowCompat.getInsetsController(window, window.decorView)
                    .isAppearanceLightNavigationBars = state.lightIcons
            }
            saved = null
            call.resolve()
        }
    }

    companion object {
        private val RGB = Regex("""rgba?\(\s*([\d.]+)[\s,]+([\d.]+)[\s,]+([\d.]+)(?:[\s,/]+([\d.]+%?))?\s*\)""")

        /** Versteht #rgb, #rrggbb, #rrggbbaa sowie rgb()/rgba(). */
        fun parseCssColor(value: String): Int? {
            val text = value.trim().lowercase()
            if (text.startsWith("#")) {
                val hex = text.drop(1)
                val expanded = when (hex.length) {
                    3 -> hex.map { "$it$it" }.joinToString("")
                    6 -> hex
                    8 -> hex.substring(6, 8) + hex.substring(0, 6) // CSS: RRGGBBAA → Android: AARRGGBB
                    else -> return null
                }
                return runCatching { Color.parseColor("#$expanded") }.getOrNull()
            }
            val match = RGB.matchEntire(text) ?: return null
            val (r, g, b) = match.destructured.toList().take(3).map { it.toFloat().toInt().coerceIn(0, 255) }
            val alphaText = match.groupValues[4]
            val alpha = when {
                alphaText.isEmpty() -> 255
                alphaText.endsWith("%") -> (alphaText.dropLast(1).toFloat() * 2.55f).toInt()
                else -> (alphaText.toFloat() * 255).toInt()
            }.coerceIn(0, 255)
            return Color.argb(alpha, r, g, b)
        }
    }
}
