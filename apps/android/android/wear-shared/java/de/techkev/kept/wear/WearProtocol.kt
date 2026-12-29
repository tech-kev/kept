package de.techkev.kept.wear

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Sprache zwischen Handy-App und Uhr-App. Diese Datei wird in beide Module
 * eingebunden (sourceSets in app/build.gradle und wear/build.gradle).
 *
 * Übertragen wird über die Wear Data Layer von Google Play Services. Sie verbindet
 * Apps mit gleicher Paket-ID und gleicher Signatur auf gekoppelten Geräten von
 * selbst und stellt DataItems auch später zu, wenn gerade keine Verbindung besteht.
 * Jede Seite schreibt nur ihre eigenen DataItems:
 *
 *  - Uhr → Handy: [PATH_OUTBOX]/<id>, eine [WearAction] pro Eintrag. Er bleibt
 *    liegen, bis das Handy die id in [WearState] als erledigt oder abgelehnt meldet.
 *  - Uhr → Handy: Nachricht [PATH_REFRESH], „bitte jetzt vom Server holen“.
 *  - Handy → Uhr: [PATH_STATE] mit [WearState] und den Notizen als Asset (gzip-JSON),
 *    beides zusammen, damit Quittung und Notizstand immer zueinander passen.
 *  - Updates der Uhr-App: Die Handy-App bringt sie mit und nennt ihre Version in
 *    [WearState]. Auf die Nachricht [PATH_UPDATE] legt das Handy die APK als DataItem
 *    [PATH_UPDATE] bereit und nimmt sie wieder weg, sobald die Uhr aktuell ist.
 */
object WearProtocol {
    const val VERSION = 1

    /** Werte aus res/values/wear.xml, an denen sich die beiden Apps erkennen. */
    const val CAPABILITY_PHONE = "kept_phone"
    const val CAPABILITY_WATCH = "kept_watch"

    const val PATH_STATE = "/kept/state"
    const val PATH_OUTBOX = "/kept/outbox"
    /** Inhalt der Nachricht: Version der Uhr-App. */
    const val PATH_REFRESH = "/kept/refresh"
    const val PATH_UPDATE = "/kept/update"

    const val KEY_JSON = "json"
    const val KEY_NOTES = "notes"
    const val KEY_VERSION = "version"
    const val KEY_APK = "apk"

    /** Längster Text einer Notiz auf der Uhr; der Rest steht auf dem Handy. */
    const val MAX_TEXT = 8_000
    const val MAX_ITEMS = 300

    fun outboxPath(id: String) = "$PATH_OUTBOX/$id"

    fun encodeNotes(notes: List<WearNote>): ByteArray {
        val json = JSONArray().apply { notes.forEach { put(it.toJson()) } }.toString()
        return ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(json.toByteArray()) }
        }.toByteArray()
    }

    fun decodeNotes(bytes: ByteArray): List<WearNote> {
        val json = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }.toString(Charsets.UTF_8)
        val array = JSONArray(json)
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(WearNote::fromJson) }
    }
}

/** Notiz in der Form, die die Uhr anzeigt: reiner Text, keine Bilder. */
data class WearNote(
    val id: Long,
    val syncId: String,
    val title: String,
    val text: String,
    val items: List<Item>,
    val pinned: Boolean,
    val locked: Boolean,
    /** Nur lesen (geteilte Notiz): Häkchen sind gesperrt. */
    val readOnly: Boolean,
    /** Hintergrund als #rrggbb, null = Standard. */
    val color: String?,
    val hasImages: Boolean,
    /** Es gibt mehr Inhalt, als die Uhr bekommen hat. */
    val truncated: Boolean,
    val updatedAt: String
) {
    data class Item(val id: Long, val text: String, val done: Boolean, val indent: Int)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("syncId", syncId).put("title", title).put("text", text)
        .put("items", JSONArray().apply {
            items.forEach { put(JSONObject().put("id", it.id).put("text", it.text).put("done", it.done).put("indent", it.indent)) }
        })
        .put("pinned", pinned).put("locked", locked).put("readOnly", readOnly)
        .put("color", color ?: "").put("hasImages", hasImages).put("truncated", truncated).put("updatedAt", updatedAt)

    companion object {
        fun fromJson(json: JSONObject): WearNote? {
            val id = json.optLong("id").takeIf { it > 0 } ?: return null
            val items = json.optJSONArray("items") ?: JSONArray()
            return WearNote(
                id = id,
                syncId = json.optString("syncId"),
                title = json.optString("title"),
                text = json.optString("text"),
                items = (0 until items.length()).mapNotNull { index ->
                    items.optJSONObject(index)?.let { Item(it.optLong("id"), it.optString("text"), it.optBoolean("done"), it.optInt("indent")) }
                },
                pinned = json.optBoolean("pinned"),
                locked = json.optBoolean("locked"),
                readOnly = json.optBoolean("readOnly"),
                color = json.optString("color").ifBlank { null },
                hasImages = json.optBoolean("hasImages"),
                truncated = json.optBoolean("truncated"),
                updatedAt = json.optString("updatedAt")
            )
        }
    }
}

