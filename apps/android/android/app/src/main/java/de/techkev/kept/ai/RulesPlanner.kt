package de.techkev.kept.ai

import org.json.JSONObject

/**
 * Regelbasierte Planung ohne KI-Modell. Erkennt (Deutsch und Englisch):
 *  - Erinnerungen mit Zeit („morgen um 9 …“) oder Ort („wenn ich beim Bäcker bin …“)
 *  - Ergänzungen bestehender Notizen („füge Milch zur Einkaufsliste hinzu“)
 *  - neue Listen („Einkaufsliste: Milch, Brot und Eier“)
 *  - Archivieren und Löschen („archiviere die Notiz Urlaub“)
 *  - sonst eine neue Textnotiz.
 */
object RulesPlanner {

    private val FILLER = Regex(
        """(?iU)^\s*(?:bitte|please|hey kept|ok kept|kannst du( mir)?|could you|can you|would you|ich möchte|i want to|i'd like to)\b[\s,]*"""
    )
    private val REMIND = Regex("""(?iU)\b(?:erinnere mich|erinner mich|erinnerung|remind me|reminder|set a reminder|create a reminder)\b(?:\s+(?:daran|an|dass|to|about|that)\b)?""")

    private data class PlaceTrigger(val phrase: String, val trigger: String, val range: IntRange)

    fun plan(text: String, context: CaptureContext): JSONObject {
        var rest = text.trim().replace(FILLER, "").trim()
        if (rest.isEmpty()) return PlanBuilder.plan("", "low", emptyList())

        archiveOrTrash(rest, context)?.let { return it }

        val wantsReminder = REMIND.containsMatchIn(rest)
        rest = rest.replace(REMIND, " ").replace(Regex("\\s+"), " ").trim()

        val placeTrigger = placeTrigger(rest)
        if (placeTrigger != null) rest = rest.removeRange(placeTrigger.range).replace(Regex("\\s+"), " ").trim()

        val date = if (placeTrigger == null) DateParser.parse(rest, context.now) else null
        if (date != null) rest = DateParser.strip(rest, date.ranges)
        rest = rest.trim().trim(',', '.', ':', '-').replace(Regex("""(?iU)^(?:an|zu|to|about|that|dass|daran)\s+"""), "").trim()

        val actions = mutableListOf<JSONObject>()
        val questions = mutableListOf<String>()
        var reminderNoteId: Long? = null
        var title = ""

        val target = addToTarget(rest, context)
        if (target != null) {
            val (note, items) = target
            actions += if (note.isChecklist) PlanBuilder.addItems(note.id, items)
            else PlanBuilder.appendTo(note.id, items.joinToString("\n"))
            reminderNoteId = note.id
            title = note.title
        } else {
            val list = listCreation(rest, context)
            title = list?.first ?: PlanBuilder.capitalize(titleOf(rest))
            actions += if (list != null) PlanBuilder.createTodo(list.first, list.second)
            else PlanBuilder.createText(title, bodyOf(rest, title))
        }

        if (placeTrigger != null) {
            val place = PlanBuilder.findPlace(context, placeTrigger.phrase)
            if (place != null) actions += PlanBuilder.placeReminder(title, place, placeTrigger.trigger, reminderNoteId)
            else questions += if (context.german) "Den Ort „${placeTrigger.phrase}“ habe ich nicht gefunden." else "I could not find “${placeTrigger.phrase}”."
        } else if (date != null) {
            actions += PlanBuilder.timeReminder(context, title, date, reminderNoteId)
        } else if (wantsReminder) {
            // Erinnerung ohne Zeit: Das Frontend fragt nach Datum und Uhrzeit.
            actions += JSONObject().put("type", "set_reminder").put("title", title).apply { reminderNoteId?.let { put("noteId", it) } }
        }

        return PlanBuilder.plan(summary(actions, context), if (questions.isEmpty()) "medium" else "low", actions, questions)
    }

    // ---------------------------------------------------------------------

