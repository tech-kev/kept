package de.techkev.kept.wear

import android.content.Context
import de.techkev.kept.reminders.ServerReminderSync
import de.techkev.kept.server.ServerHttp
import de.techkev.kept.widget.WidgetAuth
import de.techkev.kept.workspace.WorkspaceEvents
import de.techkev.kept.workspace.WorkspaceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Wo die Notizen der Uhr herkommen und ihre Aktionen hingehen. */
interface WearBackend {
    sealed interface Result {
        data object Done : Result
        /** Endgültig: ein weiterer Versuch würde nichts ändern. */
        data class Rejected(val reason: String) : Result
        /** Später noch einmal versuchen. */
        data class Retry(val status: PhoneStatus) : Result
    }

    sealed interface Loaded {
        data class Notes(val notes: List<WearNote>) : Loaded
        data class Failed(val status: PhoneStatus) : Loaded
    }

    suspend fun apply(action: WearAction): Result

    /** [previous] = zuletzt veröffentlichte Notizen, spart Abrufe unveränderter Notizen. */
    suspend fun load(previous: List<WearNote>): Loaded

    companion object {
        /** null = niemand angemeldet. */
        fun of(context: Context): WearBackend? {
            val active = WorkspaceStore.get(context).active()
            if (active?.mode == "local") return LocalWearBackend(context.applicationContext, active)
            val session = ServerReminderSync.session(context) ?: return null
            return ServerWearBackend(HttpWearApi(context.applicationContext, session.url, session.token))
        }

        fun noteBody(text: String): String = text.trim()
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;")
            .replace("\r\n", "\n").replace("\n", "<br>")
    }
}

/** HTTP-Zugriff, austauschbar für Tests. */
fun interface WearApi {
    @Throws(IOException::class)
    fun request(method: String, path: String, body: JSONObject?): ServerHttp.Response
}

class HttpWearApi(private val context: Context, private val url: String, private val token: String) : WearApi {
    override fun request(method: String, path: String, body: JSONObject?): ServerHttp.Response {
        val response = ServerHttp.request(
            context, "$url$path", method, body?.toString(), mapOf("Authorization" to "Bearer $token")
        )
        if (response.code == 401) WidgetAuth.clear(context)
        return response
    }
}

/**
 * Server-Modus: Die Aktionen gehen direkt an den Server, nicht über die Warteschlange
 * des Frontends. Eine Notiz von der Uhr ist so sofort überall da, auch wenn die
 * Handy-App tagelang nicht geöffnet wird.
 */
