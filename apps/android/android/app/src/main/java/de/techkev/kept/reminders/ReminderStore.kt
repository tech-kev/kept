package de.techkev.kept.reminders

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream

/** Persistenter Bestand aller nativ geplanten Termine (Schlüssel → Termin). */
object ReminderStore {
    private val LOCK = Any()

    fun <T> transaction(context: Context, body: (MutableMap<String, ReminderSchedule>) -> T): T = synchronized(LOCK) {
        val file = file(context)
        val before = if (file.exists()) file.readText() else null
        val schedules = LinkedHashMap<String, ReminderSchedule>()
        before?.let { text ->
            runCatching { JSONArray(text) }.getOrNull()?.let { array ->
                for (i in 0 until array.length()) {
                    runCatching { ReminderSchedule.fromJson(array.getJSONObject(i)) }.getOrNull()?.let { schedules[it.key] = it }
                }
            }
        }
        val result = body(schedules)
        val after = JSONArray(schedules.values.map { it.toJson() }).toString()
        if (after != before) write(file, after)
        result
    }

    fun all(context: Context): List<ReminderSchedule> = transaction(context) { it.values.toList() }

    fun get(context: Context, key: String): ReminderSchedule? = transaction(context) { it[key] }

    private fun file(context: Context) = File(context.applicationContext.filesDir, "reminders/schedules.json")

    private fun write(target: File, text: String) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(temp).use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        if (!temp.renameTo(target)) {
            target.delete()
            temp.renameTo(target)
        }
    }
}
