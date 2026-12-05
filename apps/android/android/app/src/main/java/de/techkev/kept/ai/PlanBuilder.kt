package de.techkev.kept.ai

import de.techkev.kept.reminders.Recurrence
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZonedDateTime
import java.util.Locale

/** Eingaben für die Planung: Kontext aus dem Frontend (KeptAIContext) und gespeicherte Orte. */
data class CaptureContext(
    val now: ZonedDateTime,
    val language: String,
    val notes: List<ContextNote>,
    val labels: List<String>,
    val places: List<Place>,
    /** Ortssuche für Ortserinnerungen (gespeicherte Orte, Geocoder, OpenStreetMap). */
    val resolvePlace: (String) -> Place?
) {
    data class ContextNote(val id: Long, val title: String, val isChecklist: Boolean, val preview: String, val labels: List<String>)
    data class Place(val name: String, val label: String?, val latitude: Double, val longitude: Double, val radiusMeters: Double)

    val german: Boolean get() = language.lowercase().startsWith("de")

    companion object {
        fun fromJson(context: JSONObject?, now: ZonedDateTime, language: String, resolvePlace: (String) -> Place?): CaptureContext {
            val notes = mutableListOf<ContextNote>()
            val seen = mutableSetOf<Long>()
            for (key in listOf("candidateNotes", "recentNotes")) {
                val array = context?.optJSONArray(key) ?: continue
                for (i in 0 until array.length()) {
                    val note = array.optJSONObject(i) ?: continue
                    val id = note.optLong("id", -1).takeIf { it > 0 && seen.add(it) } ?: continue
                    notes += ContextNote(
                        id,
                        note.optString("title").trim(),
                        note.optString("type") == "todo",
                        note.optString("bodyPreview").replace(Regex("<[^>]*>"), " ").trim(),
                        names(note.optJSONArray("labels"))
                    )
                }
            }
            val places = context?.optJSONArray("savedLocations")?.let { array ->
                (0 until array.length()).mapNotNull { i ->
                    val place = array.optJSONObject(i) ?: return@mapNotNull null
                    val lat = place.optDouble("latitude")
                    val lng = place.optDouble("longitude")
                    if (lat.isNaN() || lng.isNaN()) return@mapNotNull null
                    Place(place.optString("displayName").ifBlank { place.optString("name") }, place.optString("label").ifBlank { null },
                        lat, lng, place.optDouble("radiusMeters", 120.0))
                }
            } ?: emptyList()
            return CaptureContext(now, language, notes, names(context?.optJSONArray("labels")), places, resolvePlace)
        }

        private fun names(array: JSONArray?): List<String> = if (array == null) emptyList() else (0 until array.length()).mapNotNull {
            when (val value = array.opt(it)) {
                is JSONObject -> value.optString("name").ifBlank { null }
                is String -> value.ifBlank { null }
                else -> null
            }
        }
    }
}

/** Gemeinsame Bausteine für Regel- und KI-Planung. */
object PlanBuilder {

    private val LABEL_ALIASES = mapOf(
        "home" to listOf("home", "zuhause", "zu hause", "daheim", "heim", "nach hause"),
        "work" to listOf("work", "office", "arbeit", "büro", "buero", "job", "firma"),
        "school" to listOf("school", "schule", "uni", "universität"),
        "gym" to listOf("gym", "fitnessstudio", "fitness"),
    )

    fun normalize(text: String) = text.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** Sucht die gemeinte Notiz über ihren Titel (exakt, enthält, Wortüberlappung). */
    fun findNote(context: CaptureContext, phrase: String, preferChecklist: Boolean = false): CaptureContext.ContextNote? {
        val wanted = normalize(phrase).removeSuffix(" liste").removeSuffix(" list").removeSuffix(" note").removeSuffix(" notiz").trim()
        if (wanted.isEmpty()) return null
        val candidates = context.notes.filter { it.title.isNotBlank() }
        fun score(note: CaptureContext.ContextNote): Double {
            val title = normalize(note.title)
            var value = when {
                title == wanted -> 1.0
                title.startsWith(wanted) || wanted.startsWith(title) -> 0.85
                title.contains(wanted) || wanted.contains(title) -> 0.75
                else -> {
                    val a = title.split(" ").toSet()
                    val b = wanted.split(" ").toSet()
                    val overlap = a.intersect(b).size.toDouble()
                    if (overlap == 0.0) {
                        // „einkaufsliste“ ↔ „einkaufen“: gemeinsamer Wortstamm
                        val stemA = a.map { it.take(6) }.toSet()
                        val stemB = b.map { it.take(6) }.toSet()
                        if (stemA.intersect(stemB).any { it.length >= 5 }) 0.6 else 0.0
                    } else overlap / maxOf(a.size, b.size)
                }
            }
            if (preferChecklist && note.isChecklist) value += 0.05
            return value
        }
        return candidates.map { it to score(it) }.filter { it.second >= 0.5 }.maxByOrNull { it.second }?.first
    }

