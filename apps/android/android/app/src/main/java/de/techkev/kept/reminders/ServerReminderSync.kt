package de.techkev.kept.reminders

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import de.techkev.kept.notifications.DebugLog
import de.techkev.kept.notifications.KeptNotifications
import de.techkev.kept.server.ServerHttp
import de.techkev.kept.server.ServerSettings
import de.techkev.kept.widget.WidgetAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Erinnerungen vom Server holen, auch wenn die App geschlossen ist (SOF-109).
 *
 * Sonst plant die App Wecker nur aus der Projektion des Frontends, und die
 * entsteht nur, solange die WebView läuft. Eine im Web gesetzte Erinnerung kam
 * dadurch erst beim nächsten Öffnen der App an. Ein WorkManager-Job fragt
 * deshalb alle 15 Minuten (das Minimum von Android) und beim Verlassen der App
 * GET /api/reminders ab und stellt für jede anstehende Zeiterinnerung einen
 * Wecker im Pseudo-Arbeitsbereich „__legacy/server“.
 *
 * Das Sitzungstoken übernimmt [WidgetAuth] aus der WebView (beim Öffnen und
 * Verlassen der App), dasselbe, das auch die Widgets nutzen.
 *
 * Doppelte Benachrichtigungen verhindert zweierlei: Termine, die das Frontend
 * schon zur selben Zeit plant, werden nicht noch einmal gestellt, und jede
 * Benachrichtigung wird über [claimDelivery] nur einmal pro Termin gezeigt.
 * Ortserinnerungen bleiben beim Frontend.
 */
object ServerReminderSync {
    const val GENERATION = "server"

    private const val PERIODIC_WORK = "kept-server-reminders"
    private const val ONE_TIME_WORK = "kept-server-reminders-now"
    private const val DONE_WORK = "kept-server-reminder-done-"

    /** Verpasste Termine dieser Länge werden beim nächsten Abgleich noch gemeldet. */
    const val CATCH_UP_MS = 30 * 60_000L

    /** Zwei Termine derselben Erinnerung gelten in diesem Abstand als derselbe. */
    const val SAME_TIME_MS = 2 * 60_000L

    private const val DELIVERIES_PREFS = "kept_reminder_deliveries"
    private const val DELIVERIES_KEY = "deliveries"
    private const val DELIVERIES_KEEP_MS = 3 * 24 * 60 * 60_000L

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    data class Session(val url: String, val token: String)

    fun session(context: Context): Session? {
        val url = ServerSettings.serverUrl(context) ?: return null
        val token = WidgetAuth.token(context, url) ?: return null
        return Session(url, token)
    }

    /** Nach jeder Übernahme des Tokens: Abgleich einrichten oder ohne Sitzung beenden. */
    fun onSessionChanged(context: Context, syncImmediately: Boolean) {
        if (session(context) == null) {
            stop(context)
            return
        }
        schedule(context)
        if (syncImmediately) syncNow(context)
    }

