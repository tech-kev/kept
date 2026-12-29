package de.techkev.kept

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.webkit.WebView
import androidx.core.view.WindowCompat
import com.getcapacitor.BridgeActivity
import com.getcapacitor.WebViewListener
import de.techkev.kept.network.KeptWebViewClient
import de.techkev.kept.notifications.DebugLog
import de.techkev.kept.notifications.KeptNotifications
import de.techkev.kept.plugins.KeptConnectionHeadersPlugin
import de.techkev.kept.plugins.KeptDownloadsPlugin
import de.techkev.kept.plugins.KeptGeofencePlugin
import de.techkev.kept.plugins.KeptLanguagePlugin
import de.techkev.kept.plugins.KeptModelManagerPlugin
import de.techkev.kept.plugins.KeptShareIntentsPlugin
import de.techkev.kept.plugins.KeptShareTextPlugin
import de.techkev.kept.plugins.KeptSmartCapturePlugin
import de.techkev.kept.plugins.KeptSyncPrefetchPlugin
import de.techkev.kept.plugins.KeptSystemUiPlugin
import de.techkev.kept.plugins.KeptTimeRemindersPlugin
import de.techkev.kept.plugins.KeptWebBridgePlugin
import de.techkev.kept.plugins.KeptWidgetIntentsPlugin
import de.techkev.kept.plugins.KeptWorkspacePlugin
import de.techkev.kept.reminders.ServerReminderSync
import de.techkev.kept.sync.NoteSyncPrefetch
import de.techkev.kept.server.NativeOidcRedirect
import de.techkev.kept.server.ServerSettings
import de.techkev.kept.server.ServerSignInActivity
import de.techkev.kept.server.WebBootstrap
import de.techkev.kept.share.ShareIntake
import de.techkev.kept.util.PluginScope
import de.techkev.kept.wear.WearBridge
import de.techkev.kept.widget.WidgetAuth
import de.techkev.kept.widget.WidgetIntents
import de.techkev.kept.widget.WidgetUpdates
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import de.techkev.kept.workspace.WorkspaceEvents

/** Hauptfenster: Capacitor-WebView mit dem gebündelten Kept-Frontend. */
class MainActivity : BridgeActivity() {

    private val intentHandlers = mutableListOf<IntentHandler>()

    /** Verarbeitet eingehende Intents (Teilen, Widgets, Benachrichtigungen, Deep Links). */
    fun interface IntentHandler {
        /** true = Intent vollständig erledigt, nicht an Capacitor weiterreichen. */
        fun handle(activity: MainActivity, intent: Intent, fromNewIntent: Boolean): Boolean
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        addIntentHandler { activity, intent, fromNewIntent ->
            // Rückleitung einer nativen SSO-Anmeldung (Umzug auf einen Server).
            NativeOidcRedirect.handle(intent).also { handled ->
                activity.logOidcReturn(intent, fromNewIntent, handled)
                if (handled) activity.startActivity(
                    ServerSignInActivity.intent(activity).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                )
            }
        }
        addIntentHandler { activity, intent, _ ->
            KeptNotifications.forgetTapped(activity.applicationContext, intent)
            // kept://note/... aus Widgets und Erinnerungen: Wunsch merken, Link geht trotzdem ans Frontend.
            WidgetIntents.capture(activity.applicationContext, intent)
            false
        }
        addIntentHandler { activity, intent, _ ->
            // Inhalte aus dem Teilen-Menü werden nativ zur Notiz (siehe ShareIntake).
            // Aus dem Verlauf neu geöffnet: dieselbe Freigabe nicht noch einmal anlegen.
            val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
            if (!ShareIntake.canHandle(intent) || fromHistory || intent.getBooleanExtra(EXTRA_SHARE_HANDLED, false)) {
                return@addIntentHandler false
            }
            intent.putExtra(EXTRA_SHARE_HANDLED, true)
            val context = activity.applicationContext
            PluginScope.io.launch {
                if (ShareIntake.capture(context, intent) != null) ShareIntake.drain(context)
            }
            false
        }
        registerPlugin(KeptWorkspacePlugin::class.java)
        registerPlugin(KeptWebBridgePlugin::class.java)
        registerPlugin(KeptDownloadsPlugin::class.java)
        registerPlugin(KeptSystemUiPlugin::class.java)
        registerPlugin(KeptLanguagePlugin::class.java)
        registerPlugin(KeptGeofencePlugin::class.java)
        registerPlugin(KeptTimeRemindersPlugin::class.java)
        registerPlugin(KeptShareIntentsPlugin::class.java)
        registerPlugin(KeptWidgetIntentsPlugin::class.java)
        registerPlugin(KeptConnectionHeadersPlugin::class.java)
        registerPlugin(KeptSmartCapturePlugin::class.java)
        registerPlugin(KeptModelManagerPlugin::class.java)
        registerPlugin(KeptShareTextPlugin::class.java)
        registerPlugin(KeptSyncPrefetchPlugin::class.java)

        drawEdgeToEdge()
        // Nach einer Neuerstellung (z. B. Drehen) wurde der Intent schon verarbeitet.
        if (savedInstanceState != null) intent?.putExtra(EXTRA_SHARE_HANDLED, true)
        if (intent != null) dispatchIntent(intent, fromNewIntent = false)
        // Absicherung für den ersten Seitenaufbau, bevor das Document-Start-Skript greift.
        ServerSettings.applyCookie(ServerSettings.serverUrl(this))
        super.onCreate(savedInstanceState)

        bridge?.let { it.webViewClient = KeptWebViewClient(it) }
        bridge?.webView?.let { webView ->
            WebBootstrap.attach(webView)
            webView.isVerticalScrollBarEnabled = false
            webView.isHorizontalScrollBarEnabled = false
            webView.scrollBarStyle = WebView.SCROLLBARS_INSIDE_OVERLAY
            applySystemFontScale(webView)
        }
        bridge?.addWebViewListener(object : WebViewListener() {
            override fun onPageLoaded(webView: WebView) {
                WebBootstrap.confirmPendingSession(webView)
            }
        })
        WorkspaceEvents.register(frontendWaker)
        cleanUpEditorCameraPhotos()
    }

