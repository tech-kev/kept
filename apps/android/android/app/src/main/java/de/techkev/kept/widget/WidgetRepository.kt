package de.techkev.kept.widget

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import de.techkev.kept.security.SecretBox
import de.techkev.kept.server.ServerHttp
import de.techkev.kept.server.ServerSettings
import de.techkev.kept.workspace.WorkspaceStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Notizen für Widgets. Im Nur-Gerät-Modus aus der Momentaufnahme des Frontends,
 * im Server-Modus aus der Server-API (zwischengespeichert, damit Widgets auch
 * offline etwas zeigen). Noch nicht übernommene Häkchen aus Widgets fließen
 * sofort ein.
 */
object WidgetRepository {

    data class Snapshot(
        val notes: List<WidgetNote>,
        val workspace: WorkspaceStore.Active?,
        /** Hinweis für die Kopfzeile, z. B. „offline“ oder „anmelden“. */
        val status: Status
    )

    enum class Status { OK, NO_WORKSPACE, SIGNED_OUT, OFFLINE }

    private const val SERVER_LIMIT = 200

    /** Schneller Zugriff ohne Netzwerk (für RemoteViewsFactory). */
    fun load(context: Context): Snapshot {
        val store = WorkspaceStore.get(context)
        val active = store.active() ?: return Snapshot(emptyList(), null, Status.NO_WORKSPACE)
        val snapshotNotes = store.currentSnapshot(active.id, active.generation)?.let(WidgetNote::listFromJson) ?: emptyList()
        val notes: List<WidgetNote>
        val status: Status
        if (active.mode == "local") {
            notes = snapshotNotes
            status = Status.OK
        } else {
            val cached = readServerCache(context, active)
            notes = withSnapshotThumbnails(cached?.first ?: snapshotNotes, snapshotNotes)
            status = cached?.second ?: Status.OK
        }
        return Snapshot(applyPendingTicks(context, active, notes), active, status)
    }

    /** Holt im Server-Modus frische Notizen und legt sie im Zwischenspeicher ab. */
    fun refreshFromServer(context: Context): Status {
        val active = WorkspaceStore.get(context).active() ?: return Status.NO_WORKSPACE
        if (active.mode == "local") return Status.OK
        val server = ServerSettings.serverUrl(context) ?: return Status.SIGNED_OUT
        val token = WidgetAuth.token(context, server) ?: return markStatus(context, active, Status.SIGNED_OUT)
        val response = runCatching {
            ServerHttp.request(
                context,
                "$server/api/notes?view=card&limit=$SERVER_LIMIT",
                headers = mapOf("Authorization" to "Bearer $token")
            )
        }.getOrNull() ?: return markStatus(context, active, Status.OFFLINE)
        if (response.code == 401) {
            WidgetAuth.clear(context)
            return markStatus(context, active, Status.SIGNED_OUT)
        }
        if (!response.ok) return markStatus(context, active, Status.OFFLINE)
        val json = runCatching { JSONObject(response.body) }.getOrNull()
        val notes = json?.optJSONArray("notes") ?: runCatching { JSONArray(response.body) }.getOrNull()
            ?: return markStatus(context, active, Status.OFFLINE)
        writeServerCache(context, active, notes, Status.OK)
        return Status.OK
    }

    // ---------------------------------------------------------------------

    /** Häkchen aus Widgets, die das Frontend noch nicht übernommen hat. */
    private fun applyPendingTicks(context: Context, active: WorkspaceStore.Active, notes: List<WidgetNote>): List<WidgetNote> {
        val ticks = WorkspaceStore.get(context).listActions(active.id, 500)
            .filter { it.kind == "checklist.set" && it.generation == active.generation }
        if (ticks.isEmpty()) return notes
        val byNote = ticks.groupBy { it.targetSyncId }
        return notes.map { note ->
            val pending = note.syncId?.let(byNote::get) ?: return@map note
            note.copy(checklist = note.checklist.map { item ->
                val last = pending.lastOrNull { it.payload.optLong("checkboxId", -1) == item.id }
                if (last != null && last.payload.has("done")) item.copy(done = last.payload.optBoolean("done")) else item
            })
        }
    }

