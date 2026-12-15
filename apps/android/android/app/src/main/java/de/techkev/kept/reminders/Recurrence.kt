package de.techkev.kept.reminders

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Wiederholte Erinnerungen, gleiche Regeln wie server/reminder-recurrence.js:
 * täglich, wöchentlich, monatlich und jährlich (Tag wird am Monatsende gekappt, 29.02. → 28.02.) und alle n Tage.
 * Die Uhrzeit bleibt in der Zeitzone der Erinnerung stabil, auch über Zeitumstellungen.
 */
object Recurrence {

    data class Rule(val type: String, val intervalDays: Int = 1)

    private val TYPES = setOf("daily", "weekly", "monthly", "yearly", "custom_days")
    private const val CATCH_UP_LIMIT = 100_000

    fun parseRule(json: String?): Rule? {
        if (json.isNullOrBlank()) return null
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val type = obj.optString("type")
        if (type !in TYPES) return null
        val interval = obj.optDouble("intervalDays", 1.0).let { if (it.isNaN() || it < 1) 1 else it.toInt() }
        return Rule(type, interval)
    }

    /**
     * Nächster Termin nach [now], ausgehend vom fälligen Termin [due].
     * [anchor] liefert Tag und Uhrzeit für monatliche Regeln (31. → 30./28.).
     */
    fun nextDueAt(due: Instant, rule: Rule, timezone: String, now: Instant, anchor: Instant = due): Instant? {
        val zone = runCatching { ZoneId.of(timezone) }.getOrDefault(ZoneOffset.UTC)
        val anchorLocal = anchor.atZone(zone).toLocalDateTime()
        val nanos = anchor.atZone(ZoneOffset.UTC).nano
        var local = due.atZone(zone).toLocalDateTime()
        val stepDays = when (rule.type) {
            "daily" -> 1L
            "weekly" -> 7L
            "custom_days" -> rule.intervalDays.coerceAtLeast(1).toLong()
            else -> 0L
        }
        repeat(CATCH_UP_LIMIT) {
            local = if (rule.type == "monthly" || rule.type == "yearly") {
                val firstOfNext = LocalDate.of(local.year, local.month, 1).plusMonths(if (rule.type == "yearly") 12 else 1)
                val day = minOf(anchorLocal.dayOfMonth, firstOfNext.lengthOfMonth())
                LocalDateTime.of(firstOfNext.withDayOfMonth(day), anchorLocal.toLocalTime().withNano(0))
            } else {
                // Fork tech-kev: Uhrzeit vom Anker wie bei monatlich. Sonst blieb eine Erinnerung
                // aus der Sommerzeit-Lücke (02:30 -> 03:30) an allen Folgetagen eine Stunde zu spät.
                LocalDateTime.of(local.toLocalDate().plusDays(stepDays), anchorLocal.toLocalTime().withNano(0))
            }
            val next = resolve(local.withNano(nanos), zone)
            if (next.isAfter(now)) return next
            local = next.atZone(zone).toLocalDateTime()
        }
        throw IllegalStateException("Reminder recurrence exceeded the catch-up limit.")
    }

    /**
     * Wandelt eine Wanduhrzeit in einen Zeitpunkt um: In einer Lücke (Sommerzeit)
     * geht es vorwärts, bei doppelten Zeiten (Winterzeit) gilt der frühere Zeitpunkt.
     */
    fun resolve(local: LocalDateTime, zone: ZoneId): Instant =
        ZonedDateTime.ofLocal(local, zone, null).withEarlierOffsetAtOverlap().toInstant()

    fun parseInstant(value: String?): Instant? {
        if (value.isNullOrBlank()) return null
        return runCatching { Instant.parse(value) }.getOrNull()
            ?: runCatching { java.time.OffsetDateTime.parse(value).toInstant() }.getOrNull()
    }

    private val ISO_MILLIS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    /** ISO-8601 mit Millisekunden, wie Date.prototype.toISOString(). */
    fun format(instant: Instant): String = ISO_MILLIS.format(instant.truncatedTo(ChronoUnit.MILLIS))
}
