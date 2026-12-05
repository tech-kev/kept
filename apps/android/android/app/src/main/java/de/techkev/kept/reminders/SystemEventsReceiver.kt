package de.techkev.kept.reminders

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import de.techkev.kept.notifications.DebugLog
import de.techkev.kept.notifications.KeptNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Nach Neustart, App-Update, Zeit-/Zeitzonenwechsel oder geänderter Wecker-Berechtigung
 * alle Termine neu planen. Nach einem Neustart erscheinen außerdem die vorher
 * sichtbaren Benachrichtigungen wieder.
 */
class SystemEventsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in HANDLED) return
        val pending = goAsync()
        scope.launch {
            try {
                val app = context.applicationContext
                DebugLog.add(app, "system event: $action")
                if (action == Intent.ACTION_BOOT_COMPLETED) KeptNotifications.restoreAfterReboot(app)
                WorkspaceReminders.reArmAll(app)
            } catch (error: Exception) {
                DebugLog.add(context, "re-arm failed: ${error.message}")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val HANDLED = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )
    }
}