class ServerWearBackend(
    private val api: WearApi,
    private val toText: (String) -> String = de.techkev.kept.widget.WidgetNote::htmlToText
) : WearBackend {

    override suspend fun apply(action: WearAction): WearBackend.Result = try {
        when (action) {
            is WearAction.CreateNote -> create(action)
            is WearAction.SetChecked -> outcome(
                api.request(
                    "PATCH", "/api/notes/${action.noteId}/checklist-items/${action.itemId}",
                    JSONObject().put("done", action.done)
                )
            )
        }
    } catch (_: IOException) {
        WearBackend.Result.Retry(PhoneStatus.OFFLINE)
    }

    /**
     * Über /api/sync/mutations statt POST /api/notes: Dort ist die syncId der Schlüssel.
     * Ging nur die Antwort verloren, trifft der zweite Versuch dieselbe Notiz.
     */
    private fun create(action: WearAction.CreateNote): WearBackend.Result {
        val payload = JSONObject()
            .put("noteTitle", "").put("noteBody", WearBackend.noteBody(action.text))
            .put("isCbox", false).put("pinned", false).put("archived", false).put("trashed", false)
            .put("bgColor", defaultColor())
        val mutation = JSONObject()
            .put("type", "note.upsert").put("syncId", action.syncId).put("payload", payload)
            .put("lww", JSONObject().put("physicalMs", action.createdAtMs).put("logical", 0)
                .put("deviceId", DEVICE_ID).put("operationId", action.id))
        val response = api.request(
            "POST", "/api/sync/mutations",
            JSONObject().put("protocolVersion", 2).put("responseMode", "ack").put("mutations", JSONArray().put(mutation))
        )
        if (!response.ok) return outcome(response)
        val result = runCatching { JSONObject(response.body).getJSONArray("results").getJSONObject(0) }.getOrNull()
            ?: return WearBackend.Result.Retry(PhoneStatus.OFFLINE)
        if (result.optBoolean("ok")) return WearBackend.Result.Done
        return outcome(result.optInt("status", 400), result.optString("error"))
    }

    /** Eigene Standardfarbe des Kontos, wie bei neuen Notizen im Web. */
    private fun defaultColor(): String {
        val response = api.request("GET", "/api/users/me/preferences", null)
        if (!response.ok) return ""
        return runCatching { JSONObject(response.body).optString("defaultNoteColor") }.getOrDefault("")
    }

    private fun outcome(response: ServerHttp.Response): WearBackend.Result =
        if (response.ok) WearBackend.Result.Done
        else outcome(response.code, runCatching { JSONObject(response.body).optString("error") }.getOrDefault(""))

    private fun outcome(code: Int, error: String): WearBackend.Result = when {
        code == 401 -> WearBackend.Result.Retry(PhoneStatus.SIGNED_OUT)
        // Zeitüberschreitung, Ratenbegrenzung, Server oder Proxy gestört.
        code == 408 || code == 429 || code >= 500 -> WearBackend.Result.Retry(PhoneStatus.OFFLINE)
        // Weiterleitung: Ein Gateway verlangt eine Anmeldung, der Server hat nichts gesehen.
        code < 400 -> WearBackend.Result.Retry(PhoneStatus.OFFLINE)
        else -> WearBackend.Result.Rejected(error.ifBlank { "HTTP $code" })
    }

    override suspend fun load(previous: List<WearNote>): WearBackend.Loaded = try {
        loadNotes(previous.associateBy { it.id })
    } catch (_: IOException) {
        WearBackend.Loaded.Failed(PhoneStatus.OFFLINE)
    }

    private suspend fun loadNotes(previous: Map<Long, WearNote>): WearBackend.Loaded {
        val cards = mutableListOf<JSONObject>()
        var cursor: String? = null
        // Archivierte und gelöschte Notizen stehen in derselben Liste, daher seitenweise auffüllen.
        for (page in 0 until MAX_PAGES) {
            val query = cursor?.let { "&cursor=" + java.net.URLEncoder.encode(it, "UTF-8") }.orEmpty()
            val response = api.request("GET", "/api/notes?view=card&limit=$PAGE_SIZE$query", null)
            if (!response.ok) {
                return WearBackend.Loaded.Failed(if (response.code == 401) PhoneStatus.SIGNED_OUT else PhoneStatus.OFFLINE)
            }
            val json = runCatching { JSONObject(response.body) }.getOrNull()
                ?: return WearBackend.Loaded.Failed(PhoneStatus.OFFLINE)
            val notes = json.optJSONArray("notes") ?: return WearBackend.Loaded.Failed(PhoneStatus.OFFLINE)
            for (i in 0 until notes.length()) notes.optJSONObject(i)?.takeIf(WearNotes::isVisible)?.let(cards::add)
            cursor = if (json.isNull("nextCursor")) null else json.optString("nextCursor").ifBlank { null }
            if (cursor == null || cards.size >= WearNotes.MAX_NOTES) break
        }
        return WearBackend.Loaded.Notes(coroutineScope {
            val parallel = Dispatchers.IO.limitedParallelism(PARALLEL)
            cards.take(WearNotes.MAX_NOTES).mapIndexed { index, card ->
                async(parallel) { complete(card, previous[card.optLong("id")], fetch = index < MAX_DETAILS) }
            }.awaitAll().filterNotNull()
        })
    }

    /** Ergänzt in der Kartenansicht gekürzte Notizen um den vollen Inhalt. */
    private fun complete(card: JSONObject, known: WearNote?, fetch: Boolean): WearNote? {
        if (!WearNotes.isCut(card, toText)) return WearNotes.from(card, toText = toText)
        val short = WearNotes.from(card, cut = true, toText = toText) ?: return null
        if (known != null && known.updatedAt == short.updatedAt && !known.locked && known.items.size >= short.items.size &&
            known.text.length >= short.text.length && (!known.truncated || !fetch)
        ) {
            // Inhalt unverändert, Anheften und Farbe gelten pro Nutzer und stehen in der Karte.
            return known.copy(pinned = short.pinned, color = short.color, readOnly = short.readOnly)
        }
        if (!fetch) return short
        val response = api.request("GET", "/api/notes/${short.id}", null)
        val full = if (response.ok) runCatching { JSONObject(response.body) }.getOrNull() else null
        return full?.let { WearNotes.from(it, toText = toText) }
            ?.copy(pinned = short.pinned, color = short.color, readOnly = short.readOnly) ?: short
    }

    companion object {
        private const val DEVICE_ID = "kept-wear"
        private const val PAGE_SIZE = 200
        private const val MAX_PAGES = 5
        private const val MAX_DETAILS = 80
        private const val PARALLEL = 4
    }
}

/** Nur-Gerät-Modus: Momentaufnahme des Frontends lesen, Aktionen in dessen Warteschlange legen. */
class LocalWearBackend(private val context: Context, private val active: WorkspaceStore.Active) : WearBackend {
    private val store get() = WorkspaceStore.get(context)

    override suspend fun apply(action: WearAction): WearBackend.Result {
        when (action) {
            is WearAction.CreateNote -> store.enqueue(
                active.id, active.generation, "note.upsert", action.syncId,
                JSONObject().put("noteTitle", "").put("noteBody", WearBackend.noteBody(action.text))
                    .put("isCbox", false).put("pinned", false).put("archived", false).put("trashed", false),
                actionId = "wear-${action.id}"
            )
            is WearAction.SetChecked -> {
                if (action.syncId.isBlank()) return WearBackend.Result.Rejected("note without syncId")
                store.enqueue(
                    active.id, active.generation, "checklist.set", action.syncId,
                    JSONObject().put("checkboxId", action.itemId).put("done", action.done),
                    baseRevision = store.snapshotRevision(active.id, active.generation),
                    actionId = "wear-${action.id}"
                )
            }
        }
        WorkspaceEvents.actionsQueued(context)
        return WearBackend.Result.Done
    }

    override suspend fun load(previous: List<WearNote>): WearBackend.Loaded {
        val snapshot = store.currentSnapshot(active.id, active.generation) ?: JSONArray()
        return WearBackend.Loaded.Notes(
            (0 until snapshot.length()).mapNotNull { snapshot.optJSONObject(it) }
                .filter(WearNotes::isVisible).mapNotNull { WearNotes.from(it) }.take(WearNotes.MAX_NOTES)
        )
    }
}
