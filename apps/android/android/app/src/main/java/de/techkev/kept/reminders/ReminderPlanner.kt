package de.techkev.kept.reminders

import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant

/** Ein nativ geplanter Termin einer Erinnerung (Zeit oder Ort). */
data class ReminderSchedule(
    val workspaceId: String,
    val generation: String,
    val syncId: String,
    val reminderId: Long,
    val noteId: Long?,
    val title: String,
    val body: String?,
    val deepLink: String?,
    val timezone: String,
    val repeatRuleJson: String?,
    val scheduleVersion: Int,
    val anchorMs: Long?,
    /** Nächster fälliger Zeitpunkt; null = keine Zeit (Ort) oder erledigt. */
    val dueMs: Long?,
    val location: Location?,
    val lastOccurrenceId: String? = null
) {
    data class Location(
        val name: String,
        val latitude: Double,
        val longitude: Double,
        val radiusMeters: Double,
        /** "arrive" oder "leave" */
        val trigger: String
    )

    val key: String get() = key(workspaceId, generation, syncId)
    val isDone: Boolean get() = dueMs == null && location == null

    fun toJson(): JSONObject = JSONObject().apply {
        put("workspaceId", workspaceId)
        put("generation", generation)
        put("syncId", syncId)
        put("reminderId", reminderId)
        noteId?.let { put("noteId", it) }
        put("title", title)
        body?.let { put("body", it) }
        deepLink?.let { put("deepLink", it) }
        put("timezone", timezone)
        repeatRuleJson?.let { put("repeatRule", it) }
        put("scheduleVersion", scheduleVersion)
        anchorMs?.let { put("anchorMs", it) }
        dueMs?.let { put("dueMs", it) }
        location?.let {
            put("location", JSONObject()
                .put("name", it.name).put("latitude", it.latitude).put("longitude", it.longitude)
                .put("radiusMeters", it.radiusMeters).put("trigger", it.trigger))
        }
        lastOccurrenceId?.let { put("lastOccurrenceId", it) }
    }

    companion object {
        fun key(workspaceId: String, generation: String, syncId: String) = "$workspaceId|$generation|$syncId"

        fun fromJson(json: JSONObject) = ReminderSchedule(
            workspaceId = json.getString("workspaceId"),
            generation = json.getString("generation"),
            syncId = json.getString("syncId"),
            reminderId = json.getLong("reminderId"),
            noteId = if (json.has("noteId")) json.getLong("noteId") else null,
            title = json.getString("title"),
            body = json.optString("body").takeIf { json.has("body") },
            deepLink = json.optString("deepLink").takeIf { json.has("deepLink") },
            timezone = json.optString("timezone", "UTC"),
            repeatRuleJson = json.optString("repeatRule").takeIf { json.has("repeatRule") },
            scheduleVersion = json.optInt("scheduleVersion", 1),
            anchorMs = if (json.has("anchorMs")) json.getLong("anchorMs") else null,
            dueMs = if (json.has("dueMs")) json.getLong("dueMs") else null,
            location = json.optJSONObject("location")?.let {
                Location(it.getString("name"), it.getDouble("latitude"), it.getDouble("longitude"),
                    it.getDouble("radiusMeters"), it.optString("trigger", "arrive"))
            },
            lastOccurrenceId = json.optString("lastOccurrenceId").takeIf { json.has("lastOccurrenceId") }
        )
    }
}

/**
 * Reine Planungslogik ohne Android-Abhängigkeiten (testbar):
 * Projektion des Frontends einlesen, mit dem Bestand abgleichen, Termine auslösen.
 */
object ReminderPlanner {
    const val DEFAULT_RADIUS_METERS = 120.0
    /** Verpasste Termine, die älter sind, werden nachgetragen, aber nicht mehr angezeigt. */
    const val ALERT_WINDOW_MS = 7L * 24 * 60 * 60 * 1000

    data class Skipped(val id: String, val reason: String)

    sealed interface Parsed {
        data class Schedulable(val schedule: ReminderSchedule) : Parsed
        data class Inactive(val syncId: String) : Parsed
        data class Invalid(val skipped: Skipped) : Parsed
    }

    data class SyncPlan(val schedules: List<ReminderSchedule>, val removedKeys: List<String>, val skipped: List<Skipped>)

