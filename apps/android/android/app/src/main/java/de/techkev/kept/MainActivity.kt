package de.techkev.kept

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.webkit.WebView
import androidx.core.view.WindowCompat
import com.getcapacitor.BridgeActivity
import com.getcapacitor.WebViewListener
import de.techkev.kept.notifications.KeptNotifications
import de.techkev.kept.plugins.KeptDownloadsPlugin
import de.techkev.kept.plugins.KeptGeofencePlugin
import de.techkev.kept.plugins.KeptLanguagePlugin
import de.techkev.kept.plugins.KeptSystemUiPlugin
import de.techkev.kept.plugins.KeptTimeRemindersPlugin
import de.techkev.kept.plugins.KeptWebBridgePlugin
import de.techkev.kept.plugins.KeptWorkspacePlugin
import de.techkev.kept.server.NativeOidcRedirect
import de.techkev.kept.server.ServerSettings
import de.techkev.kept.server.ServerSignInActivity
import de.techkev.kept.server.WebBootstrap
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
        addIntentHandler { activity, intent, _ ->
            // Rückleitung einer nativen SSO-Anmeldung (Umzug auf einen Server).
            NativeOidcRedirect.handle(intent).also { handled ->
                if (handled) activity.startActivity(
                    ServerSignInActivity.intent(activity).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                )
            }
        }
        addIntentHandler { activity, intent, _ ->
            KeptNotifications.forgetTapped(activity.applicationContext, intent)
            false
        }
        registerPlugin(KeptWorkspacePlugin::class.java)
        registerPlugin(KeptWebBridgePlugin::class.java)
        registerPlugin(KeptDownloadsPlugin::class.java)
        registerPlugin(KeptSystemUiPlugin::class.java)
        registerPlugin(KeptLanguagePlugin::class.java)
        registerPlugin(KeptGeofencePlugin::class.java)
        registerPlugin(KeptTimeRemindersPlugin::class.java)

        drawEdgeToEdge()
        if (intent != null) dispatchIntent(intent, fromNewIntent = false)
        // Absicherung für den ersten Seitenaufbau, bevor das Document-Start-Skript greift.
        ServerSettings.applyCookie(ServerSettings.serverUrl(this))
        super.onCreate(savedInstanceState)

        bridge?.webView?.let { webView ->
            WebBootstrap.attach(webView)
            webView.isVerticalScrollBarEnabled = false
            webView.isHorizontalScrollBarEnabled = false
            webView.scrollBarStyle = WebView.SCROLLBARS_INSIDE_OVERLAY
        }
        bridge?.addWebViewListener(object : WebViewListener() {
            override fun onPageLoaded(webView: WebView) {
                WebBootstrap.confirmPendingSession(webView)
            }
        })
        WorkspaceEvents.register(frontendWaker)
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

    fun addIntentHandler(handler: IntentHandler) {
        intentHandlers += handler
    }

    private fun dispatchIntent(intent: Intent, fromNewIntent: Boolean): Boolean =
        intentHandlers.any { it.handle(this, intent, fromNewIntent) }

    @Suppress("DEPRECATION")
    private fun drawEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 28) window.navigationBarDividerColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    }
}
