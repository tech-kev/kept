package de.techkev.kept.server

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent

/**
 * SOF-29: SSO-Anmeldung im Custom Tab statt in der WebView oder einem fremden
 * Browserfenster. Passkeys und Sitzungen des Providers (Authentik) funktionieren
 * nur im System-Browser; der Server erledigt den OIDC-Flow mit seinem eigenen
 * Client und leitet mit einem einmaligen Code auf kept://auth/oidc zurück.
 * Ohne Custom-Tab-fähigen Browser öffnet sich der Standardbrowser.
 */
object SsoBrowser {

    fun open(context: Context, uri: Uri) {
        val newTask = context !is Activity
        val customTab = CustomTabsIntent.Builder().setShowTitle(true).build()
        if (newTask) customTab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            customTab.launchUrl(context, uri)
        } catch (_: ActivityNotFoundException) {
            val view = Intent(Intent.ACTION_VIEW, uri)
            if (newTask) view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(view) }
        }
    }

    /**
     * true für Adressen der SSO-Anmeldung: der Start beim Kept-Server
     * (Anmelden) oder die Anmeldeseite des Providers mit Kept-Callback (Verknüpfen).
     */
    fun isSsoUrl(uri: Uri): Boolean {
        if (uri.scheme != "https" && uri.scheme != "http") return false
        if (uri.path?.endsWith("/api/auth/oidc/start") == true) return true
        if (uri.isOpaque || uri.getQueryParameter("code_challenge") == null) return false
        return uri.getQueryParameter("redirect_uri")?.endsWith("/api/auth/oidc/callback") == true
    }
}
