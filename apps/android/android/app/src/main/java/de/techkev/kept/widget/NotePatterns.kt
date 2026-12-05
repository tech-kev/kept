package de.techkev.kept.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.util.LruCache
import com.caverock.androidsvg.SVG
import org.json.JSONObject

/**
 * Hintergrundmuster von Notizen für Widgets. Die SVG-Kacheln stammen aus
 * shared/note-appearance.json im Repo-Root (beim Build als Asset eingebunden).
 */
object NotePatterns {
    private const val ASSET = "kept/note-appearance.json"
    /** Kachelgröße im Frontend: 100 CSS-Pixel. */
    private const val TILE_DP = 100f

    @Volatile
    private var tiles: Map<String, String>? = null
    private val cache = LruCache<String, Bitmap>(12)

    fun isKnown(context: Context, pattern: String?): Boolean = pattern != null && load(context).containsKey(pattern)

    /**
     * Rechteck mit Notizfarbe und gekacheltem Muster. Undurchsichtig (RGB_565),
     * damit es in RemoteViews wenig Speicher braucht.
     */
    fun render(context: Context, pattern: String, colors: NoteColors, widthPx: Int, heightPx: Int): Bitmap? {
        val svgText = load(context)[pattern] ?: return null
        val density = context.resources.displayMetrics.density
        val key = "$pattern:${colors.background}:${colors.patternInk}:$widthPx:$heightPx"
        cache.get(key)?.let { return it }
        val tileSize = (TILE_DP * density * 0.6f).toInt().coerceAtLeast(24)
        val tile = runCatching {
            val svg = SVG.getFromString(svgText.replace("currentColor", hex(colors.patternInk)))
            svg.documentWidth = tileSize.toFloat()
            svg.documentHeight = tileSize.toFloat()
            Bitmap.createBitmap(tileSize, tileSize, Bitmap.Config.ARGB_8888).also { bitmap ->
                svg.renderToCanvas(Canvas(bitmap))
            }
        }.getOrNull() ?: return null

        val result = Bitmap.createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.RGB_565)
        val canvas = Canvas(result)
        canvas.drawColor(colors.background)
        val paint = Paint().apply { shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
        canvas.drawRect(0f, 0f, widthPx.toFloat(), heightPx.toFloat(), paint)
        tile.recycle()
        cache.put(key, result)
        return result
    }

    private fun load(context: Context): Map<String, String> {
        tiles?.let { return it }
        val parsed = runCatching {
            val json = JSONObject(context.assets.open(ASSET).bufferedReader().use { it.readText() })
            val patterns = json.getJSONArray("patterns")
            (0 until patterns.length()).associate { index ->
                val pattern = patterns.getJSONObject(index)
                pattern.getString("id") to pattern.getString("tile")
            }
        }.getOrDefault(emptyMap())
        tiles = parsed
        return parsed
    }

    private fun hex(color: Int) = String.format("#%06x", 0xFFFFFF and color)
}
