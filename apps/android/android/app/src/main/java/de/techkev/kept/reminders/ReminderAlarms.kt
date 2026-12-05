package de.techkev.kept.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import de.techkev.kept.notifications.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Wecker für Zeiterinnerungen über den AlarmManager. */
object ReminderAlarms {
    private const val EXTRA_KEY = "key"
    private const val EXTRA_DUE = "dueMs"
    private const val EXTRA_VERSION = "version"

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || manager(context).canScheduleExactAlarms()

    /** Plant den Wecker; liefert false, wenn nur ungenau geplant werden konnte. */
    fun arm(context: Context, schedule: ReminderSchedule, dueMs: Long): Boolean {
        val intent = Intent(context, ReminderAlarmReceiver::class.java)
            .setData(dataFor(schedule.key))
            .putExtra(EXTRA_KEY, schedule.key)
            .putExtra(EXTRA_DUE, dueMs)
            .putExtra(EXTRA_VERSION, schedule.scheduleVersion)
        val pending = PendingIntent.getBroadcast(
            context, schedule.key.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val exact = canScheduleExact(context)
        try {
            if (exact) manager(context).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, dueMs, pending)
            else manager(context).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, dueMs, pending)
        } catch (error: SecurityException) {
            manager(context).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, dueMs, pending)
            return false
        }
        return exact
    }

    fun cancel(context: Context, key: String) {
        val intent = Intent(context, ReminderAlarmReceiver::class.java).setData(dataFor(key))
        PendingIntent.getBroadcast(
            context, key.hashCode(), intent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )?.let {
            manager(context).cancel(it)
            it.cancel()
        }
    }

    internal fun parse(intent: Intent): Triple<String, Long?, Int?>? {
        val key = intent.getStringExtra(EXTRA_KEY) ?: return null
        val due = intent.getLongExtra(EXTRA_DUE, -1).takeIf { it >= 0 }
        val version = intent.getIntExtra(EXTRA_VERSION, -1).takeIf { it >= 0 }
        return Triple(key, due, version)
    }

    /** Eindeutige Daten-URI, damit jeder Termin einen eigenen PendingIntent hat. */
    private fun dataFor(key: String): Uri = Uri.parse("kept-alarm://reminder/${Uri.encode(key)}")

    private fun manager(context: Context) = context.getSystemService(AlarmManager::class.java)
}

/** Weckt die App zum fälligen Termin. */
class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val (key, due, version) = ReminderAlarms.parse(intent) ?: return
        val pending = goAsync()
        scope.launch {
            try {
                WorkspaceReminders.onAlarm(context.applicationContext, key, due, version, System.currentTimeMillis())
            } catch (error: Exception) {
                DebugLog.add(context, "alarm failed: ${error.message}")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
