package de.techkev.kept.server

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import de.techkev.kept.security.SecretBox
import org.json.JSONObject
import java.util.WeakHashMap

/**
 * Legt vor jedem Seitenaufbau `window.KEPT_API_URL` fest, damit das gebündelte
 * Frontend mit dem richtigen Server spricht (siehe src/environments im Repo-Root).
 *
 * Nach einem Umzug vom Gerät auf einen Server liegt die neue Sitzung zunächst nur
 * nativ vor ([PendingSession]); das Skript übernimmt sie in den localStorage,
 * falls das Frontend sie noch nicht hat.
 */
object WebBootstrap {
    private const val TAG = "WebBootstrap"
    private val main = Handler(Looper.getMainLooper())
    private val scripts = WeakHashMap<WebView, ScriptHandler?>()

    fun attach(webView: WebView) = onMain {
        scripts[webView] = null
        register(webView)
    }

    fun refreshAll(context: Context) = onMain {
        if (scripts.isEmpty()) ServerSettings.applyCookie(ServerSettings.serverUrl(context))
        scripts.keys.toList().forEach(::register)
    }

    /** Prüft nach dem Laden, ob das Frontend die übergebene Sitzung übernommen hat. */
    fun confirmPendingSession(webView: WebView) = onMain {
        val context = webView.context.applicationContext
        if (PendingSession.peek(context) == null) return@onMain
        webView.evaluateJavascript("!!localStorage.getItem('gk_session')") { result ->
            if (result == "true") {
                PendingSession.clear(context)
                refreshAll(context)
            }
        }
    }

    private fun register(webView: WebView) {
        val context = webView.context.applicationContext
        val url = ServerSettings.serverUrl(context)
        ServerSettings.applyCookie(url)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            Log.w(TAG, "WebView ohne Document-Start-Skripte, nutze Cookie")
            return
        }
        scripts[webView]?.remove()
        scripts[webView] = WebViewCompat.addDocumentStartJavaScript(
            webView,
            script(url, PendingSession.peek(context)),
            setOf(ServerSettings.WEBVIEW_ORIGIN)
        )
    }

    private fun script(url: String?, pendingSession: String?): String = buildString {
        append("(function(){")
        if (url != null) {
            append("window.KEPT_API_URL=").append(JSONObject.quote(url)).append(";")
        } else {
            append("try{delete window.KEPT_API_URL}catch(e){}")
            append("document.cookie='KEPT_API_URL=; Path=/; Max-Age=0';")
        }
        if (url != null && pendingSession != null) {
            append("try{if(!localStorage.getItem('gk_session'))localStorage.setItem('gk_session',")
            append(JSONObject.quote(pendingSession)).append(")}catch(e){}")
        }
        append("})();")
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }
}

/**
 * Sitzung aus einem Server-Umzug, bis das Frontend sie übernommen hat.
 * Verschlüsselt abgelegt und an die Serveradresse gebunden.
 */
object PendingSession {
    private const val PREFS = "kept_pending_session"
    private const val KEY = "session"

    fun peek(context: Context): String? {
        val sealed = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return null
        val json = SecretBox.open(sealed)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        if (json.optString("url") != ServerSettings.serverUrl(context)) return null
        return json.optString("session").takeIf { it.isNotEmpty() }
    }

    fun stage(context: Context, url: String, sessionJson: String) {
        val sealed = SecretBox.seal(JSONObject().put("url", url).put("session", sessionJson).toString())
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, sealed).commit()) {
            "Could not store the new server session."
        }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).commit()
    }
}