    /**
     * „Foto aufnehmen“ im Editor (SOF-142): Capacitor legt jedes Kamerafoto als JPEG_…jpg im
     * app-eigenen Bilderordner ab (auch leer, wenn die Aufnahme abgebrochen wird) und löscht es nie.
     * Die Notiz hat das Bild dann längst übernommen; ältere Dateien hier wegräumen.
     */
    private fun cleanUpEditorCameraPhotos() {
        val folder = getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES) ?: return
        Thread {
            val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
            folder.listFiles { file -> file.isFile && file.name.startsWith("JPEG_") && file.lastModified() < cutoff }
                ?.forEach { it.delete() }
        }.start()
    }

    /**
     * Schrift wie in nativen Apps (SOF-106): Die WebView folgt der Schriftgröße
     * aus den Android-Einstellungen. Ohne das war Kept bei „klein“ deutlich
     * größer als Google Keep.
     */
    private fun applySystemFontScale(webView: WebView) {
        val zoom = (resources.configuration.fontScale * 100).roundToInt().coerceIn(50, 200)
        if (webView.settings.textZoom != zoom) webView.settings.textZoom = zoom
    }

    override fun onResume() {
        super.onResume()
        bridge?.webView?.let { webView -> applySystemFontScale(webView) }
        bridge?.webView?.let { webView ->
            WidgetAuth.syncFrom(webView) { context -> ServerReminderSync.onSessionChanged(context, syncImmediately = false) }
        }
        if (WidgetUpdates.hasWidgets(this)) WidgetUpdates.refreshNow(applicationContext)
    }

    override fun onStop() {
        super.onStop()
        // SOF-109: Beim Verlassen der App Erinnerungen vom Server holen, danach alle
        // 15 Minuten im Hintergrund.
        bridge?.webView?.let { webView ->
            WidgetAuth.syncFrom(webView) { context ->
                ServerReminderSync.onSessionChanged(context, syncImmediately = true)
                // SOF-168: Notiz-Änderungen im Hintergrund vorab holen, das Frontend übernimmt sie beim Öffnen.
                NoteSyncPrefetch.onSessionChanged(context, syncImmediately = true)
                // Stand dieser Sitzung (auch eine Abmeldung) an die Uhr weitergeben.
                WearBridge.schedule(context)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Hell/Dunkel gewechselt: Widgets mit passenden Farben neu zeichnen.
        WidgetUpdates.redrawAll(applicationContext)
    }

    override fun onDestroy() {
        WorkspaceEvents.unregister(frontendWaker)
        super.onDestroy()
    }

    /**
     * Neue native Aktionen (z. B. eine ausgelöste Erinnerung) sofort übernehmen lassen:
     * NativeWorkspaceService gleicht bei einem focus-Ereignis ab.
     */
    private val frontendWaker = object : WorkspaceEvents.Listener {
        override fun onActionsQueued(context: android.content.Context) {
            runOnUiThread { bridge?.webView?.evaluateJavascript("window.dispatchEvent(new Event('focus'));", null) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        if (dispatchIntent(intent, fromNewIntent = true)) return
        super.onNewIntent(intent)
        setIntent(intent)
    }

    /**
     * SOF-139: SSO-Rückleitung (kept://auth/oidc) im Logcat (Tag KeptSso) und im
     * Debug-Log festhalten, ohne den Code selbst. Zeigt beim Testen, ob die App
     * den Code oder welchen Fehler sie vom Server bekommen hat.
     */
    private fun logOidcReturn(intent: Intent, fromNewIntent: Boolean, handledNatively: Boolean) {
        val data = intent.data ?: return
        if (data.scheme != "kept" || data.host != "auth") return
        val outcome = data.getQueryParameter("oidc_error")?.let { "Fehler $it" }
            ?: data.getQueryParameter("oidc_link")?.let { "Verknüpfung $it" }
            ?: if (!data.getQueryParameter("oidc_code").isNullOrBlank()) "Code erhalten" else "ohne Ergebnis"
        val route = when {
            handledNatively -> "native Anmeldung"
            fromNewIntent -> "Frontend (appUrlOpen)"
            else -> "Frontend (Kaltstart, getLaunchUrl)"
        }
        val message = "SSO-Rückleitung: $outcome, weiter an $route"
        Log.i(SSO_TAG, message)
        DebugLog.add(applicationContext, message)
    }

    fun addIntentHandler(handler: IntentHandler) {
        intentHandlers += handler
    }

    private fun dispatchIntent(intent: Intent, fromNewIntent: Boolean): Boolean =
        intentHandlers.any { it.handle(this, intent, fromNewIntent) }

    companion object {
        private const val EXTRA_SHARE_HANDLED = "de.techkev.kept.SHARE_HANDLED"
        private const val SSO_TAG = "KeptSso"
    }

    @Suppress("DEPRECATION")
    private fun drawEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 28) window.navigationBarDividerColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    }
}
