package de.techkev.kept.watch.data

import de.techkev.kept.wear.PhoneStatus
import de.techkev.kept.wear.WearAction
import de.techkev.kept.wear.WearNote
import de.techkev.kept.wear.WearState
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Eine Aktion der Uhr, bis das Handy sie quittiert und den neuen Notizstand geschickt hat. */
data class Pending(val action: WearAction, val state: State) {
    enum class State {
        /** Das Handy hat die Aktion noch nicht ausgeführt. */
        WAITING,
        /** Ausgeführt, aber der neue Notizstand fehlt noch. */
        DELIVERED,
        /** Vom Server abgelehnt; bleibt sichtbar, damit kein Text verloren geht. */
        FAILED
    }
}

/** Alles, was die Uhr weiß. Unveränderlich, jede Änderung ergibt einen neuen Stand. */
data class WatchData(
    val notes: List<WearNote> = emptyList(),
    val status: PhoneStatus = PhoneStatus.OK,
    /** Zeitstempel des letzten Stands vom Handy, 0 = noch nie etwas bekommen. */
    val publishedAtMs: Long = 0,
    val pending: List<Pending> = emptyList(),
    /** Version der Uhr-App, die das Handy anbietet; 0 = keine. */
    val offeredVersion: Long = 0
) {
    /** Notizen samt Häkchen, die das Handy noch nicht bestätigt hat. */
    val shownNotes: List<WearNote> by lazy {
        val ticks = pending.mapNotNull { it.action as? WearAction.SetChecked }.groupBy { it.noteId }
        if (ticks.isEmpty()) notes else notes.map { note ->
            val latest = ticks[note.id]?.associate { it.itemId to it.done } ?: return@map note
            note.copy(items = note.items.map { item -> latest[item.id]?.let { item.copy(done = it) } ?: item })
        }
    }

    /** Neue Notizen, die in [notes] noch fehlen, neueste zuerst. */
    val drafts: List<Pending> by lazy {
        val known = notes.mapTo(HashSet()) { it.syncId }
        pending.filter { it.action is WearAction.CreateNote && it.action.syncId !in known }
            .sortedByDescending { it.action.createdAtMs }
    }

    /** Nimmt einen Stand vom Handy an. [received] = null, wenn die Notizen nicht lesbar waren. */
    fun receive(state: WearState, received: List<WearNote>?): WatchData {
        // Ohne frische Notizen behalten wir Quittiertes noch, sonst verschwände eine neue Notiz kurz.
        val complete = received != null && state.status == PhoneStatus.OK
        val done = state.done.toSet()
        return copy(
            notes = received ?: notes,
            status = state.status,
            offeredVersion = state.watchAppVersion,
            publishedAtMs = if (received != null) state.publishedAtMs else publishedAtMs,
            pending = pending.mapNotNull { entry ->
                when (entry.action.id) {
                    in done -> if (complete) null else entry.copy(state = Pending.State.DELIVERED)
                    in state.rejected -> if (entry.action is WearAction.CreateNote) entry.copy(state = Pending.State.FAILED) else null
                    else -> entry
                }
            }
        )
    }

    fun toJson(): JSONObject = JSONObject()
        .put("status", status.name).put("publishedAt", publishedAtMs).put("offeredVersion", offeredVersion)
        .put("notes", JSONArray().apply { notes.forEach { put(it.toJson()) } })
        .put("pending", JSONArray().apply {
            pending.forEach { put(JSONObject().put("action", it.action.toJson()).put("state", it.state.name)) }
        })

    companion object {
        fun fromJson(json: JSONObject): WatchData {
            val notes = json.optJSONArray("notes") ?: JSONArray()
            val pending = json.optJSONArray("pending") ?: JSONArray()
            return WatchData(
                notes = (0 until notes.length()).mapNotNull { notes.optJSONObject(it)?.let(WearNote::fromJson) },
                status = PhoneStatus.parse(json.optString("status")),
                publishedAtMs = json.optLong("publishedAt"),
                offeredVersion = json.optLong("offeredVersion"),
                pending = (0 until pending.length()).mapNotNull { index ->
                    val entry = pending.optJSONObject(index) ?: return@mapNotNull null
                    val action = entry.optJSONObject("action")?.let(WearAction::fromJson) ?: return@mapNotNull null
                    Pending(action, Pending.State.entries.firstOrNull { it.name == entry.optString("state") } ?: Pending.State.WAITING)
                }
            )
        }
    }
}

/** Legt [WatchData] atomar auf der Uhr ab. */
class WatchStore(private val file: File) {
    fun read(): WatchData =
        runCatching { WatchData.fromJson(JSONObject(file.readText())) }.getOrDefault(WatchData())

    fun write(data: WatchData) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.outputStream().use { out ->
            out.write(data.toJson().toString().toByteArray())
            out.fd.sync()
        }
        check(temp.renameTo(file)) { "Could not write ${file.name}" }
    }
}
