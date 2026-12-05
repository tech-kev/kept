package de.techkev.kept

import android.app.Application
import de.techkev.kept.notifications.KeptNotifications

class KeptApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        KeptNotifications.ensureChannels(this)
    }
}
