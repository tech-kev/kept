package de.techkev.kept.reminders

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Ältere Plugin-Schnittstelle (syncGeofences, syncTimeReminders), die das
 * Frontend nur ohne „durableActions“ nutzt. Die Termine laufen über dieselbe
 * Planung, gehören aber zu einem eigenen Pseudo-Arbeitsbereich und melden
 * Ortsauslösungen als Ereignisse statt als Aktionen.
 */
object LegacyReminders {
    const val WORKSPACE = "__legacy"
    const val GEOFENCE_GENERATION = "geofence"
    const val TIME_GENERATION = "time"

    fun isLegacy(schedule: ReminderSchedule) = schedule.workspaceId == WORKSPACE

    fun geofenceSchedule(json: JSONObject): ReminderSchedule? {
        val id = json.optString("id").ifBlank { return null }
        val latitude = json.optDouble("latitude")
        val longitude = json.optDouble("longitude")
        if (latitude.isNaN() || longitude.isNaN()) return null
        return ReminderSchedule(
            workspaceId = WORKSPACE,
            generation = GEOFENCE_GENERATION,
            syncId = id,
            reminderId = id.toLongOrNull() ?: id.hashCode().toLong(),
            noteId = json.optString("noteId").toLongOrNull(),
            title = json.optString("notificationTitle").ifBlank { "Reminder" },
            body = json.optString("notificationBody").ifBlank { null },
            deepLink = json.optString("deepLink").ifBlank { null },
            timezone = "UTC",
            repeatRuleJson = null,
            scheduleVersion = 1,
            anchorMs = null,
            dueMs = null,
            location = ReminderSchedule.Location(
                json.optString("savedPlaceId").ifBlank { id }, latitude, longitude,
                json.optDouble("radiusMeters").takeIf { !it.isNaN() && it > 0 } ?: ReminderPlanner.DEFAULT_RADIUS_METERS,
                if (json.optString("triggerType") == "leave") "leave" else "arrive"
            )
        )
    }

    fun timeSchedule(json: JSONObject): ReminderSchedule? {
        val id = json.optString("id").ifBlank { return null }
        val fireAt = json.optLong("fireAtMs", -1).takeIf { it > 0 } ?: return null
        return ReminderSchedule(
            workspaceId = WORKSPACE,
            generation = TIME_GENERATION,
            syncId = id,
            reminderId = id.toLongOrNull() ?: id.hashCode().toLong(),
            noteId = null,
            title = json.optString("title").ifBlank { "Reminder" },
            body = json.optString("body").ifBlank { null },
            deepLink = json.optString("deepLink").ifBlank { null },
            timezone = "UTC",
            repeatRuleJson = null,
            scheduleVersion = 1,
            anchorMs = fireAt,
            dueMs = fireAt,
            location = null
        )
    }

    /** Ersetzt alle Termine einer Legacy-Generation durch [schedules]. */
    fun replace(context: Context, generation: String, schedules: List<ReminderSchedule>, nowMs: Long = System.currentTimeMillis()) {
        val removed = ReminderStore.transaction(context) { store ->
            val old = store.values.filter { it.workspaceId == WORKSPACE && it.generation == generation }.map { it.key }
            old.forEach(store::remove)
            schedules.forEach { store[it.key] = it }
            old.filterNot { key -> schedules.any { it.key == key } }
        }
        removed.forEach { ReminderAlarms.cancel(context, it) }
        schedules.forEach { schedule ->
            val due = schedule.dueMs ?: return@forEach
            if (due > nowMs) ReminderAlarms.arm(context, schedule, due)
        }
    }

    fun remove(context: Context, generation: String, id: String) {
        val key = ReminderSchedule.key(WORKSPACE, generation, id)
        ReminderStore.transaction(context) { it.remove(key) }
        ReminderAlarms.cancel(context, key)
    }

    // ---------------------------------------------------------------------
    // Ausgelöste Ortserinnerungen (getPendingTriggeredEvents)
    // ---------------------------------------------------------------------

    private const val PREFS = "kept_legacy_geofence_events"
    private const val KEY = "events"

    @Synchronized
    fun recordEvent(context: Context, schedule: ReminderSchedule, transition: String, atMs: Long) {
        val events = events(context)
        events.put(JSONObject()
            .put("eventId", UUID.randomUUID().toString())
            .put("reminderId", schedule.syncId)
            .put("noteId", schedule.noteId?.toString() ?: "")
            .put("transitionType", transition)
            .put("triggeredAt", atMs))
        save(context, events)
    }

    @Synchronized
    fun events(context: Context): JSONArray = runCatching {
        JSONArray(prefs(context).getString(KEY, "[]"))
    }.getOrDefault(JSONArray())

    @Synchronized
    fun acknowledge(context: Context, eventIds: Set<String>) {
        val events = events(context)
        val kept = JSONArray()
        for (i in 0 until events.length()) {
            val event = events.getJSONObject(i)
            if (event.optString("eventId") !in eventIds) kept.put(event)
        }
        save(context, kept)
    }

    private fun save(context: Context, events: JSONArray) = prefs(context).edit().putString(KEY, events.toString()).apply()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