    private fun withSnapshotThumbnails(notes: List<WidgetNote>, snapshot: List<WidgetNote>): List<WidgetNote> {
        val thumbnails = snapshot.mapNotNull { note -> note.syncId?.let { id -> note.thumbnailDataUrl?.let { id to it } } }.toMap()
        if (thumbnails.isEmpty()) return notes
        return notes.map { note -> if (note.thumbnailDataUrl == null) note.copy(thumbnailDataUrl = note.syncId?.let(thumbnails::get)) else note }
    }

    private fun cacheFile(context: Context) = File(context.applicationContext.filesDir, "widgets/server-notes.json")

    private fun readServerCache(context: Context, active: WorkspaceStore.Active): Pair<List<WidgetNote>, Status>? {
        val file = cacheFile(context)
        if (!file.isFile) return null
        val json = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return null
        if (json.optString("workspaceId") != active.id || json.optString("generation") != active.generation) return null
        val status = runCatching { Status.valueOf(json.optString("status", "OK")) }.getOrDefault(Status.OK)
        return WidgetNote.listFromJson(json.optJSONArray("notes") ?: JSONArray()) to status
    }

    private fun writeServerCache(context: Context, active: WorkspaceStore.Active, notes: JSONArray, status: Status) {
        val file = cacheFile(context)
        file.parentFile?.mkdirs()
        file.writeText(JSONObject()
            .put("workspaceId", active.id).put("generation", active.generation)
            .put("status", status.name).put("notes", notes).toString())
    }

    /** Behält die zwischengespeicherten Notizen, ändert nur den Status. */
    private fun markStatus(context: Context, active: WorkspaceStore.Active, status: Status): Status {
        val file = cacheFile(context)
        val existing = runCatching { JSONObject(file.readText()) }.getOrNull()
        val notes = existing?.takeIf {
            it.optString("workspaceId") == active.id && it.optString("generation") == active.generation
        }?.optJSONArray("notes") ?: JSONArray()
        writeServerCache(context, active, notes, status)
        return status
    }
}

/**
 * Anmeldetoken des Frontends für Widget-Anfragen an den Server. Wird beim
 * Öffnen der App aus dem localStorage („gk_session“) gelesen und verschlüsselt abgelegt.
 */
object WidgetAuth {
    private const val PREFS = "kept_widget_auth"
    private const val KEY = "token"

    fun token(context: Context, server: String): String? {
        val sealed = prefs(context).getString(KEY, null) ?: return null
        val json = SecretBox.open(sealed)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        return json.optString("token").takeIf { it.isNotBlank() && json.optString("server") == server }
    }

    fun clear(context: Context) = prefs(context).edit().remove(KEY).apply()

    /**
     * Liest das Token aus der WebView; ohne Sitzung wird es gelöscht. [done] läuft
     * danach auf dem Hauptthread (SOF-109: Hintergrund-Abgleich der Erinnerungen).
     */
    fun syncFrom(webView: WebView, done: (Context) -> Unit = {}) {
        val context = webView.context.applicationContext
        val server = ServerSettings.serverUrl(context)
        // Fork tech-kev: null = Seite noch nicht geladen (Kaltstart, about:blank). Das ist
        // keine Abmeldung; vorher wurde dann das Token gelöscht und der Erinnerungs-Abgleich
        // samt den Weckern vom Server beendet.
        val script = "(function(){if(!/^https?:$/.test(location.protocol))return null;" +
            "try{var s=JSON.parse(localStorage.getItem('gk_session')||'null');" +
            "return s&&typeof s.token==='string'?s.token:''}catch(e){return null}})()"
        Handler(Looper.getMainLooper()).post {
            webView.evaluateJavascript(script) { raw ->
                if (raw == null || raw == "null") {
                    done(context)
                    return@evaluateJavascript
                }
                val token = runCatching { JSONArray("[$raw]").getString(0) }.getOrNull().orEmpty()
                if (server == null || token.isBlank()) {
                    clear(context)
                } else {
                    val sealed = SecretBox.seal(JSONObject().put("server", server).put("token", token).toString())
                    prefs(context).edit().putString(KEY, sealed).apply()
                }
                done(context)
            }
        }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
