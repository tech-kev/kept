package de.techkev.kept.plugins

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import de.techkev.kept.reminders.LegacyReminders
import de.techkev.kept.reminders.ReminderAlarms
import de.techkev.kept.util.jsObjectOf
import de.techkev.kept.util.requireString
import de.techkev.kept.util.respond
import org.json.JSONArray
import org.json.JSONObject

/** Genaue Wecker für Zeiterinnerungen (ältere Schnittstelle) und deren Berechtigung. */
@CapacitorPlugin(name = "KeptTimeReminders")
class KeptTimeRemindersPlugin : Plugin() {

    @PluginMethod
    fun getExactAlarmStatus(call: PluginCall) {
        call.resolve(jsObjectOf("canScheduleExact" to ReminderAlarms.canScheduleExact(context)))
    }

    @PluginMethod
    fun openExactAlarmSettings(call: PluginCall) {
        val intent = if (Build.VERSION.SDK_INT >= 31) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null))
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        call.resolve()
    }

    @PluginMethod
    fun syncTimeReminders(call: PluginCall) = respond(call, TAG) {
        val items = call.getArray("reminders") ?: JSONArray()
        val now = System.currentTimeMillis()
        val scheduled = mutableListOf<String>()
        val skipped = JSONArray()
        val schedules = (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index)
            val schedule = item?.let(LegacyReminders::timeSchedule)
            when {
                schedule == null -> skipped.put(JSONObject().put("id", item?.optString("id") ?: "").put("reason", "invalid")).let { null }
                schedule.dueMs!! <= now -> skipped.put(JSONObject().put("id", schedule.syncId).put("reason", "past")).let { null }
                else -> schedule.also { scheduled += it.syncId }
            }
        }
        LegacyReminders.replace(context, LegacyReminders.TIME_GENERATION, schedules, now)
        jsObjectOf(
            "scheduled" to JSONArray(scheduled),
            "skipped" to skipped,
            "exact" to ReminderAlarms.canScheduleExact(context)
        )
    }

    @PluginMethod
    fun cancelTimeReminder(call: PluginCall) = respond(call, TAG) {
        LegacyReminders.remove(context, LegacyReminders.TIME_GENERATION, call.requireString("id"))
        null
    }

    companion object {
        private const val TAG = "KeptTimeReminders"
    }
}