/** Zustand der Handy-App aus Sicht der Uhr. */
enum class PhoneStatus {
    OK,
    /** Handy erreicht den Kept-Server gerade nicht. */
    OFFLINE,
    /** In der Handy-App ist niemand angemeldet. */
    SIGNED_OUT;

    companion object {
        fun parse(value: String): PhoneStatus = entries.firstOrNull { it.name == value } ?: OK
    }
}

data class WearState(
    val status: PhoneStatus,
    val publishedAtMs: Long,
    /** Zuletzt erledigte Aktionen der Uhr (ids). */
    val done: List<String>,
    /** Endgültig abgelehnte Aktionen: id → Grund (nur fürs Protokoll). */
    val rejected: Map<String, String>,
    /** Version der Uhr-App, die das Handy mitbringt; 0 = keine. */
    val watchAppVersion: Long = 0
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", WearProtocol.VERSION).put("status", status.name).put("publishedAt", publishedAtMs)
        .put("done", JSONArray(done)).put("watchAppVersion", watchAppVersion)
        .put("rejected", JSONObject().apply { rejected.forEach { (id, reason) -> put(id, reason) } })

    companion object {
        fun fromJson(json: JSONObject): WearState {
            val done = json.optJSONArray("done") ?: JSONArray()
            val rejected = json.optJSONObject("rejected") ?: JSONObject()
            return WearState(
                status = PhoneStatus.parse(json.optString("status")),
                publishedAtMs = json.optLong("publishedAt"),
                done = (0 until done.length()).map { done.optString(it) },
                rejected = rejected.keys().asSequence().associateWith { rejected.optString(it) },
                watchAppVersion = json.optLong("watchAppVersion")
            )
        }
    }
}

/** Was auf der Uhr passiert ist und das Handy ausführen soll. */
sealed interface WearAction {
    val id: String
    val createdAtMs: Long

    fun toJson(): JSONObject

    data class CreateNote(override val id: String, override val createdAtMs: Long, val text: String) : WearAction {
        /** Fest an die Aktion gebunden: Ein zweiter Versuch legt keine zweite Notiz an. */
        val syncId: String get() = "note-$id"

        override fun toJson(): JSONObject = base(KIND_CREATE).put("text", text)
    }

    data class SetChecked(
        override val id: String,
        override val createdAtMs: Long,
        val noteId: Long,
        val syncId: String,
        val itemId: Long,
        val done: Boolean
    ) : WearAction {
        override fun toJson(): JSONObject =
            base(KIND_CHECK).put("noteId", noteId).put("syncId", syncId).put("itemId", itemId).put("done", done)
    }

    companion object {
        private const val KIND_CREATE = "note.create"
        private const val KIND_CHECK = "checklist.set"

        private fun WearAction.base(kind: String) =
            JSONObject().put("version", WearProtocol.VERSION).put("id", id).put("kind", kind).put("createdAt", createdAtMs)

        /** null = unbekannte Art (Uhr-App ist neuer als die Handy-App) oder kaputt. */
        fun fromJson(json: JSONObject): WearAction? {
            val id = json.optString("id").ifBlank { return null }
            val createdAt = json.optLong("createdAt")
            return when (json.optString("kind")) {
                KIND_CREATE -> json.optString("text").takeIf { it.isNotBlank() }?.let { CreateNote(id, createdAt, it) }
                KIND_CHECK -> SetChecked(
                    id, createdAt, json.optLong("noteId"), json.optString("syncId"), json.optLong("itemId"), json.optBoolean("done")
                ).takeIf { it.noteId > 0 }
                else -> null
            }
        }
    }
}
