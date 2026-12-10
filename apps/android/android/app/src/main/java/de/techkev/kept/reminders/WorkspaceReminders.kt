package de.techkev.kept.reminders

import android.content.Context
import de.techkev.kept.location.LocationReminders
import de.techkev.kept.notifications.DebugLog
import de.techkev.kept.notifications.KeptNotifications
import de.techkev.kept.workspace.WorkspaceEvents
import de.techkev.kept.workspace.WorkspaceStore
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Erinnerungen des aktiven Arbeitsbereichs: übernimmt die Projektion des
 * Frontends (KeptWorkspace.syncReminders), stellt Wecker und Ortsüberwachung
 * und meldet jeden ausgelösten Termin als Aktion „reminder.occurrence“ zurück.
 */
object WorkspaceReminders {

    data class Skipped(val id: String, val reason: String)
    data class SyncResult(val exact: Boolean, val skipped: List<Skipped>)

    fun sync(
        context: Context,
        workspaceId: String,
        generation: String,
        reminders: JSONArray,
        nowMs: Long = System.currentTimeMillis()
    ): SyncResult {
        // Fork tech-kev: kein Ersatztitel, die Benachrichtigung zeigt dann nur den Text.
        val parsed = (0 until reminders.length()).mapNotNull { index ->
            reminders.optJSONObject(index)?.let { ReminderPlanner.parse(it, workspaceId, generation, "") }
        }
        val plan = ReminderStore.transaction(context) { schedules ->
            val existing = schedules.values.filter { it.workspaceId == workspaceId && it.generation == generation }
            val plan = ReminderPlanner.merge(existing, parsed)
            plan.removedKeys.forEach(schedules::remove)
            plan.schedules.forEach { schedules[it.key] = it }
            plan
        }
        // Fällt ein Termin weg (z. B. weil das Frontend ihn als ausgelöst markiert), bleibt
        // eine sichtbare Benachrichtigung stehen. Sie verschwindet erst über cancel().
        plan.removedKeys.forEach { ReminderAlarms.cancel(context, it) }

        var exact = ReminderAlarms.canScheduleExact(context)
        for (schedule in plan.schedules) {
            val due = schedule.dueMs ?: continue
            if (due <= nowMs) onAlarm(context, schedule.key, null, schedule.scheduleVersion, nowMs)
            else exact = ReminderAlarms.arm(context, schedule, due) && exact
        }
        val locationSkipped = LocationReminders.sync(context)
        DebugLog.add(context, "reminders synced: ${plan.schedules.size} active, ${plan.removedKeys.size} removed")
        return SyncResult(
            exact,
            plan.skipped.map { Skipped(it.id, it.reason) } + locationSkipped.map { Skipped(it, "locationPermissionRequired") }
        )
    }

    /** Wecker eines Zeittermins ist abgelaufen (oder ein verpasster Termin wird nachgeholt). */
    fun onAlarm(context: Context, key: String, alarmDueMs: Long?, alarmVersion: Int?, nowMs: Long) {
        var previous: ReminderSchedule? = null
        val outcome = ReminderStore.transaction(context) { schedules ->
            previous = schedules[key]
            ReminderPlanner.fire(schedules[key], alarmDueMs, alarmVersion, nowMs).also { result ->
                if (result is ReminderPlanner.FireOutcome.Deliver) schedules[key] = result.updated
            }
        }
        when (outcome) {
            is ReminderPlanner.FireOutcome.Deliver -> {
                deliver(context, previous!!, outcome, KeptNotifications.CHANNEL_REMINDERS)
                outcome.updated.dueMs?.let { ReminderAlarms.arm(context, outcome.updated, it) }
            }
            is ReminderPlanner.FireOutcome.Ignore -> outcome.rearm?.let { rearm ->
                val due = rearm.dueMs
                if (due != null && due > nowMs) ReminderAlarms.arm(context, rearm, due)
            }
        }
    }

    /** Ortserinnerung ausgelöst (Geofence oder Standortprüfung des Überwachungsdienstes). */
    fun onLocationTriggered(context: Context, key: String, nowMs: Long = System.currentTimeMillis()) {
        var previous: ReminderSchedule? = null
        val outcome = ReminderStore.transaction(context) { schedules ->
            previous = schedules[key]
            ReminderPlanner.locationTriggered(schedules[key], nowMs).also { result ->
                if (result is ReminderPlanner.FireOutcome.Deliver) schedules[key] = result.updated
            }
        }
        if (outcome is ReminderPlanner.FireOutcome.Deliver) {
            deliver(context, previous!!, outcome, KeptNotifications.CHANNEL_LOCATION)
            LocationReminders.sync(context)
        }
    }

