package de.techkev.kept

import android.app.Application
import de.techkev.kept.network.NativeHttp
import de.techkev.kept.notifications.KeptNotifications
import de.techkev.kept.plugins.LanguageListeners
import de.techkev.kept.wear.WearBridge
import de.techkev.kept.widget.WidgetUpdates

class KeptApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        KeptNotifications.ensureChannels(this)
        NativeHttp.install(this)
        WidgetUpdates.register()
        WearBridge.register()
        // Widgets und Benachrichtigungskanäle folgen der Sprache des Frontends.
        LanguageListeners.add { context ->
            KeptNotifications.ensureChannels(context)
            WidgetUpdates.redrawAll(context)
        }
    }
}
