package de.techkev.kept.wear

import de.techkev.kept.widget.NoteColors
import de.techkev.kept.widget.WidgetNote
import org.json.JSONArray
import org.json.JSONObject

/** Wandelt Notizen aus der Server-API oder der Momentaufnahme in [WearNote] um. */
object WearNotes {
    /** So viele Notizen bekommt die Uhr höchstens. */
    const val MAX_NOTES = 200
    /** Die Kartenansicht des Servers liefert höchstens so viele Checklisten-Einträge … */
    const val CARD_ITEMS = 8
    /** … und kürzt sehr lange Texte auf diese Vorschau. */
    const val CARD_PREVIEW = 280

    fun isVisible(json: JSONObject): Boolean = !json.optBoolean("archived") && !json.optBoolean("trashed")

    /** true, wenn die Kartenansicht nur einen Teil der Notiz enthält. */
    fun isCut(card: JSONObject, toText: (String) -> String = WidgetNote::htmlToText): Boolean {
        if (card.optBoolean("locked")) return false
        if ((card.optJSONArray("checkBoxes")?.length() ?: 0) >= CARD_ITEMS) return true
        return card.text("previewText").length >= CARD_PREVIEW && toText(card.text("noteBody")).length <= CARD_PREVIEW
    }

    fun from(json: JSONObject, cut: Boolean = false, toText: (String) -> String = WidgetNote::htmlToText): WearNote? {
        val id = json.optLong("id").takeIf { it > 0 } ?: return null
        val locked = json.optBoolean("locked")
        val body = json.text("noteBody")
        val text = if (locked) "" else toText(body)
        val boxes = if (locked) JSONArray() else json.optJSONArray("checkBoxes") ?: JSONArray()
        val items = (0 until minOf(boxes.length(), WearProtocol.MAX_ITEMS)).mapNotNull { index ->
            val box = boxes.optJSONObject(index) ?: return@mapNotNull null
            WearNote.Item(
                box.optLong("id"), toText(box.text("data")).replace('\n', ' ').trim(),
                box.optBoolean("done"), box.optInt("indentLevel").coerceIn(0, 4)
            )
        }
        return WearNote(
            id = id,
            syncId = json.text("syncId"),
            title = if (locked) "" else toText(json.text("noteTitle")).replace('\n', ' ').trim(),
            text = text.take(WearProtocol.MAX_TEXT),
            items = items,
            pinned = json.optBoolean("pinned"),
            locked = locked,
            readOnly = json.optBoolean("viewOnly"),
            color = NoteColors.normalize(json.text("bgColor")),
            hasImages = !locked && ((json.optJSONArray("images")?.length() ?: 0) > 0 || body.contains("<img", ignoreCase = true)),
            truncated = cut || text.length > WearProtocol.MAX_TEXT || boxes.length() > WearProtocol.MAX_ITEMS,
            updatedAt = json.text("updatedAt")
        )
    }

    /** optString liefert für JSON-null den Text „null“. */
    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)
}