    /** Regelmäßigen Abgleich einrichten, sobald ein Sitzungstoken vorliegt. */
    fun schedule(context: Context) {
        if (session(context) == null) return
        val request = PeriodicWorkRequestBuilder<ServerReminderWorker>(15, TimeUnit.MINUTES)
            .setConstraints(network)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Sofort abgleichen, sobald Netz da ist (z. B. beim Verlassen der App). */
    fun syncNow(context: Context) {
        if (session(context) == null) return
        val request = OneTimeWorkRequestBuilder<ServerReminderWorker>().setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniqueWork(ONE_TIME_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    /** Nach dem Abmelden: Abgleich beenden und die Server-Termine entfernen. */
    fun stop(context: Context) {
        val work = WorkManager.getInstance(context)
        work.cancelUniqueWork(PERIODIC_WORK)
        work.cancelUniqueWork(ONE_TIME_WORK)
        LegacyReminders.replace(context, GENERATION, emptyList())
    }

    /** „Als erledigt markieren“ für einen Termin aus dem Server-Abgleich, sobald Netz da ist. */
    fun markDone(context: Context, syncId: String) {
        if (session(context) == null) return
        val request = OneTimeWorkRequestBuilder<ServerReminderDoneWorker>()
            .setConstraints(network)
            .setInputData(workDataOf(ServerReminderDoneWorker.SYNC_ID to syncId))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(DONE_WORK + syncId, ExistingWorkPolicy.KEEP, request)
    }

    /** Server-ID einer Erinnerung aus GET /api/reminders, wenn sie noch abzuhaken ist (nicht wiederkehrend). */
    fun doneTarget(reminders: JSONArray, syncId: String): Long? {
        for (index in 0 until reminders.length()) {
            val json = reminders.optJSONObject(index) ?: continue
            val id = json.optLong("id", -1).takeIf { it > 0 } ?: continue
            if ((text(json, "syncId") ?: id.toString()) != syncId) continue
            if (text(json, "repeatRule") != null || json.optString("status") == "dismissed") return null
            return id
        }
        return null
    }

    data class Plan(val schedules: List<ReminderSchedule>, val catchUp: List<ReminderSchedule>)

    /**
     * Aus der Antwort von GET /api/reminders die zu stellenden Wecker und die
     * nachzuholenden Benachrichtigungen bestimmen. [existing] sind alle nativ
     * geplanten Termine.
     */
    fun plan(reminders: JSONArray, existing: List<ReminderSchedule>, nowMs: Long, defaultTitle: String): Plan {
        val frontend = existing.filter { it.workspaceId != LegacyReminders.WORKSPACE }.groupBy { it.syncId }
        val schedules = mutableListOf<ReminderSchedule>()
        val catchUp = mutableListOf<ReminderSchedule>()
        for (index in 0 until reminders.length()) {
            val json = reminders.optJSONObject(index) ?: continue
            val schedule = schedule(json, defaultTitle) ?: continue
            val due = schedule.dueMs ?: continue
            val known = frontend[schedule.syncId].orEmpty()
            when (json.optString("status")) {
                "pending", "snoozed" -> when {
                    due > nowMs -> if (known.none { it.dueMs != null && abs(it.dueMs - due) < SAME_TIME_MS }) schedules += schedule
                    due > nowMs - CATCH_UP_MS && known.isEmpty() -> catchUp += schedule
                }
                // Der Server hat den Termin schon ausgelöst, das Handy hatte ihn aber nicht geplant.
                "fired" -> if (due in (nowMs - CATCH_UP_MS)..nowMs && known.isEmpty()) catchUp += schedule
            }
        }
        return Plan(schedules, catchUp)
    }

    private fun schedule(json: JSONObject, defaultTitle: String): ReminderSchedule? {
        val id = json.optLong("id", -1).takeIf { it > 0 } ?: return null
        // Ortserinnerungen überwacht weiter das Frontend (Geofences), nicht die Uhrzeit.
        if (json.optJSONObject("location") != null || (json.has("latitude") && !json.isNull("latitude"))) return null
        val due = parseUtc(text(json, "dueAtUtc")) ?: return null
        val noteId = json.optLong("noteId", -1).takeIf { it > 0 && !json.isNull("noteId") }
        return ReminderSchedule(
            workspaceId = LegacyReminders.WORKSPACE,
            generation = GENERATION,
            syncId = text(json, "syncId") ?: id.toString(),
            reminderId = id,
            noteId = noteId,
            title = text(json, "title") ?: defaultTitle,
            body = text(json, "body"),
            deepLink = text(json, "deepLink") ?: noteId?.let { "kept://note/$it" },
            timezone = text(json, "timezone") ?: "UTC",
            repeatRuleJson = null,
            scheduleVersion = 1,
            anchorMs = due,
            dueMs = due,
            location = null
        )
    }

    private fun text(json: JSONObject, key: String): String? =
        if (!json.has(key) || json.isNull(key)) null else json.optString(key).trim().ifEmpty { null }

    internal fun parseUtc(value: String?): Long? {
        if (value == null) return null
        return runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(value.replace(' ', 'T')).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }

    /** Ergebnis von GET /api/reminders übernehmen. */
    fun apply(context: Context, reminders: JSONArray, nowMs: Long = System.currentTimeMillis()) {
        // Fork tech-kev: kein Ersatztitel, die Benachrichtigung zeigt dann nur den Text.
        val plan = plan(reminders, ReminderStore.all(context), nowMs, "")
        LegacyReminders.replace(context, GENERATION, plan.schedules, nowMs)
        for (missed in plan.catchUp) {
            if (!claimDelivery(context, missed.syncId, missed.dueMs!!)) continue
            KeptNotifications.post(
                context, WorkspaceReminders.notificationTag(missed.key), missed.title, missed.body,
                missed.deepLink, KeptNotifications.CHANNEL_REMINDERS
            )
        }
        DebugLog.add(context, "server reminders: ${plan.schedules.size} armed, ${plan.catchUp.size} caught up")
    }

    /**
     * Eine Benachrichtigung pro Termin: true beim ersten Aufruf für diese
     * Erinnerung und Zeit, danach false. Gilt für Frontend- und Server-Termine.
     */
    @Synchronized
    fun claimDelivery(context: Context, syncId: String, dueMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(DELIVERIES_PREFS, Context.MODE_PRIVATE)
        val stored = runCatching { JSONArray(prefs.getString(DELIVERIES_KEY, "[]")) }.getOrDefault(JSONArray())
        val kept = JSONArray()
        var seen = false
        for (i in 0 until stored.length()) {
            val entry = stored.optJSONObject(i) ?: continue
            if (nowMs - entry.optLong("at") > DELIVERIES_KEEP_MS) continue
            if (entry.optString("syncId") == syncId && abs(entry.optLong("due") - dueMs) < SAME_TIME_MS) seen = true
            kept.put(entry)
        }
        if (!seen) kept.put(JSONObject().put("syncId", syncId).put("due", dueMs).put("at", nowMs))
        prefs.edit().putString(DELIVERIES_KEY, kept.toString()).apply()
        return !seen
    }
}

class ServerReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val session = ServerReminderSync.session(context) ?: return@withContext Result.success()
        val response = try {
            ServerHttp.request(context, "${session.url}/api/reminders", headers = mapOf("Authorization" to "Bearer ${session.token}"))
        } catch (error: IOException) {
            DebugLog.add(context, "server reminders: ${error.message}")
            return@withContext Result.retry()
        }
        when {
            // Abgemeldet oder Token abgelaufen: Wecker bleiben, das Frontend meldet die neue Sitzung.
            response.code == 401 || response.code == 403 -> Result.success()
            !response.ok -> Result.retry()
            else -> {
                runCatching { JSONArray(response.body) }.getOrNull()?.let { ServerReminderSync.apply(context, it) }
                Result.success()
            }
        }
    }
}

/** Hakt eine Erinnerung aus dem Server-Abgleich auf dem Server ab (Aktion „Als erledigt markieren“). */
class ServerReminderDoneWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val syncId = inputData.getString(SYNC_ID) ?: return@withContext Result.success()
        val session = ServerReminderSync.session(context) ?: return@withContext Result.success()
        val auth = mapOf("Authorization" to "Bearer ${session.token}")
        try {
            val list = ServerHttp.request(context, "${session.url}/api/reminders", headers = auth)
            if (list.code == 401 || list.code == 403) return@withContext Result.success()
            if (!list.ok) return@withContext Result.retry()
            val reminders = runCatching { JSONArray(list.body) }.getOrNull() ?: return@withContext Result.success()
            val id = ServerReminderSync.doneTarget(reminders, syncId) ?: return@withContext Result.success()
            val response = ServerHttp.request(
                context, "${session.url}/api/reminders/$id", method = "PATCH",
                jsonBody = JSONObject().put("status", "dismissed").toString(), headers = auth
            )
            DebugLog.add(context, "server reminder marked done: $id (${response.code})")
            if (response.code >= 500) Result.retry() else Result.success()
        } catch (error: IOException) {
            DebugLog.add(context, "server reminder done: ${error.message}")
            Result.retry()
        }
    }

    companion object {
        const val SYNC_ID = "syncId"
    }
}
