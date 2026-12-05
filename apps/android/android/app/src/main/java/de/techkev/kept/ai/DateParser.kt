package de.techkev.kept.ai

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * Findet Zeitangaben in gesprochenem Text (Deutsch und Englisch), z. B.
 * „morgen um 9“, „nächsten Freitag abends“, „in 20 Minuten“, „am 24.12. um 18:30“,
 * „tomorrow at 9am“, „next friday evening“, „every monday“.
 */
object DateParser {

    data class Match(
        val due: ZonedDateTime,
        /** Wiederholung als JSON (Format des Frontends), z. B. {"type":"weekly"} */
        val repeatRule: String?,
        /** Textstellen, die zur Zeitangabe gehören (zum Entfernen aus dem Notiztext). */
        val ranges: List<IntRange>
    )

    private const val DEFAULT_HOUR = 9

    /** Unicode-fähige Muster, damit \b auch vor Umlauten greift (übermorgen, täglich). */
    private fun rx(pattern: String) = Regex("(?U)$pattern")

    private val WEEKDAYS = mapOf(
        "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY,
        "thursday" to DayOfWeek.THURSDAY, "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY,
        "sunday" to DayOfWeek.SUNDAY,
        "montag" to DayOfWeek.MONDAY, "dienstag" to DayOfWeek.TUESDAY, "mittwoch" to DayOfWeek.WEDNESDAY,
        "donnerstag" to DayOfWeek.THURSDAY, "freitag" to DayOfWeek.FRIDAY, "samstag" to DayOfWeek.SATURDAY,
        "sonnabend" to DayOfWeek.SATURDAY, "sonntag" to DayOfWeek.SUNDAY
    )

    private val MONTHS = mapOf(
        "january" to 1, "february" to 2, "march" to 3, "april" to 4, "may" to 5, "june" to 6, "july" to 7,
        "august" to 8, "september" to 9, "october" to 10, "november" to 11, "december" to 12,
        "januar" to 1, "jänner" to 1, "februar" to 2, "märz" to 3, "maerz" to 3, "mai" to 5, "juni" to 6,
        "juli" to 7, "oktober" to 10, "dezember" to 12,
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "jun" to 6, "jul" to 7, "aug" to 8, "sep" to 9,
        "sept" to 9, "oct" to 10, "okt" to 10, "nov" to 11, "dec" to 12, "dez" to 12
    )

