package de.techkev.kept.workspace

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Base64
import java.util.UUID

/**
 * Nativer Teil eines Kept-Arbeitsbereichs (Nur-Gerät-Modus oder Server).
 *
 * Der eigentliche Notizbestand liegt im Frontend (IndexedDB). Hier liegen:
 *  - welcher Arbeitsbereich aktiv ist (id, generation, Aktivierungszähler),
 *  - eine Warteschlange von Aktionen, die native Teile (Widgets, Teilen,
 *    Benachrichtigungen) erzeugen und das Frontend übernimmt,
 *  - zwischengespeicherte Dateien zu diesen Aktionen,
 *  - die letzte vollständige Notiz-Momentaufnahme für Widgets.
 *
 * Alles liegt als JSON unter files/workspace, Schreibzugriffe sind atomar.
 */
class WorkspaceStore private constructor(private val root: File) {

    data class Active(val id: String, val generation: String, val mode: String, val activation: Long)

    data class StagedFile(val reference: String, val name: String, val size: Long, val mimeType: String)

    data class Action(
        val actionId: String,
        val workspaceId: String,
        val generation: String,
        val sequence: Long,
        val kind: String,
        val targetSyncId: String,
        val baseRevision: Int?,
        val payload: JSONObject,
        val files: List<StagedFile>,
        val createdAtMs: Long,
        val quarantineReason: String? = null
    )

    class State(
        var active: Active? = null,
        var sequence: Long = 0,
        val actions: MutableList<Action> = mutableListOf(),
        val quarantined: MutableList<Action> = mutableListOf(),
        /** Revision der letzten vollständigen Momentaufnahme je "workspaceId:generation". */
        val snapshotRevisions: MutableMap<String, Int> = mutableMapOf()
    )

    /** Ergebnis von [activate]: [previous] war vorher aktiv. */
    data class Activation(val accepted: Boolean, val previous: Active?)

    enum class SnapshotResult { STALE, INCOMPLETE, COMPLETE, BUFFERED }

    class FileTooLargeException : IllegalArgumentException("The file is larger than 100 MB.")

    private val stateFile get() = File(root, "state.json")
    private val filesDir get() = File(root, "staged-files")
    private val snapshotsDir get() = File(root, "snapshots")

    // ---------------------------------------------------------------------
    // Zustand
    // ---------------------------------------------------------------------

    fun <T> transaction(body: (State) -> T): T = synchronized(LOCK) {
        root.mkdirs()
        val before = if (stateFile.exists()) stateFile.readText() else null
        val state = before?.let { runCatching { decode(JSONObject(it)) }.getOrNull() } ?: State()
        val result = body(state)
        val after = encode(state).toString()
        if (after != before) writeAtomically(stateFile, after.toByteArray())
        result
    }

    fun read(): State = transaction { it }

    fun active(): Active? = read().active

    /**
     * Aktiviert einen Arbeitsbereich. Ältere Aktivierungen (kleinerer Zähler) werden
     * abgelehnt, damit ein verspäteter Aufruf aus einem alten Tab nichts umschaltet.
     */
    fun activate(id: String, generation: String, mode: String, activation: Long): Activation = transaction { state ->
        val current = state.active
        if (current != null) {
            if (activation < current.activation) return@transaction Activation(false, current)
            if (current.id == id && current.generation == generation) {
                if (activation > current.activation) state.active = current.copy(mode = mode, activation = activation)
                return@transaction Activation(true, current)
            }
        }
        state.active = Active(id, generation, mode, activation)
        Activation(true, current)
    }

    // ---------------------------------------------------------------------
    // Aktionen
    // ---------------------------------------------------------------------

    fun enqueue(
        workspaceId: String,
        generation: String,
        kind: String,
        targetSyncId: String,
        payload: JSONObject,
        baseRevision: Int? = null,
        files: List<StagedFile> = emptyList(),
        actionId: String = UUID.randomUUID().toString(),
        nowMs: Long = System.currentTimeMillis()
    ): Action = transaction { state ->
        require(kind in ACTION_KINDS) { "Unsupported action kind: $kind" }
        require(workspaceId.isNotBlank() && generation.isNotBlank() && targetSyncId.isNotBlank()) {
            "Action identity is incomplete."
        }
        (state.actions + state.quarantined).firstOrNull { it.actionId == actionId }?.let { return@transaction it }
        state.sequence += 1
        Action(actionId, workspaceId, generation, state.sequence, kind, targetSyncId, baseRevision, payload, files, nowMs)
            .also { state.actions += it }
    }

