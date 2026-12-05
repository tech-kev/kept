package de.techkev.kept.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import de.techkev.kept.MainActivity
import de.techkev.kept.R
import de.techkev.kept.i18n.keptString
import org.json.JSONArray
import org.json.JSONObject

/**
 * Benachrichtigungen für Erinnerungen. Angezeigte Benachrichtigungen werden
 * gemerkt, damit sie nach einem Neustart wieder erscheinen und beim Löschen
 * oder Erledigen der Erinnerung verschwinden.
 */
object KeptNotifications {
    const val CHANNEL_REMINDERS = "kept_reminders"
    const val CHANNEL_LOCATION = "kept_location_reminders"
    const val CHANNEL_MONITORING = "kept_location_monitoring"
    const val EXTRA_NOTIFICATION_KEY = "de.techkev.kept.NOTIFICATION_KEY"

    private const val PREFS = "kept_shown_notifications"
    private const val KEY_RECORDS = "records"
    /** Nach dieser Zeit wird eine angezeigte Benachrichtigung nicht mehr wiederhergestellt. */
    private const val RESTORE_WINDOW_MS = 14L * 24 * 60 * 60 * 1000

    data class Shown(
        val key: String,
        val tag: String,
        val id: Int,
        val channel: String,
        val title: String,
        val body: String?,
        val deepLink: String?,
        val postedAtMs: Long
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("key", key).put("tag", tag).put("id", id).put("channel", channel)
            .put("title", title).put("body", body ?: JSONObject.NULL)
            .put("deepLink", deepLink ?: JSONObject.NULL).put("postedAtMs", postedAtMs)

        companion object {
            fun fromJson(json: JSONObject) = Shown(
                json.getString("key"), json.getString("tag"), json.getInt("id"), json.getString("channel"),
                json.getString("title"), json.optString("body").takeIf { !json.isNull("body") },
                json.optString("deepLink").takeIf { !json.isNull("deepLink") }, json.getLong("postedAtMs")
            )
        }
    }

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL_REMINDERS, context.keptString(R.string.channel_reminders), NotificationManager.IMPORTANCE_HIGH
        ).apply { description = context.keptString(R.string.channel_reminders_description) })
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL_LOCATION, context.keptString(R.string.channel_location_reminders), NotificationManager.IMPORTANCE_HIGH
        ).apply { description = context.keptString(R.string.channel_location_reminders_description) })
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL_MONITORING, context.keptString(R.string.channel_location_monitoring), NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.keptString(R.string.channel_location_monitoring_description)
            setShowBadge(false)
        })
    }

    fun areEnabled(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun hasPermission(context: Context): Boolean = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun reminderChannelImportance(context: Context): Int? =
        context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_REMINDERS)?.importance

    /**
     * Zeigt eine Erinnerung. Gleicher [tag] ersetzt eine vorherige Benachrichtigung.
     * Liefert false, wenn Android das Anzeigen nicht erlaubt.
     */
    fun post(
        context: Context,
        tag: String,
        title: String,
        body: String?,
        deepLink: String?,
        channel: String = CHANNEL_REMINDERS,
        restored: Boolean = false,
        postedAtMs: Long = System.currentTimeMillis()
    ): Boolean {
        ensureChannels(context)
        val record = Shown(tag, tag, tag.hashCode(), channel, title, body, deepLink, postedAtMs)
        if (!hasPermission(context) || !areEnabled(context)) {
            DebugLog.add(context, "notification blocked: $tag")
            return false
        }
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_kept)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body ?: title))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setWhen(postedAtMs)
            .setShowWhen(true)
            .setColor(0xFFFBBC04.toInt())
            .setContentIntent(tapIntent(context, record))
            .setDeleteIntent(dismissIntent(context, record))
        if (restored) builder.setOnlyAlertOnce(true).setSilent(true)
        try {
            NotificationManagerCompat.from(context).notify(record.tag, record.id, builder.build())
        } catch (error: SecurityException) {
            DebugLog.add(context, "notification denied: ${error.message}")
            return false
        }
        remember(context, record)
        DebugLog.add(context, "notification posted: $tag")
        return true
    }

    fun cancel(context: Context, tag: String) {
        NotificationManagerCompat.from(context).cancel(tag, tag.hashCode())
        forget(context, setOf(tag))
    }

    /** Entfernt alle Benachrichtigungen, deren Tag mit [prefix] beginnt. */
    fun cancelByPrefix(context: Context, prefix: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val tags = mutableSetOf<String>()
        manager.activeNotifications.forEach { active -> active.tag?.takeIf { it.startsWith(prefix) }?.let(tags::add) }
        records(context).filter { it.tag.startsWith(prefix) }.forEach { tags += it.tag }
        tags.forEach { manager.cancel(it, it.hashCode()) }
        forget(context, tags)
    }

    /** Nach einem Neustart: Benachrichtigungen, die noch nicht weggewischt waren, erneut zeigen. */
    fun restoreAfterReboot(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val (keep, drop) = records(context).partition { nowMs - it.postedAtMs <= RESTORE_WINDOW_MS }
        forget(context, drop.map { it.key }.toSet())
        keep.forEach { post(context, it.tag, it.title, it.body, it.deepLink, it.channel, restored = true, postedAtMs = it.postedAtMs) }
    }

    /** Antippen öffnet die App; die Benachrichtigung muss dann nicht wiederhergestellt werden. */
    fun forgetTapped(context: Context, intent: Intent?) {
        intent?.getStringExtra(EXTRA_NOTIFICATION_KEY)?.let { forget(context, setOf(it)) }
    }

    private fun tapIntent(context: Context, record: Shown): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            record.deepLink?.let { data = Uri.parse(it) }
            putExtra(EXTRA_NOTIFICATION_KEY, record.key)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(
            context, record.id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun dismissIntent(context: Context, record: Shown): PendingIntent {
        val intent = Intent(context, NotificationDismissedReceiver::class.java)
            .putExtra(EXTRA_NOTIFICATION_KEY, record.key)
        return PendingIntent.getBroadcast(
            context, record.id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    // ---------------------------------------------------------------------

    @Synchronized
    fun records(context: Context): List<Shown> {
        val raw = prefs(context).getString(KEY_RECORDS, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { runCatching { Shown.fromJson(array.getJSONObject(it)) }.getOrNull() }
    }

    @Synchronized
    private fun remember(context: Context, record: Shown) {
        val updated = records(context).filterNot { it.key == record.key } + record
        save(context, updated.takeLast(200))
    }

    @Synchronized
    fun forget(context: Context, keys: Set<String>) {
        if (keys.isEmpty()) return
        save(context, records(context).filterNot { it.key in keys })
    }

    private fun save(context: Context, records: List<Shown>) {
        prefs(context).edit().putString(KEY_RECORDS, JSONArray(records.map { it.toJson() }).toString()).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Weggewischte Benachrichtigungen nicht nach einem Neustart wiederherstellen. */
class NotificationDismissedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra(KeptNotifications.EXTRA_NOTIFICATION_KEY)?.let {
            KeptNotifications.forget(context, setOf(it))
        }
    }
}

/** Kleines Protokoll für die Fehlersuche (Plugin-Methoden getNotificationDebugLog u. a.). */
object DebugLog {
    private const val PREFS = "kept_debug_log"
    private const val KEY = "entries"
    private const val MAX = 200

    @Synchronized
    fun add(context: Context, message: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val array = runCatching { JSONArray(prefs.getString(KEY, "[]")) }.getOrDefault(JSONArray())
        array.put(JSONObject().put("at", System.currentTimeMillis()).put("message", message))
        val trimmed = JSONArray()
        for (i in maxOf(0, array.length() - MAX) until array.length()) trimmed.put(array.get(i))
        prefs.edit().putString(KEY, trimmed.toString()).apply()
    }

    @Synchronized
    fun entries(context: Context): JSONArray =
        runCatching {
            JSONArray(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]"))
        }.getOrDefault(JSONArray())

    @Synchronized
    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }
}