    private val NUMBER_WORDS = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8,
        "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30,
        "a" to 1, "an" to 1, "half an" to 30,
        "ein" to 1, "eine" to 1, "einer" to 1, "einem" to 1, "zwei" to 2, "drei" to 3, "vier" to 4, "fünf" to 5,
        "sechs" to 6, "sieben" to 7, "acht" to 8, "neun" to 9, "zehn" to 10, "elf" to 11, "zwölf" to 12,
        "fünfzehn" to 15, "zwanzig" to 20, "dreißig" to 30, "einer halben" to 30
    )

    /** Tageszeiten ohne Uhrzeit: morgens 9, mittags 12, nachmittags 15, abends 19, nachts 21. */
    private val DAY_PARTS = listOf(
        rx("""\b(morning|morgens|vormittags|früh)\b""") to 9,
        rx("""\b(noon|midday|mittags|mittag)\b""") to 12,
        rx("""\b(afternoon|nachmittags|nachmittag)\b""") to 15,
        rx("""\b(evening|tonight|abends|abend|heute abend)\b""") to 19,
        rx("""\b(night|nachts|nacht)\b""") to 21,
        rx("""\b(midnight|mitternacht)\b""") to 0
    )

    private val NUM = """(\d+|${NUMBER_WORDS.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }})"""

    fun parse(text: String, now: ZonedDateTime): Match? {
        val lower = text.lowercase()
        val ranges = mutableListOf<IntRange>()
        var date: LocalDate? = null
        var time: LocalTime? = null
        var repeat: String? = null
        var explicitDayPart = false

        fun take(match: MatchResult) { ranges += match.range }

        // Relative Dauer: „in 20 Minuten“, „in 2 hours“
        rx("""\b(?:in|nach)\s+$NUM\s+(minuten?|minutes?|mins?|stunden?|hours?|hrs?|tagen?|days?|wochen?|weeks?)\b""")
            .find(lower)?.let { match ->
                val amount = number(match.groupValues[1]) ?: return@let
                val unit = match.groupValues[2]
                val due = when {
                    unit.startsWith("min") -> now.plusMinutes(amount.toLong())
                    unit.startsWith("stund") || unit.startsWith("hour") || unit.startsWith("hr") -> now.plusHours(amount.toLong())
                    unit.startsWith("tag") || unit.startsWith("day") -> now.plusDays(amount.toLong())
                    else -> now.plusWeeks(amount.toLong())
                }
                take(match)
                if (unit.startsWith("min") || unit.startsWith("stund") || unit.startsWith("hour") || unit.startsWith("hr")) {
                    return Match(due.truncatedTo(ChronoUnit.MINUTES), null, ranges)
                }
                date = due.toLocalDate()
            }

        // Wiederholungen
        rx("""\b(every\s*day|daily|jeden\s+tag|täglich|taeglich)\b""").find(lower)?.let { repeat = """{"type":"daily"}"""; take(it) }
        rx("""\b(every\s*week|weekly|jede\s+woche|wöchentlich|woechentlich)\b""").find(lower)?.let { repeat = """{"type":"weekly"}"""; take(it) }
        rx("""\b(every\s*month|monthly|jeden\s+monat|monatlich)\b""").find(lower)?.let { repeat = """{"type":"monthly"}"""; take(it) }
        rx("""\b(?:every|alle)\s+$NUM\s+(?:days|tage)\b""").find(lower)?.let { match ->
            number(match.groupValues[1])?.let { days -> repeat = """{"type":"custom_days","intervalDays":$days}"""; take(match) }
        }

        // Tage
        when {
            rx("""\b(day after tomorrow|übermorgen|uebermorgen)\b""").find(lower)?.also(::take) != null -> date = now.toLocalDate().plusDays(2)
            rx("""\b(tomorrow|morgen)\b""").find(lower)?.also(::take) != null ->
                date = now.toLocalDate().plusDays(1)
            rx("""\b(today|heute|tonight)\b""").find(lower)?.also(::take) != null -> date = now.toLocalDate()
        }

        // Wochentage: „next friday“, „nächsten Freitag“, „am Freitag“, „every monday“, „jeden Montag“
        val weekdayPattern = WEEKDAYS.keys.joinToString("|")
        rx("""\b(?:(next|this|on|every|nächsten|naechsten|kommenden|diesen|am|jeden)\s+)?($weekdayPattern)s?\b""")
            .find(lower)?.let { match ->
                val day = WEEKDAYS[match.groupValues[2]] ?: return@let
                val modifier = match.groupValues[1]
                var target = now.toLocalDate().with(TemporalAdjusters.nextOrSame(day))
                if (target == now.toLocalDate() && modifier in setOf("next", "nächsten", "naechsten", "kommenden")) target = target.plusWeeks(1)
                if (modifier in setOf("every", "jeden")) repeat = """{"type":"weekly"}"""
                date = target
                take(match)
            }

        // Kalenderdaten: „24.12.“, „24.12.2026“, „12/24“, „24. Dezember“, „December 24th“
        rx("""\b(?:am\s+|on\s+)?(\d{1,2})\.(\d{1,2})\.(\d{2,4})?""").find(lower)?.let { match ->
            val day = match.groupValues[1].toInt()
            val month = match.groupValues[2].toInt()
            val year = match.groupValues[3].takeIf { it.isNotEmpty() }?.toInt()?.let { if (it < 100) 2000 + it else it }
            calendarDate(now, day, month, year)?.let { date = it; take(match) }
        } ?: rx("""\b(?:on\s+)?(\d{1,2})/(\d{1,2})(?:/(\d{2,4}))?\b""").find(lower)?.let { match ->
            val month = match.groupValues[1].toInt()
            val day = match.groupValues[2].toInt()
            val year = match.groupValues[3].takeIf { it.isNotEmpty() }?.toInt()?.let { if (it < 100) 2000 + it else it }
            calendarDate(now, day, month, year)?.let { date = it; take(match) }
        } ?: run {
            val monthPattern = MONTHS.keys.sortedByDescending { it.length }.joinToString("|")
            (rx("""\b(?:am\s+|on\s+(?:the\s+)?)?(\d{1,2})(?:\.|st|nd|rd|th)?\s+(?:of\s+)?($monthPattern)\b""").find(lower)
                ?.let { it to Pair(it.groupValues[1].toInt(), MONTHS[it.groupValues[2]]!!) }
                ?: rx("""\b(?:on\s+)?($monthPattern)\s+(\d{1,2})(?:st|nd|rd|th)?\b""").find(lower)
                    ?.let { it to Pair(it.groupValues[2].toInt(), MONTHS[it.groupValues[1]]!!) })
                ?.let { (match, dayMonth) ->
                    calendarDate(now, dayMonth.first, dayMonth.second, null)?.let { date = it; take(match) }
                }
        }

        // Uhrzeiten: „um 9“, „um 18:30 Uhr“, „at 9am“, „9:15 pm“, „halb 8“.
        // Gesucht wird im Text ohne die schon erkannten Datumsangaben („24.12.“ ist keine Uhrzeit).
        val masked = mask(lower, ranges)
        rx("""\b(?:um|at|gegen|around|by)?\s*(\d{1,2})(?::|\.)(\d{2})\s*(uhr|am|pm|a\.m\.|p\.m\.)?""").find(masked)
            ?.let { match ->
                time = clock(match.groupValues[1].toInt(), match.groupValues[2].toInt(), match.groupValues[3]); take(match)
            }
            ?: rx("""\b(?:um|at|gegen|around|by)\s+(\d{1,2})\s*(uhr|am|pm|a\.m\.|p\.m\.)?\b""").find(masked)?.let { match ->
                time = clock(match.groupValues[1].toInt(), 0, match.groupValues[2]); take(match)
            }
            ?: rx("""\b(\d{1,2})\s*(uhr|am|pm|a\.m\.|p\.m\.)""").find(masked)?.let { match ->
                time = clock(match.groupValues[1].toInt(), 0, match.groupValues[2]); take(match)
            }
            ?: rx("""\b(?:um\s+)?halb\s+(\d{1,2})\b""").find(masked)?.let { match ->
                time = clock((match.groupValues[1].toInt() - 1 + 24) % 24, 30, ""); take(match)
            }

        // Tageszeit ohne genaue Uhrzeit oder als am/pm-Hinweis („um 7 abends“)
        for ((pattern, hour) in DAY_PARTS) {
            val match = pattern.find(lower) ?: continue
            take(match)
            explicitDayPart = true
            val current = time
            time = when {
                current == null -> LocalTime.of(hour, 0)
                hour >= 15 && current.hour < 12 -> current.plusHours(12)
                else -> current
            }
            break
        }

        if (date == null && time == null && repeat == null) return null
        val zone = now.zone
        var day = date ?: now.toLocalDate()
        val clockTime = time ?: LocalTime.of(DEFAULT_HOUR, 0)
        var due = ZonedDateTime.of(day, clockTime, zone)
        // Uhrzeit ohne Datum, die heute schon vorbei ist: morgen.
        if (date == null && due.isBefore(now)) {
            day = day.plusDays(1)
            due = ZonedDateTime.of(day, clockTime, zone)
        }
        if (date == null && time == null && !explicitDayPart && repeat != null) {
            due = ZonedDateTime.of(now.toLocalDate().plusDays(1), clockTime, zone)
        }
        return Match(due, repeat, ranges.sortedBy { it.first })
    }

    private fun number(token: String): Int? = token.toIntOrNull() ?: NUMBER_WORDS[token.trim()]

    private fun clock(hour: Int, minute: Int, suffix: String): LocalTime? {
        if (hour !in 0..24 || minute !in 0..59) return null
        var h = hour % 24
        when {
            suffix.startsWith("p") && h < 12 -> h += 12
            suffix.startsWith("a") && h == 12 -> h = 0
        }
        return LocalTime.of(h, minute)
    }

    private fun calendarDate(now: ZonedDateTime, day: Int, month: Int, year: Int?): LocalDate? {
        val today = now.toLocalDate()
        val candidate = runCatching { LocalDate.of(year ?: today.year, month, day) }.getOrNull() ?: return null
        return if (year == null && candidate.isBefore(today)) candidate.plusYears(1) else candidate
    }

    private fun mask(text: String, ranges: List<IntRange>): String {
        val chars = text.toCharArray()
        ranges.forEach { range -> for (i in range) if (i in chars.indices) chars[i] = ' ' }
        return String(chars)
    }

    /** Entfernt die erkannten Zeitangaben aus dem Text. */
    fun strip(text: String, ranges: List<IntRange>): String {
        if (ranges.isEmpty()) return text
        val builder = StringBuilder(text)
        ranges.sortedByDescending { it.first }.forEach { range ->
            if (range.first >= 0 && range.last < builder.length) builder.replace(range.first, range.last + 1, " ")
        }
        return builder.toString().replace(Regex("\\s+"), " ").trim()
    }
}
