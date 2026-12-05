package de.techkev.kept.server

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager

/**
 * Adresse des Kept-Servers, mit dem die App verbunden ist.
 * Ohne Adresse läuft die App im Nur-Gerät-Modus.
 */
object ServerSettings {
    /** Origin, unter dem Capacitor das gebündelte Frontend ausliefert. */
    const val WEBVIEW_ORIGIN = "https://localhost"

    private const val PREFS = "kept_server"
    private const val KEY_URL = "server_url"

    fun serverUrl(context: Context): String? =
        prefs(context).getString(KEY_URL, null)?.takeIf { it.isNotBlank() }

    fun save(context: Context, url: String) {
        prefs(context).edit().putString(KEY_URL, url).commit()
        WebBootstrap.refreshAll(context)
    }

    fun forget(context: Context): Boolean {
        val removed = prefs(context).edit().remove(KEY_URL).commit()
        if (removed) WebBootstrap.refreshAll(context)
        return removed
    }

    /**
     * Normalisiert eine Eingabe zu einer Basis-URL ohne abschließenden Schrägstrich.
     * Fehlt das Schema, wird https angenommen. Ein angehängtes /api wird entfernt,
     * weil das Frontend den API-Pfad selbst ergänzt.
     */
    fun normalize(input: String): String? {
        var text = input.trim()
        if (text.isEmpty()) return null
        if (!text.contains("://")) text = "https://$text"
        val uri = runCatching { Uri.parse(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") return null
        if (uri.host.isNullOrBlank()) return null
        if (!uri.query.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return null
        var path = (uri.path ?: "").trimEnd('/')
        if (path.endsWith("/api")) path = path.removeSuffix("/api")
        val port = if (uri.port != -1) ":${uri.port}" else ""
        return "$scheme://${uri.host}$port$path"
    }

    fun isCleartext(url: String): Boolean = url.startsWith("http://", ignoreCase = true)

    /** Rückfallebene für WebViews ohne Document-Start-Skripte, siehe kept-android-bootstrap.js. */
    internal fun applyCookie(url: String?) {
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        val value = if (url != null) {
            "KEPT_API_URL=${Uri.encode(url)}; Path=/; SameSite=Lax"
        } else {
            "KEPT_API_URL=; Path=/; Max-Age=0"
        }
        cookies.setCookie(WEBVIEW_ORIGIN, value)
        cookies.flush()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