    fun listActions(workspaceId: String, limit: Int): List<Action> =
        read().actions.filter { it.workspaceId == workspaceId }.sortedBy { it.sequence }.take(limit.coerceAtLeast(1))

    fun acknowledge(actionIds: Collection<String>) {
        val ids = actionIds.toSet()
        val removed = transaction { state ->
            state.actions.filter { it.actionId in ids }.also { state.actions.removeAll(it) }
        }
        removed.forEach(::releaseFiles)
    }

    fun quarantine(actionIds: Collection<String>, reason: String) = transaction { state ->
        val ids = actionIds.toSet()
        val moved = state.actions.filter { it.actionId in ids }
        state.actions.removeAll(moved)
        state.quarantined += moved.map { it.copy(quarantineReason = reason) }
        // Quarantäne begrenzen, damit sie nicht unbegrenzt wächst.
        while (state.quarantined.size > MAX_QUARANTINED) releaseFiles(state.quarantined.removeAt(0))
    }

    fun pendingCount(workspaceId: String): Int = read().actions.count { it.workspaceId == workspaceId }

    /** Entfernt zwischengespeicherte Dateien, die keine Aktion mehr braucht (Abbrüche, Abstürze). */
    fun cleanUpOrphans(olderThanMs: Long = 24 * 60 * 60 * 1000L) {
        val state = read()
        val referenced = (state.actions + state.quarantined).flatMap { it.files }.map { it.reference }.toSet()
        val cutoff = System.currentTimeMillis() - olderThanMs
        filesDir.listFiles()?.forEach { folder ->
            if (folder.name !in referenced && folder.lastModified() < cutoff) folder.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // Zwischengespeicherte Dateien
    // ---------------------------------------------------------------------

    fun stageFile(source: InputStream, name: String, mimeType: String): StagedFile {
        val reference = UUID.randomUUID().toString()
        val folder = File(filesDir, reference).apply { mkdirs() }
        try {
            var size = 0L
            FileOutputStream(File(folder, "content")).use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    size += read
                    if (size > MAX_FILE_BYTES) throw FileTooLargeException()
                    out.write(buffer, 0, read)
                }
                out.fd.sync()
            }
            return StagedFile(reference, name, size, mimeType)
        } catch (error: Exception) {
            folder.deleteRecursively()
            throw error
        }
    }

    fun stagedFile(reference: String): File? {
        val uuid = runCatching { UUID.fromString(reference) }.getOrNull() ?: return null
        if (uuid.toString() != reference.lowercase()) return null
        return File(File(filesDir, uuid.toString()), "content").takeIf { it.isFile }
    }