    /** Ein ausgelöster Termin; wird dem Frontend als Aktion „reminder.occurrence“ gemeldet. */
    data class Occurrence(
        val occurrenceId: String,
        val dueMs: Long,
        val nextDueMs: Long?,
        val scheduleVersion: Int,
        /** false = nur nachtragen, keine Benachrichtigung zeigen */
        val alert: Boolean
    ) {
        fun payload(): JSONObject = JSONObject().apply {
            put("occurrenceId", occurrenceId)
            put("scheduleVersion", scheduleVersion)
            put("dueAtUtc", Recurrence.format(Instant.ofEpochMilli(dueMs)))
            nextDueMs?.let { put("nextDueAtUtc", Recurrence.format(Instant.ofEpochMilli(it))) }
        }
    }

    sealed interface FireOutcome {
        data class Deliver(val occurrence: Occurrence, val updated: ReminderSchedule) : FireOutcome
        /** Nichts auslösen; [rearm] ggf. neu planen (z. B. Wecker zu früh). */
        data class Ignore(val rearm: ReminderSchedule?) : FireOutcome
    }

    fun occurrenceId(syncId: String, dueMs: Long, scheduleVersion: Int) =
        "$syncId@${Recurrence.format(Instant.ofEpochMilli(dueMs))}#v$scheduleVersion"

    fun parse(item: JSONObject, workspaceId: String, generation: String, defaultTitle: String): Parsed {
        val syncId = item.optString("reminderSyncId").ifBlank { item.optString("syncId") }
        val reportId = syncId.ifBlank { item.opt("id")?.toString().orEmpty() }
        fun invalid(reason: String = "invalid") = Parsed.Invalid(Skipped(reportId, reason))

        if (syncId.isBlank()) return invalid()
        if (item.optString("workspaceId", workspaceId) != workspaceId ||
            item.optString("generation", generation) != generation
        ) return invalid("otherWorkspace")

        val status = item.optString("status", "pending")
        if (status != "pending" && status != "snoozed") return Parsed.Inactive(syncId)

        val reminderId = item.optLong("id", -1)
        if (reminderId <= 0) return invalid()
        val noteId = item.optLong("noteId", -1).takeIf { it > 0 }
        val location = parseLocation(item)
        val dueMs = stringOrNull(item, "dueAtUtc")?.let { text ->
            Recurrence.parseInstant(text)?.toEpochMilli() ?: return invalid()
        }
        if (location == null && dueMs == null) return invalid()

        val anchorMs = (stringOrNull(item, "scheduleAnchor") ?: stringOrNull(item, "scheduleAnchorAtUtc"))
            ?.let { Recurrence.parseInstant(it)?.toEpochMilli() } ?: dueMs
        val deepLink = stringOrNull(item, "deepLink")?.takeIf { it.startsWith("kept://note/") }
            ?: noteId?.let { "kept://note/$it?workspace=${encode(workspaceId)}&generation=${encode(generation)}" }
            ?: return invalid()

        return Parsed.Schedulable(ReminderSchedule(
            workspaceId = workspaceId,
            generation = generation,
            syncId = syncId,
            reminderId = reminderId,
            noteId = noteId,
            title = plainText(stringOrNull(item, "title")).ifBlank { defaultTitle },
            body = plainText(stringOrNull(item, "body")).ifBlank { null },
            deepLink = deepLink,
            timezone = item.optString("timezone").ifBlank { "UTC" },
            repeatRuleJson = if (item.isNull("repeatRule")) null else item.optString("repeatRule").ifBlank { null },
            scheduleVersion = item.optInt("scheduleVersion", 1).coerceAtLeast(1),
            anchorMs = anchorMs,
            // Ortserinnerungen lösen nur über den Ort aus.
            dueMs = if (location != null) null else dueMs,
            location = location
        ))
    }