    private fun archiveOrTrash(text: String, context: CaptureContext): JSONObject? {
        val archive = Regex("""(?iU)^(?:archiviere|archive|archivieren)\s+(?:die\s+|the\s+|meine\s+|my\s+)?(?:notiz\s+|note\s+)?(.+)$""").find(text)
        val trash = Regex("""(?iU)^(?:lösche|loesche|entferne|delete|trash|remove)\s+(?:die\s+|the\s+|meine\s+|my\s+)?(?:notiz\s+|note\s+)?(.+)$""").find(text)
        val (match, isArchive) = when {
            archive != null -> archive to true
            trash != null -> trash to false
            else -> return null
        }
        val note = PlanBuilder.findNote(context, match.groupValues[1]) ?: return null
        val action = if (isArchive) PlanBuilder.archive(note.id) else PlanBuilder.trash(note.id)
        return PlanBuilder.plan(summary(listOf(action), context, note.title), "medium", listOf(action))
    }

    /** „wenn ich beim Bäcker bin“, „sobald ich zu Hause ankomme“, „when I get to work“, „when I leave the office“ */
    private fun placeTrigger(text: String): PlaceTrigger? {
        val patterns = listOf(
            Regex("""(?iU)\b(?:wenn|sobald|falls)\s+ich\s+(?:das\s+|den\s+|die\s+)?(.+?)\s+verlasse\b""") to "leave",
            Regex("""(?iU)\b(?:wenn|sobald|falls)\s+ich\s+(?:von\s+|aus\s+(?:dem\s+|der\s+)?)(.+?)\s+(?:weggehe|losgehe|losfahre|wegfahre|gehe|komme)\b""") to "leave",
            Regex("""(?iU)\b(?:wenn|sobald|falls)\s+ich\s+(?:wieder\s+)?(zu\s*hause|zuhause|daheim)\s+(?:bin|ankomme)\b""") to "arrive",
            Regex("""(?iU)\b(?:wenn|sobald|falls)\s+ich\s+(?:im|in der|in den|in|beim|bei der|bei|am|an der|auf der|auf dem|zum|zur|zu)\s+(.+?)\s+(?:bin|ankomme|eintreffe|vorbeikomme)\b""") to "arrive",
            Regex("""(?iU)\b(?:wenn|sobald|falls)\s+ich\s+(?:nach\s+hause|heim)\s+komme\b""") to "arrive",
            Regex("""(?iU)\bwhen\s+i\s+leave\s+(?:the\s+|my\s+)?(.+?)(?=[,.]|$|\s+to\b|\s+that\b)""") to "leave",
            Regex("""(?iU)\bwhen\s+i\s+(?:get|arrive|am|'m|reach)\s+(?:to\s+|at\s+|in\s+)?(?:the\s+|my\s+)?(.+?)(?=[,.]|$|\s+to\b|\s+that\b)""") to "arrive",
        )
        for ((pattern, trigger) in patterns) {
            val match = pattern.find(text) ?: continue
            val phrase = match.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: if (match.value.contains("hause", true) || match.value.contains("heim", true)) "zuhause" else continue
            return PlaceTrigger(phrase.trim(), trigger, match.range)
        }
        return null
    }

    /** „füge Milch und Brot zur Einkaufsliste hinzu“, „add milk to my shopping list“, „Milch auf die Einkaufsliste“ */
    private fun addToTarget(text: String, context: CaptureContext): Pair<CaptureContext.ContextNote, List<String>>? {
        val patterns = listOf(
            Regex("""(?iU)^(?:füge|fuege|pack|setz|schreib|trag)\s+(.+?)\s+(?:zu|zur|zum|auf|in)\s+(?:die\s+|der\s+|den\s+|meine\s+|meiner\s+|meinen\s+)?(.+?)\s*(?:hinzu|dazu|drauf|ein)?$"""),
            Regex("""(?iU)^(.+?)\s+(?:auf|zu|zur|zum|in)\s+(?:die\s+|der\s+|meine\s+|meiner\s+)?(.+?(?:liste|notiz))\s*(?:hinzufügen|setzen|schreiben)?$"""),
            Regex("""(?iU)^(?:add|put|append)\s+(.+?)\s+(?:to|on|onto|in)\s+(?:the\s+|my\s+)?(.+?)$"""),
        )
        for (pattern in patterns) {
            val match = pattern.find(text) ?: continue
            val note = PlanBuilder.findNote(context, match.groupValues[2], preferChecklist = true) ?: continue
            val items = PlanBuilder.splitItems(match.groupValues[1])
            if (items.isNotEmpty()) return note to items
        }
        return null
    }