    /** Ort aus gespeicherten Orten (Name oder Typ wie „zuhause“/„work“), sonst über die Ortssuche. */
    fun findPlace(context: CaptureContext, phrase: String): CaptureContext.Place? {
        val wanted = normalize(phrase).removePrefix("dem ").removePrefix("der ").removePrefix("the ").trim()
        if (wanted.isEmpty()) return null
        context.places.firstOrNull { normalize(it.name) == wanted }?.let { return it }
        for ((label, aliases) in LABEL_ALIASES) {
            if (aliases.any { wanted == it || wanted.endsWith(" $it") }) {
                context.places.firstOrNull { it.label == label }?.let { return it }
            }
        }
        context.places.firstOrNull { normalize(it.name).contains(wanted) || wanted.contains(normalize(it.name)) }?.let { return it }
        return context.resolvePlace(phrase)
    }

    /** „Milch, Brot und Eier“ → [Milch, Brot, Eier] */
    fun splitItems(text: String): List<String> = text
        .split(Regex("""\s*(?:,|;|\n|\s+und\s+|\s+and\s+|\s+sowie\s+|\s+&\s+)\s*""", RegexOption.IGNORE_CASE))
        .map { it.trim().trim('.', '-', '•', '*').trim() }
        .filter { it.isNotEmpty() }
        .map { item -> item.replaceFirstChar { it.uppercase() } }

    fun capitalize(text: String) = text.trim().replaceFirstChar { it.uppercase() }

    // ---------------------------------------------------------------------
    // Aktionen (Format von src/app/interfaces/ai.ts)
    // ---------------------------------------------------------------------

    fun createText(title: String, text: String = ""): JSONObject =
        JSONObject().put("type", "create_text_note").put("title", title).put("text", text)

    fun createTodo(title: String, items: List<String>): JSONObject =
        JSONObject().put("type", "create_todo_note").put("title", title).put("items", JSONArray(items))

    fun appendTo(noteId: Long, text: String): JSONObject =
        JSONObject().put("type", "append_to_note").put("noteId", noteId).put("text", text)

    fun addItems(noteId: Long, items: List<String>): JSONObject =
        JSONObject().put("type", "add_checklist_items").put("noteId", noteId).put("items", JSONArray(items))

    fun addLabels(noteId: Long, labels: List<String>): JSONObject =
        JSONObject().put("type", "add_labels").put("noteId", noteId).put("labels", JSONArray(labels))

    fun archive(noteId: Long) = JSONObject().put("type", "archive_note").put("noteId", noteId)

    fun trash(noteId: Long) = JSONObject().put("type", "trash_note").put("noteId", noteId)

    fun timeReminder(context: CaptureContext, title: String, match: DateParser.Match, noteId: Long?): JSONObject =
        JSONObject().apply {
            put("type", "set_reminder")
            put("title", title)
            noteId?.let { put("noteId", it) }
            put("dueAtUtc", Recurrence.format(match.due.toInstant()))
            put("timezone", context.now.zone.id)
            match.repeatRule?.let { put("repeatRule", it) }
        }

    fun placeReminder(title: String, place: CaptureContext.Place, trigger: String, noteId: Long?): JSONObject =
        JSONObject().apply {
            put("type", "set_reminder")
            put("title", title)
            noteId?.let { put("noteId", it) }
            put("locationName", place.name)
            put("latitude", place.latitude)
            put("longitude", place.longitude)
            put("radiusMeters", place.radiusMeters)
            put("locationTrigger", trigger)
        }

    fun plan(summary: String, confidence: String, actions: List<JSONObject>, questions: List<String> = emptyList()): JSONObject =
        JSONObject()
            .put("summary", summary)
            .put("confidence", confidence)
            .put("requiresConfirmation", true)
            .put("actions", JSONArray(actions))
            .put("unresolvedQuestions", JSONArray(questions))
}