    private fun releaseFiles(action: Action) {
        for (file in action.files) {
            val uuid = runCatching { UUID.fromString(file.reference) }.getOrNull() ?: continue
            File(filesDir, uuid.toString()).deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // Notiz-Momentaufnahmen (für Widgets im Nur-Gerät-Modus)
    // ---------------------------------------------------------------------

    /**
     * Nimmt eine Seite einer Momentaufnahme an. Erst mit der letzten Seite
     * ([complete]) wird die Aufnahme zur aktuellen. Ältere Revisionen sind STALE.
     */
    fun bufferSnapshotPage(
        workspaceId: String,
        generation: String,
        revision: Int,
        page: Int,
        complete: Boolean,
        notes: JSONArray
    ): SnapshotResult = synchronized(LOCK) {
        val key = snapshotKey(workspaceId, generation)
        val published = read().snapshotRevisions[key]
        if (published != null && revision < published) return SnapshotResult.STALE

        val folder = snapshotFolder(workspaceId, generation)
        val pending = File(folder, "pending-$revision").apply { mkdirs() }
        // Reste älterer, nie abgeschlossener Serien entfernen.
        folder.listFiles()?.filter { it.isDirectory && it.name.startsWith("pending-") && it.name != pending.name }
            ?.forEach { it.deleteRecursively() }
        writeAtomically(File(pending, "page-$page.json"), notes.toString().toByteArray())
        if (!complete) return SnapshotResult.BUFFERED

        val merged = JSONArray()
        for (index in 0..page) {
            val file = File(pending, "page-$index.json")
            if (!file.isFile) {
                pending.deleteRecursively()
                return SnapshotResult.INCOMPLETE
            }
            val pageNotes = JSONArray(file.readText())
            for (i in 0 until pageNotes.length()) merged.put(pageNotes.get(i))
        }
        writeAtomically(File(folder, "current.json"), merged.toString().toByteArray())
        pending.deleteRecursively()
        transaction { it.snapshotRevisions[key] = revision }
        SnapshotResult.COMPLETE
    }

    fun currentSnapshot(workspaceId: String, generation: String): JSONArray? {
        val file = File(snapshotFolder(workspaceId, generation), "current.json")
        return if (file.isFile) runCatching { JSONArray(file.readText()) }.getOrNull() else null
    }

    fun snapshotRevision(workspaceId: String, generation: String): Int? =
        read().snapshotRevisions[snapshotKey(workspaceId, generation)]

    private fun snapshotKey(workspaceId: String, generation: String) = "$workspaceId:$generation"

    private fun snapshotFolder(workspaceId: String, generation: String): File {
        val name = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(snapshotKey(workspaceId, generation).toByteArray())
        return File(snapshotsDir, name).apply { mkdirs() }
    }

    // ---------------------------------------------------------------------
    // Serialisierung
    // ---------------------------------------------------------------------

    private fun writeAtomically(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(temp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (!temp.renameTo(target)) {
            target.delete()
            check(temp.renameTo(target)) { "Could not write ${target.name}" }
        }
    }

    private fun encode(state: State) = JSONObject().apply {
        state.active?.let {
            put("active", JSONObject()
                .put("id", it.id).put("generation", it.generation)
                .put("mode", it.mode).put("activation", it.activation))
        }
        put("sequence", state.sequence)
        put("actions", JSONArray(state.actions.map(::encodeAction)))
        put("quarantined", JSONArray(state.quarantined.map(::encodeAction)))
        put("snapshotRevisions", JSONObject(state.snapshotRevisions as Map<*, *>))
    }

    private fun decode(json: JSONObject): State {
        val state = State()
        json.optJSONObject("active")?.let {
            state.active = Active(it.getString("id"), it.getString("generation"), it.optString("mode", "local"), it.optLong("activation"))
        }
        state.sequence = json.optLong("sequence")
        json.optJSONArray("actions")?.let { array -> for (i in 0 until array.length()) state.actions += decodeAction(array.getJSONObject(i)) }
        json.optJSONArray("quarantined")?.let { array -> for (i in 0 until array.length()) state.quarantined += decodeAction(array.getJSONObject(i)) }
        json.optJSONObject("snapshotRevisions")?.let { revisions ->
            revisions.keys().forEach { key -> state.snapshotRevisions[key] = revisions.getInt(key) }
        }
        return state
    }

    private fun encodeAction(action: Action) = JSONObject().apply {
        put("actionId", action.actionId)
        put("workspaceId", action.workspaceId)
        put("generation", action.generation)
        put("sequence", action.sequence)
        put("kind", action.kind)
        put("targetSyncId", action.targetSyncId)
        action.baseRevision?.let { put("baseRevision", it) }
        put("payload", action.payload)
        put("files", JSONArray(action.files.map {
            JSONObject().put("reference", it.reference).put("name", it.name).put("size", it.size).put("mimeType", it.mimeType)
        }))
        put("createdAtMs", action.createdAtMs)
        action.quarantineReason?.let { put("quarantineReason", it) }
    }

    private fun decodeAction(json: JSONObject): Action {
        val files = json.optJSONArray("files")?.let { array ->
            (0 until array.length()).map { i ->
                val file = array.getJSONObject(i)
                StagedFile(file.getString("reference"), file.getString("name"), file.getLong("size"), file.getString("mimeType"))
            }
        } ?: emptyList()
        return Action(
            actionId = json.getString("actionId"),
            workspaceId = json.getString("workspaceId"),
            generation = json.getString("generation"),
            sequence = json.getLong("sequence"),
            kind = json.getString("kind"),
            targetSyncId = json.getString("targetSyncId"),
            baseRevision = if (json.has("baseRevision")) json.getInt("baseRevision") else null,
            payload = json.optJSONObject("payload") ?: JSONObject(),
            files = files,
            createdAtMs = json.optLong("createdAtMs"),
            quarantineReason = json.optString("quarantineReason").takeIf { it.isNotEmpty() }
        )
    }

    companion object {
        const val MAX_FILE_BYTES = 100L * 1024 * 1024
        private const val MAX_QUARANTINED = 200
        private val LOCK = Any()

        val ACTION_KINDS = setOf(
            "note.upsert", "note.delete", "checklist.set",
            "reminder.upsert", "reminder.delete", "reminder.occurrence"
        )

        @Volatile
        private var instance: WorkspaceStore? = null

        fun get(context: Context): WorkspaceStore = instance ?: synchronized(LOCK) {
            instance ?: WorkspaceStore(File(context.applicationContext.filesDir, "workspace")).also { instance = it }
        }
    }
}