    /** „Einkaufsliste: Milch, Brot, Eier“, „Packliste Zelt, Schlafsack und Lampe“, „Milch, Brot und Eier kaufen“ */
    private fun listCreation(text: String, context: CaptureContext): Pair<String, List<String>>? {
        Regex("""(?iU)^(.{1,40}?(?:liste|list|checkliste|checklist|todo|to-do|todos))\s*[:\-]?\s+(.+)$""").find(text)?.let { match ->
            val items = PlanBuilder.splitItems(match.groupValues[2])
            if (items.size >= 1) return PlanBuilder.capitalize(match.groupValues[1]) to items
        }
        Regex("""(?iU)^(.+?)\s+(?:kaufen|besorgen|einkaufen)$""").find(text)?.let { match ->
            val items = PlanBuilder.splitItems(match.groupValues[1])
            if (items.size >= 2) return (if (context.german) "Einkaufen" else "Shopping") to items
        }
        Regex("""(?iU)^(?:buy|get|pick up)\s+(.+)$""").find(text)?.let { match ->
            val items = PlanBuilder.splitItems(match.groupValues[1])
            if (items.size >= 2) return (if (context.german) "Einkaufen" else "Shopping") to items
        }
        val items = PlanBuilder.splitItems(text)
        if (text.contains(',') && items.size >= 3 && items.all { it.length <= 40 }) {
            return (if (context.german) "Liste" else "List") to items
        }
        return null
    }

    /** Kurzer Text wird zum Titel, langer Text bekommt den ersten Satz als Titel. */
    private fun titleOf(text: String): String {
        if (text.length <= 60) return text
        val sentence = text.split(Regex("""(?<=[.!?])\s+""")).first()
        return if (sentence.length <= 80) sentence.trimEnd('.', '!') else text.take(57).trimEnd() + "…"
    }

    private fun bodyOf(text: String, title: String): String {
        if (text.length <= 60) return ""
        val rest = text.removePrefix(title).trim().trimStart('.', '!', '?').trim()
        return if (title.endsWith("…")) text else rest
    }

    fun summary(actions: List<JSONObject>, context: CaptureContext, noteTitle: String? = null): String {
        val de = context.german
        return actions.joinToString(de.let { if (it) " · " else " · " }) { action ->
            val title = action.optString("title").ifBlank { noteTitle ?: "" }
            when (action.optString("type")) {
                "create_text_note" -> if (de) "Notiz „$title“ anlegen" else "Create note “$title”"
                "create_todo_note" -> if (de) "Liste „$title“ anlegen" else "Create list “$title”"
                "add_checklist_items" -> if (de) "Einträge zu „$title“ hinzufügen" else "Add items to “$title”"
                "append_to_note" -> if (de) "Text an „$title“ anhängen" else "Append to “$title”"
                "archive_note" -> if (de) "„$title“ archivieren" else "Archive “$title”"
                "trash_note" -> if (de) "„$title“ in den Papierkorb" else "Move “$title” to trash"
                "add_labels" -> if (de) "Labels hinzufügen" else "Add labels"
                "set_reminder" -> when {
                    action.has("locationName") -> if (de) "Erinnern bei ${action.optString("locationName")}" else "Remind at ${action.optString("locationName")}"
                    action.has("dueAtUtc") -> if (de) "Erinnerung stellen" else "Set reminder"
                    else -> if (de) "Erinnerung (Zeit wählen)" else "Reminder (pick a time)"
                }
                else -> action.optString("type")
            }
        }
    }
}