    private fun parseLocation(item: JSONObject): ReminderSchedule.Location? {
        val name = stringOrNull(item, "locationName") ?: return null
        if (item.isNull("latitude") || item.isNull("longitude")) return null
        val latitude = item.optDouble("latitude")
        val longitude = item.optDouble("longitude")
        if (latitude.isNaN() || longitude.isNaN() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        val radius = item.optDouble("radiusMeters").takeIf { !it.isNaN() && it > 0 } ?: DEFAULT_RADIUS_METERS
        val trigger = if (item.optString("locationTrigger") == "leave") "leave" else "arrive"
        return ReminderSchedule.Location(name, latitude, longitude, radius, trigger)
    }

    /**
     * Gleicht die neue Projektion mit dem Bestand ab. Bei gleicher Planungsversion
     * bleibt nativer Fortschritt erhalten (bereits ausgelöst, weitergeschaltete Wiederholung).
     */
    fun merge(existing: List<ReminderSchedule>, projection: List<Parsed>): SyncPlan {
        val byKey = existing.associateBy { it.key }
        val next = LinkedHashMap<String, ReminderSchedule>()
        val skipped = mutableListOf<Skipped>()
        for (parsed in projection) {
            when (parsed) {
                is Parsed.Invalid -> skipped += parsed.skipped
                is Parsed.Inactive -> Unit
                is Parsed.Schedulable -> {
                    val incoming = parsed.schedule
                    val previous = byKey[incoming.key]
                    next[incoming.key] = when {
                        previous == null || previous.scheduleVersion != incoming.scheduleVersion -> incoming
                        incoming.location != null -> incoming.copy(
                            location = if (previous.isDone) null else incoming.location,
                            lastOccurrenceId = previous.lastOccurrenceId
                        )
                        previous.isDone -> previous.copy(title = incoming.title, body = incoming.body, deepLink = incoming.deepLink)
                        else -> incoming.copy(
                            dueMs = maxOf(previous.dueMs ?: Long.MIN_VALUE, incoming.dueMs ?: Long.MIN_VALUE),
                            lastOccurrenceId = previous.lastOccurrenceId
                        )
                    }
                }
            }
        }
        return SyncPlan(next.values.toList(), byKey.keys.filterNot(next::containsKey), skipped)
    }

    /** Zeittermin auslösen. [alarmDueMs]/[alarmVersion] stammen aus dem Wecker. */
    fun fire(schedule: ReminderSchedule?, alarmDueMs: Long?, alarmVersion: Int?, nowMs: Long): FireOutcome {
        val due = schedule?.dueMs ?: return FireOutcome.Ignore(null)
        if (alarmVersion != null && alarmVersion != schedule.scheduleVersion) return FireOutcome.Ignore(schedule)
        if ((alarmDueMs != null && alarmDueMs != due) || due > nowMs) return FireOutcome.Ignore(schedule)
        val occurrenceId = occurrenceId(schedule.syncId, due, schedule.scheduleVersion)
        val nextDue = Recurrence.parseRule(schedule.repeatRuleJson)?.let { rule ->
            Recurrence.nextDueAt(
                Instant.ofEpochMilli(due), rule, schedule.timezone, Instant.ofEpochMilli(nowMs),
                Instant.ofEpochMilli(schedule.anchorMs ?: due)
            )?.toEpochMilli()
        }
        return FireOutcome.Deliver(
            Occurrence(occurrenceId, due, nextDue, schedule.scheduleVersion, alert = nowMs - due <= ALERT_WINDOW_MS),
            schedule.copy(dueMs = nextDue, lastOccurrenceId = occurrenceId)
        )
    }

    /** Ortstermin auslösen; danach gilt die Erinnerung als erledigt. */
    fun locationTriggered(schedule: ReminderSchedule?, nowMs: Long): FireOutcome {
        if (schedule?.location == null) return FireOutcome.Ignore(null)
        val occurrenceId = occurrenceId(schedule.syncId, nowMs, schedule.scheduleVersion)
        return FireOutcome.Deliver(
            Occurrence(occurrenceId, nowMs, null, schedule.scheduleVersion, alert = true),
            schedule.copy(location = null, dueMs = null, lastOccurrenceId = occurrenceId)
        )
    }

    private fun stringOrNull(item: JSONObject, name: String): String? =
        if (item.has(name) && !item.isNull(name)) item.optString(name).takeIf { it.isNotBlank() } else null

    /** Notiz-HTML zu einfachem Text für Benachrichtigungen. */
    fun plainText(value: String?): String = (value ?: "")
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("<[^>]*>"), "")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
