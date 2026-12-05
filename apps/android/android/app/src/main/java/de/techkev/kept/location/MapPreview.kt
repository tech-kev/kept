package de.techkev.kept.location

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.Base64
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2

/**
 * Kleine Kartenansicht eines Orts mit dem Erinnerungsradius, gezeichnet aus
 * OpenStreetMap-Kacheln. Ergebnis ist eine data:-URL für das Frontend.
 */
object MapPreview {
    private const val WIDTH = 640
    private const val HEIGHT = 320
    private const val TILE = 256
    /** Der Radius soll etwa diesen Anteil der Bildhöhe einnehmen. */
    private const val RADIUS_PIXELS = 70.0
    private const val TILE_URL = "https://tile.openstreetmap.org/%d/%d/%d.png"

    private val tiles = LruCache<String, Bitmap>(48)
    private val previews = LruCache<String, String>(16)

    fun render(latitude: Double, longitude: Double, radiusMeters: Double): String? {
        val key = "%.5f,%.5f,%.0f".format(java.util.Locale.US, latitude, longitude, radiusMeters)
        previews.get(key)?.let { return it }

        val metersPerPixelAtZoom0 = 156_543.03392 * cos(latitude * PI / 180)
        val zoom = log2(metersPerPixelAtZoom0 * RADIUS_PIXELS / radiusMeters.coerceAtLeast(20.0)).toInt().coerceIn(3, 18)
        val worldSize = TILE * (1 shl zoom).toDouble()
        val centerX = (longitude + 180) / 360 * worldSize
        val sinLat = kotlin.math.sin(latitude * PI / 180)
        val centerY = (0.5 - ln((1 + sinLat) / (1 - sinLat)) / (4 * PI)) * worldSize
        val left = centerX - WIDTH / 2.0
        val top = centerY - HEIGHT / 2.0

        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(229, 227, 223))
        val tileCount = 1 shl zoom
        var drawn = 0
        for (tileX in floor(left / TILE).toInt()..floor((left + WIDTH) / TILE).toInt()) {
            for (tileY in floor(top / TILE).toInt()..floor((top + HEIGHT) / TILE).toInt()) {
                if (tileY !in 0 until tileCount) continue
                val wrappedX = ((tileX % tileCount) + tileCount) % tileCount
                val tile = tile(zoom, wrappedX, tileY) ?: continue
                canvas.drawBitmap(tile, (tileX * TILE - left).toFloat(), (tileY * TILE - top).toFloat(), null)
                drawn++
            }
        }
        if (drawn == 0) return null

        val cx = WIDTH / 2f
        val cy = HEIGHT / 2f
        val radiusPx = (radiusMeters / (metersPerPixelAtZoom0 / (1 shl zoom))).toFloat()
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(56, 26, 115, 232) }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(26, 115, 232); style = Paint.Style.STROKE; strokeWidth = 3f
        }
        canvas.drawCircle(cx, cy, radiusPx, fill)
        canvas.drawCircle(cx, cy, radiusPx, stroke)
        drawPin(canvas, cx, cy)
        drawAttribution(canvas)

        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bitmap.recycle()
        return ("data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
            .also { previews.put(key, it) }
    }

    private fun drawPin(canvas: Canvas, x: Float, y: Float) {
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(217, 48, 37) }
        val path = Path().apply {
            moveTo(x, y)
            cubicTo(x - 4, y - 10, x - 14, y - 16, x - 14, y - 28)
            cubicTo(x - 14, y - 38, x - 7, y - 44, x, y - 44)
            cubicTo(x + 7, y - 44, x + 14, y - 38, x + 14, y - 28)
            cubicTo(x + 14, y - 16, x + 4, y - 10, x, y)
            close()
        }
        canvas.drawPath(path, body)
        canvas.drawCircle(x, y - 29, 5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
    }

    /** OpenStreetMap verlangt eine sichtbare Quellenangabe. */
    private fun drawAttribution(canvas: Canvas) {
        val text = "© OpenStreetMap"
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(60, 64, 67); textSize = 18f }
        val width = paint.measureText(text)
        val background = Paint().apply { color = Color.argb(200, 255, 255, 255) }
        canvas.drawRect(WIDTH - width - 12, HEIGHT - 26f, WIDTH.toFloat(), HEIGHT.toFloat(), background)
        canvas.drawText(text, WIDTH - width - 6, HEIGHT - 8f, paint)
    }

    private fun tile(zoom: Int, x: Int, y: Int): Bitmap? {
        val key = "$zoom/$x/$y"
        tiles.get(key)?.let { return it }
        return runCatching {
            val connection = URL(TILE_URL.format(zoom, x, y)).openConnection() as HttpURLConnection
            connection.setRequestProperty("User-Agent", LocationResolver.USER_AGENT)
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            try {
                if (connection.responseCode !in 200..299) return@runCatching null
                connection.inputStream.use { BitmapFactory.decodeStream(it) }
            } finally {
                connection.disconnect()
            }
        }.getOrNull()?.also { tiles.put(key, it) }
    }
}
