package de.techkev.kept.share

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Patterns
import android.webkit.MimeTypeMap
import de.techkev.kept.notifications.DebugLog
import de.techkev.kept.workspace.WorkspaceEvents
import de.techkev.kept.workspace.WorkspaceStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Inhalte aus dem Android-Teilen-Menü. Jede Freigabe wird sofort gesichert
 * (Dateien kopiert, weil fremde content://-Rechte verfallen) und als Aktion
 * „note.upsert“ an den aktiven Arbeitsbereich übergeben. Ohne aktiven
 * Arbeitsbereich wartet sie, bis das Frontend einen aktiviert.
 */
object ShareIntake {

    data class SharedFile(val id: String, val filename: String, val path: String, val mimeType: String, val size: Long)

    data class Record(
        val intentId: String,
        val receivedAtMs: Long,
        /** url | plainText | image | file | mixed */
        val sourceType: String,
        val content: String?,
        val url: String?,
        val files: List<SharedFile>,
        val skippedFiles: List<String>
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("intentId", intentId)
            put("receivedAtMs", receivedAtMs)
            put("sourceType", sourceType)
            put("content", content ?: JSONObject.NULL)
            put("url", url ?: JSONObject.NULL)
            put("files", JSONArray(files.map {
                JSONObject().put("id", it.id).put("filename", it.filename).put("path", it.path)
                    .put("mimeType", it.mimeType).put("size", it.size)
            }))
            put("skippedFiles", JSONArray(skippedFiles))
        }

        companion object {
            fun fromJson(json: JSONObject): Record {
                val files = json.optJSONArray("files") ?: JSONArray()
                val skipped = json.optJSONArray("skippedFiles") ?: JSONArray()
                return Record(
                    json.getString("intentId"), json.optLong("receivedAtMs"), json.optString("sourceType", "plainText"),
                    json.optString("content").takeIf { !json.isNull("content") && it.isNotEmpty() },
                    json.optString("url").takeIf { !json.isNull("url") && it.isNotEmpty() },
                    (0 until files.length()).map { i ->
                        val file = files.getJSONObject(i)
                        SharedFile(file.getString("id"), file.getString("filename"), file.getString("path"),
                            file.getString("mimeType"), file.getLong("size"))
                    },
                    (0 until skipped.length()).map { skipped.getString(it) }
                )
            }
        }
    }

    private val LOCK = Any()

    fun canHandle(intent: Intent): Boolean =
        intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE

    /** Wertet eine Freigabe aus und sichert sie; null, wenn nichts Brauchbares darin war. */
    fun capture(context: Context, intent: Intent): Record? {
        if (!canHandle(intent)) return null
        val intentId = UUID.randomUUID().toString()
        // Fork tech-kev: CharSequence, formatierter Text (setHtmlText) kommt als Spanned, getStringExtra lieferte null.
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val isUrl = text != null && Patterns.WEB_URL.matcher(text).matches() && !text.contains(' ')
        val content = when {
            text == null -> null
            isUrl -> subject?.takeIf { it != text }
            else -> text
        }
        val url = if (isUrl) text else null

        val folder = File(storageRoot(context), intentId).apply { mkdirs() }
        val files = mutableListOf<SharedFile>()
        val skipped = mutableListOf<String>()
        streamUris(intent).forEachIndexed { index, uri ->
            val name = displayName(context, uri) ?: "item_$index"
            val mimeType = context.contentResolver.getType(uri) ?: intent.type?.takeIf { !it.contains('*') }
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
            val target = File(folder, "item_$index")
            try {
                val size = copyLimited(context, uri, target)
                if (size == null) {
                    skipped += name
                    target.delete()
                } else {
                    files += SharedFile("item_$index", name, target.absolutePath, mimeType, size)
                }
            } catch (error: Exception) {
                DebugLog.add(context, "share file failed: ${error.message}")
                target.delete()
            }
        }
        if (content == null && url == null && files.isEmpty()) {
            folder.deleteRecursively()
            return null
        }
        val record = Record(intentId, System.currentTimeMillis(), classify(content, url, files), content, url, files, skipped)
        synchronized(LOCK) { save(context, pending(context) + record) }
        return record
    }

    /** Ein Foto aus der Widget-Kamera wie eine geteilte Datei übernehmen. */
    fun captureFile(context: Context, source: File, filename: String, mimeType: String): Record {
        val intentId = UUID.randomUUID().toString()
        val folder = File(storageRoot(context), intentId).apply { mkdirs() }
        val target = File(folder, "item_0")
        source.copyTo(target, overwrite = true)
        source.delete()
        val record = Record(
            intentId, System.currentTimeMillis(), "image", null, null,
            listOf(SharedFile("item_0", filename, target.absolutePath, mimeType, target.length())), emptyList()
        )
        synchronized(LOCK) { save(context, pending(context) + record) }
        return record
    }

    /**
     * Übergibt wartende Freigaben als Aktionen an den aktiven Arbeitsbereich.
     * Liefert die Anzahl übergebener Freigaben.
     */
    fun drain(context: Context): Int = synchronized(LOCK) {
        val active = WorkspaceStore.get(context).active() ?: return 0
        val store = WorkspaceStore.get(context)
        var converted = 0
        val remaining = mutableListOf<Record>()
        for (record in pending(context)) {
            try {
                val staged = record.files.mapNotNull { file ->
                    val source = File(file.path)
                    if (!source.isFile) return@mapNotNull null
                    source.inputStream().use { store.stageFile(it, file.filename, file.mimeType) }
                }
                store.enqueue(
                    workspaceId = active.id,
                    generation = active.generation,
                    kind = "note.upsert",
                    targetSyncId = "note-${UUID.nameUUIDFromBytes(record.intentId.toByteArray())}",
                    payload = notePayload(record),
                    files = staged,
                    actionId = "share-${record.intentId}"
                )
                File(storageRoot(context), record.intentId).deleteRecursively()
                converted++
            } catch (error: Exception) {
                DebugLog.add(context, "share conversion failed: ${error.message}")
                remaining += record
            }
        }
        save(context, remaining)
        if (converted > 0) WorkspaceEvents.actionsQueued(context)
        converted
    }

    fun pending(context: Context): List<Record> {
        val file = queueFile(context)
        if (!file.exists()) return emptyList()
        val array = runCatching { JSONArray(file.readText()) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { runCatching { Record.fromJson(array.getJSONObject(it)) }.getOrNull() }
    }

    fun remove(context: Context, intentId: String) = synchronized(LOCK) {
        save(context, pending(context).filterNot { it.intentId == intentId })
        File(storageRoot(context), intentId).deleteRecursively()
    }

    fun storageRoot(context: Context) = File(context.applicationContext.filesDir, "shared").apply { mkdirs() }

    /** Notizinhalt wie beim Teilen in Kept: Text und Link als Absätze, sonst Dateiname als Titel. */
    fun notePayload(record: Record): JSONObject {
        val parts = listOfNotNull(record.content, record.url)
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("file:", true) && !it.startsWith("content:", true) }
            .distinct()
            .toMutableList()
        val title = if (parts.isEmpty()) fallbackTitle(record) else ""
        if (record.skippedFiles.isNotEmpty()) parts += "Too large to add: ${record.skippedFiles.joinToString(", ")}"
        return JSONObject()
            .put("noteTitle", title)
            .put("noteBody", escapeHtml(parts.joinToString("\n\n")).replace("\n", "<br>"))
            .put("isCbox", false)
            .put("pinned", false)
            .put("archived", false)
            .put("trashed", false)
    }

    private fun fallbackTitle(record: Record): String =
        record.files.firstOrNull()?.filename?.trim()?.takeIf { it.isNotEmpty() } ?: when (record.sourceType) {
            "image" -> "Shared image"
            "file" -> "Shared file"
            else -> "Shared note"
        }

    private fun classify(content: String?, url: String?, files: List<SharedFile>): String {
        val hasText = content != null || url != null
        return when {
            hasText && files.isNotEmpty() -> "mixed"
            files.isNotEmpty() && files.all { it.mimeType.startsWith("image/") } -> "image"
            files.isNotEmpty() -> "file"
            url != null -> "url"
            else -> "plainText"
        }
    }

    @Suppress("DEPRECATION")
    private fun streamUris(intent: Intent): List<Uri> {
        val uris = LinkedHashSet<Uri>()
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val list = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            list?.let(uris::addAll)
        } else {
            val single = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else intent.getParcelableExtra(Intent.EXTRA_STREAM)
            single?.let(uris::add)
        }
        intent.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(uris::add) }
        return uris.toList()
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    /** Kopiert höchstens [WorkspaceStore.MAX_FILE_BYTES]; null = Datei zu groß. */
    private fun copyLimited(context: Context, uri: Uri, target: File): Long? {
        val input = context.contentResolver.openInputStream(uri) ?: return null
        var size = 0L
        input.use { source ->
            target.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    size += read
                    if (size > WorkspaceStore.MAX_FILE_BYTES) return null
                    out.write(buffer, 0, read)
                }
            }
        }
        return size
    }

    private fun queueFile(context: Context) = File(storageRoot(context), "queue.json")

    private fun save(context: Context, records: List<Record>) {
        queueFile(context).writeText(JSONArray(records.map { it.toJson() }).toString())
    }

    private fun escapeHtml(value: String) = value
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")
}
