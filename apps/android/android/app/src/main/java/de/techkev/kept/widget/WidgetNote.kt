package de.techkev.kept.widget

import android.graphics.Color
import androidx.core.text.HtmlCompat
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Notiz in der Form, die Widgets brauchen; gelesen aus Momentaufnahme oder Server-API. */
data class WidgetNote(
    val id: Long,
    val syncId: String?,
    val title: String,
    val preview: String,
    val isChecklist: Boolean,
    val checklist: List<ChecklistItem>,
    val pinned: Boolean,
    val archived: Boolean,
    val trashed: Boolean,
    val locked: Boolean,
    val labels: List<String>,
    val binder: String?,
    val color: String?,
    val pattern: String?,
    val updatedAtMs: Long,
    val thumbnailDataUrl: String?
) {
    data class ChecklistItem(val id: Long, val text: String, val done: Boolean, val indent: Int)

    val isEmpty: Boolean get() = title.isBlank() && preview.isBlank() && checklist.isEmpty()

    companion object {
        fun fromJson(json: JSONObject): WidgetNote? {
            val id = json.optLong("id", -1).takeIf { it > 0 } ?: return null
            val locked = json.optBoolean("locked")
            val checkBoxes = json.optJSONArray("checkBoxes") ?: JSONArray()
            val checklist = if (locked) emptyList() else (0 until checkBoxes.length()).mapNotNull { index ->
                val item = checkBoxes.optJSONObject(index) ?: return@mapNotNull null
                ChecklistItem(
                    id = item.optLong("id"),
                    text = htmlToText(item.optString("data")).replace('\n', ' ').trim(),
                    done = item.optBoolean("done"),
                    indent = item.optInt("indentLevel").coerceIn(0, 4)
                )
            }
            val preview = if (locked) "" else json.optString("previewText").ifBlank { htmlToText(json.optString("noteBody")) }
            return WidgetNote(
                id = id,
                syncId = json.optString("syncId").ifBlank { null },
                title = if (locked) "" else htmlToText(json.optString("noteTitle")).replace('\n', ' ').trim(),
                preview = preview.trim(),
                isChecklist = json.optBoolean("isCbox") || checklist.isNotEmpty(),
                checklist = checklist,
                pinned = json.optBoolean("pinned"),
                archived = json.optBoolean("archived"),
                trashed = json.optBoolean("trashed"),
                locked = locked,
                labels = labels(json.optJSONArray("labels")),
                binder = json.optString("binder").ifBlank { null },
                color = json.optString("bgColor").ifBlank { null },
                pattern = json.optString("pattern").ifBlank { null },
                updatedAtMs = parseTime(json.optString("updatedAt")),
                thumbnailDataUrl = json.optString("thumbnailDataUrl").takeIf { it.startsWith("data:image/") }
            )
        }

        fun listFromJson(array: JSONArray): List<WidgetNote> =
            (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(::fromJson) }

        private fun labels(array: JSONArray?): List<String> {
            if (array == null) return emptyList()
            return (0 until array.length()).mapNotNull { index ->
                when (val value = array.opt(index)) {
                    is JSONObject -> value.optString("name").ifBlank { null }
                    is String -> value.ifBlank { null }
                    else -> null
                }
            }
        }

        private fun parseTime(value: String): Long =
            runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
                ?: runCatching { java.time.OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrDefault(0L)

        fun htmlToText(html: String?): String {
            if (html.isNullOrBlank()) return ""
            val withBreaks = html.replace(Regex("(?i)</(p|div|li|h[1-6])>"), "$0<br>")
            return HtmlCompat.fromHtml(withBreaks, HtmlCompat.FROM_HTML_MODE_COMPACT).toString()
                .replace('￼', ' ')
                .replace(Regex("\n{3,}"), "\n\n")
                .trim()
        }
    }
}

/**
 * Farben einer Notiz, Regeln wie src/app/utils/note-appearance.ts:
 * Hintergrund aus bgColor (sonst Theme-Standard), dunkle Hintergründe mit heller Schrift.
 */
data class NoteColors(val background: Int, val text: Int, val secondaryText: Int, val patternInk: Int, val isDark: Boolean) {
    companion object {
        private const val LIGHT_DEFAULT = "#ffffff"
        private const val DARK_DEFAULT = "#202124"

        fun of(color: String?, darkTheme: Boolean): NoteColors {
            val hex = normalize(color) ?: if (darkTheme) DARK_DEFAULT else LIGHT_DEFAULT
            val background = Color.parseColor(hex)
            val dark = isDark(background)
            val text = if (dark) Color.parseColor("#e8eaed") else Color.parseColor("#202124")
            val secondary = if (dark) Color.parseColor("#bdc1c6") else Color.parseColor("#5f6368")
            val ink = mix(background, if (dark) Color.WHITE else Color.BLACK, if (dark) 0.16f else 0.11f)
            return NoteColors(background, text, secondary, ink, dark)
        }

        fun normalize(value: String?): String? {
            val raw = value?.trim()?.lowercase() ?: return null
            if (Regex("^#[a-f0-9]{6}$").matches(raw)) return raw
            if (Regex("^#[a-f0-9]{3}$").matches(raw)) return "#" + raw.drop(1).map { "$it$it" }.joinToString("")
            val rgb = Regex("""^rgba?\(\s*(\d+)\s*[, ]\s*(\d+)\s*[, ]\s*(\d+)(?:\s*[,/]\s*([\d.]+))?\s*\)$""").matchEntire(raw)
                ?: return null
            if (rgb.groupValues[4].isNotEmpty() && rgb.groupValues[4].toDouble() == 0.0) return null
            return "#" + (1..3).joinToString("") { rgb.groupValues[it].toInt().coerceAtMost(255).toString(16).padStart(2, '0') }
        }

        fun isDark(color: Int): Boolean =
            0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color) < 128

        private fun mix(from: Int, to: Int, amount: Float): Int = Color.rgb(
            (Color.red(from) + (Color.red(to) - Color.red(from)) * amount).toInt(),
            (Color.green(from) + (Color.green(to) - Color.green(from)) * amount).toInt(),
            (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * amount).toInt()
        )
    }
}