    private fun deliver(
        context: Context,
        schedule: ReminderSchedule,
        outcome: ReminderPlanner.FireOutcome.Deliver,
        channel: String
    ) {
        val occurrence = outcome.occurrence
        if (LegacyReminders.isLegacy(schedule)) {
            if (schedule.location != null) {
                LegacyReminders.recordEvent(context, schedule, schedule.location.trigger, occurrence.dueMs)
            }
            // SOF-109: Termine vom Server-Abgleich nur melden, wenn das Frontend denselben
            // Termin nicht schon gemeldet hat.
            if (schedule.generation == ServerReminderSync.GENERATION &&
                !ServerReminderSync.claimDelivery(context, schedule.syncId, occurrence.dueMs)) return
            KeptNotifications.post(
                context, notificationTag(schedule.key), schedule.title, schedule.body, schedule.deepLink, channel,
                repeating = schedule.repeatRuleJson != null
            )
            return
        }
        val actionId = "occurrence-" + sha256("${schedule.key}|${occurrence.occurrenceId}").take(32)
        WorkspaceStore.get(context).enqueue(
            workspaceId = schedule.workspaceId,
            generation = schedule.generation,
            kind = "reminder.occurrence",
            targetSyncId = schedule.syncId,
            payload = occurrence.payload(),
            actionId = actionId
        )
        if (occurrence.alert && ServerReminderSync.claimDelivery(context, schedule.syncId, occurrence.dueMs)) {
            KeptNotifications.post(
                context, notificationTag(schedule.key), schedule.title, schedule.body, schedule.deepLink, channel,
                repeating = schedule.repeatRuleJson != null
            )
        }
        DebugLog.add(context, "reminder fired: ${occurrence.occurrenceId} alert=${occurrence.alert}")
        WorkspaceEvents.actionsQueued(context)
    }

    /**
     * Termine entfernen. [syncIds] = null betrifft alle Erinnerungen des Arbeitsbereichs.
     * [dismissOnly] blendet nur die Benachrichtigungen aus, die Termine bleiben.
     */
    fun cancel(context: Context, workspaceId: String, generation: String, syncIds: List<String>?, dismissOnly: Boolean) {
        val wanted = syncIds?.toSet()
        fun matches(schedule: ReminderSchedule) = schedule.workspaceId == workspaceId &&
            schedule.generation == generation && (wanted == null || schedule.syncId in wanted)

        if (wanted == null) KeptNotifications.cancelByPrefix(context, notificationPrefix(workspaceId, generation))
        else wanted.forEach { KeptNotifications.cancel(context, notificationTag(ReminderSchedule.key(workspaceId, generation, it))) }
        if (dismissOnly) return

        val removed = ReminderStore.transaction(context) { schedules ->
            schedules.values.filter(::matches).map { it.key }.also { keys -> keys.forEach(schedules::remove) }
        }
        removed.forEach { ReminderAlarms.cancel(context, it) }
        if (removed.isNotEmpty()) LocationReminders.sync(context)
    }

    /** Beim Wechsel des Arbeitsbereichs: Erinnerungen des alten Bereichs abschalten. */
    fun suppressWorkspace(context: Context, workspaceId: String, generation: String) =
        cancel(context, workspaceId, generation, null, false)

    /** Nach Neustart, Update oder Zeitumstellung: alle Wecker neu stellen, Verpasstes nachholen. */
    fun reArmAll(context: Context, nowMs: Long = System.currentTimeMillis()) {
        for (schedule in ReminderStore.all(context)) {
            val due = schedule.dueMs ?: continue
            if (due <= nowMs) onAlarm(context, schedule.key, null, schedule.scheduleVersion, nowMs)
            else ReminderAlarms.arm(context, schedule, due)
        }
        LocationReminders.sync(context)
    }

    /**
     * Aktion „Als erledigt markieren“ einer Benachrichtigung (Tag aus [notificationTag]).
     * Einmalige Erinnerungen bekommen den Status „dismissed“ wie beim Schließen im
     * Frontend (ReminderService.dismissFiredReminder). Bei wiederkehrenden endet
     * damit nur dieser Termin, die Serie läuft weiter.
     */
    fun markDone(context: Context, tag: String, repeating: Boolean) {
        val key = tag.removePrefix(TAG_PREFIX).takeIf { it != tag } ?: return
        val parts = key.split('|', limit = 3).takeIf { it.size == 3 && it.none(String::isBlank) } ?: return
        val (workspaceId, generation, syncId) = parts
        if (repeating || ReminderStore.get(context, key)?.repeatRuleJson != null) return
        if (workspaceId == LegacyReminders.WORKSPACE) {
            // Der Server-Abgleich kennt die Wiederholung nicht, der Worker fragt sie beim Server ab.
            if (generation == ServerReminderSync.GENERATION) ServerReminderSync.markDone(context, syncId)
            return
        }
        // Wie Widget-Häkchen: als Aktion für das Frontend, das sie beim nächsten Start übernimmt.
        WorkspaceStore.get(context).enqueue(
            workspaceId = workspaceId,
            generation = generation,
            kind = "reminder.upsert",
            targetSyncId = syncId,
            payload = JSONObject().put("status", "dismissed")
        )
        DebugLog.add(context, "reminder marked done: $syncId")
        WorkspaceEvents.actionsQueued(context)
    }

    const val TAG_PREFIX = "reminder|"

    fun notificationTag(key: String) = "$TAG_PREFIX$key"

    private fun notificationPrefix(workspaceId: String, generation: String) = "$TAG_PREFIX$workspaceId|$generation|"

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
