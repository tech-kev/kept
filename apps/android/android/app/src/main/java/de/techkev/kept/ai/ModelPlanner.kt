package de.techkev.kept.ai

import org.json.JSONArray
import org.json.JSONObject

/**
 * Planung mit einem Sprachmodell. Das Modell erkennt nur die Absicht und gibt
 * Textstellen zurück (Zeitangabe, Ort, Zielnotiz). Datum, Ort und Notiz löst
 * danach derselbe Code wie im Regel-Planer auf; Modelle rechnen mit Daten unzuverlässig.
 */
object ModelPlanner {

    private val TYPES = setOf(
        "create_text_note", "create_todo_note", "append_to_note", "add_checklist_items",
        "set_reminder", "archive_note", "trash_note", "add_labels"
    )

    fun prompt(text: String, context: CaptureContext): String {
        val notes = context.notes.take(40).joinToString("\n") { note ->
            "- \"${note.title.ifBlank { note.preview.take(40) }.replace("\"", "'")}\"" + if (note.isChecklist) " (checklist)" else ""
        }.ifBlank { "(none)" }
        val labels = context.labels.take(30).joinToString(", ").ifBlank { "(none)" }
        val places = context.places.joinToString(", ") { it.name }.ifBlank { "(none)" }
        return """
You convert a spoken request for the notes app Kept into actions. Reply with one JSON object and nothing else.

Format:
{"actions":[{"type":"...","title":"...","text":"...","items":["..."],"note":"...","when":"...","place":"...","trigger":"arrive","labels":["..."]}]}

Action types:
- create_text_note: new note with title and optional text
- create_todo_note: new checklist with title and items
- add_checklist_items: add items to an existing checklist ("note" = its title)
- append_to_note: add text to an existing note ("note" = its title)
- set_reminder: reminder. "when" = the time words copied exactly from the request, or "place" = the place copied from the request with "trigger" arrive or leave. Use "note" for an existing note; otherwise put a create action before it.
- archive_note, trash_note: "note" = title of an existing note
- add_labels: "note" and "labels"

Rules:
- Use only existing note titles from the list for "note".
- Keep the language of the request for titles and items. Titles are short.
- Never invent dates; copy time words like "tomorrow at 9" or "morgen um 9" into "when".

Existing notes:
$notes
Labels: $labels
Saved places: $places

Request: "${text.replace("\"", "'")}"
""".trimIndent()
    }

    /** Wandelt die Modellantwort in einen Aktionsplan; null, wenn sie unbrauchbar ist. */
    fun parse(response: String, text: String, context: CaptureContext): JSONObject? {
        val json = extractJson(response) ?: return null
        val raw = json.optJSONArray("actions") ?: return null
        val actions = mutableListOf<JSONObject>()
        val questions = mutableListOf<String>()
        var createdTitle: String? = null

        for (i in 0 until raw.length()) {
            val item = raw.optJSONObject(i) ?: continue
            val type = item.optString("type").trim()
            if (type !in TYPES) continue
            val title = item.optString("title").trim()
            val body = item.optString("text").trim()
            val items = strings(item.optJSONArray("items")).ifEmpty { if (type.contains("checklist") || type == "create_todo_note") PlanBuilder.splitItems(body) else emptyList() }
            val note = item.optString("note").trim().takeIf { it.isNotEmpty() }?.let { PlanBuilder.findNote(context, it, type == "add_checklist_items") }

            when (type) {
                "create_text_note" -> if (title.isNotEmpty() || body.isNotEmpty()) {
                    actions += PlanBuilder.createText(title.ifEmpty { body.take(60) }, if (title.isEmpty()) "" else body)
                    createdTitle = title.ifEmpty { body.take(60) }
                }
                "create_todo_note" -> if (items.isNotEmpty()) {
                    actions += PlanBuilder.createTodo(title.ifEmpty { if (context.german) "Liste" else "List" }, items)
                    createdTitle = title
                }
                "add_checklist_items" -> when {
                    note != null && items.isNotEmpty() -> actions += if (note.isChecklist) PlanBuilder.addItems(note.id, items) else PlanBuilder.appendTo(note.id, items.joinToString("\n"))
                    items.isNotEmpty() -> { actions += PlanBuilder.createTodo(title.ifEmpty { item.optString("note") }, items); createdTitle = title }
                }
                "append_to_note" -> when {
                    note != null && body.isNotEmpty() -> actions += PlanBuilder.appendTo(note.id, body)
                    body.isNotEmpty() -> { actions += PlanBuilder.createText(title.ifEmpty { body.take(60) }, body); createdTitle = title }
                }
                "archive_note" -> note?.let { actions += PlanBuilder.archive(it.id) }
                "trash_note" -> note?.let { actions += PlanBuilder.trash(it.id) }
                "add_labels" -> note?.let { target ->
                    val labels = strings(item.optJSONArray("labels"))
                    if (labels.isNotEmpty()) actions += PlanBuilder.addLabels(target.id, labels)
                }
                "set_reminder" -> {
                    val reminderTitle = title.ifEmpty { createdTitle ?: note?.title ?: "" }
                    if (note == null && createdTitle == null) {
                        // Erinnerung braucht eine Notiz: vorher eine anlegen.
                        val newTitle = reminderTitle.ifEmpty { body.ifEmpty { text }.take(60) }
                        actions += PlanBuilder.createText(PlanBuilder.capitalize(newTitle))
                        createdTitle = newTitle
                    }
                    val place = item.optString("place").trim()
                    val whenText = item.optString("when").trim()
                    if (place.isNotEmpty()) {
                        val resolved = PlanBuilder.findPlace(context, place)
                        if (resolved != null) {
                            val trigger = if (item.optString("trigger") == "leave") "leave" else "arrive"
                            actions += PlanBuilder.placeReminder(reminderTitle, resolved, trigger, note?.id)
                        } else {
                            questions += if (context.german) "Den Ort „$place“ habe ich nicht gefunden." else "I could not find “$place”."
                        }
                    } else {
                        val match = DateParser.parse(whenText.ifEmpty { text }, context.now) ?: DateParser.parse(text, context.now)
                        actions += if (match != null) PlanBuilder.timeReminder(context, reminderTitle, match, note?.id)
                        else JSONObject().put("type", "set_reminder").put("title", reminderTitle).apply { note?.let { put("noteId", it.id) } }
                    }
                }
            }
        }
        if (actions.isEmpty()) return null
        return PlanBuilder.plan(RulesPlanner.summary(actions, context), if (questions.isEmpty()) "high" else "medium", actions, questions)
    }

    private fun extractJson(response: String): JSONObject? {
        val cleaned = response.replace("```json", "").replace("```", "").trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { JSONObject(cleaned.substring(start, end + 1)) }.getOrNull()
    }

    private fun strings(array: JSONArray?): List<String> = if (array == null) emptyList()
    else (0 until array.length()).mapNotNull { array.optString(it).trim().takeIf { value -> value.isNotEmpty() } }
}
