package de.techkev.kept.workspace

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Base64
import de.techkev.kept.util.PluginRejection
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.UUID

/**
 * Blockweise Dateiübertragung zwischen Frontend und Android-Dateisystem.
 *
 *  - Export (vollständige Sicherung): Nutzer wählt das Ziel per Systemdialog,
 *    das Frontend schreibt der Reihe nach Base64-Blöcke hinein.
 *  - Import (Wiederherstellung): Die gewählte Datei wird in den Cache kopiert,
 *    damit das Frontend beliebige Bereiche lesen kann.
 *  - Dateien zu Aktionen (Fotos aus Widgets/Teilen) liegen im [WorkspaceStore]
 *    und werden über dieselbe Lesefunktion abgeholt.
 */
class FileTransfer(private val context: Context, private val store: WorkspaceStore) {

    private class Export(val uri: Uri, val descriptor: ParcelFileDescriptor, val output: FileOutputStream) {
        var written = 0L
    }

    private val exports = mutableMapOf<String, Export>()
    private val imports = mutableMapOf<String, File>()
    private val importDir get() = File(context.cacheDir, "kept-imports").apply { mkdirs() }
    private val pendingPrefs get() = context.getSharedPreferences("kept_pending_exports", Context.MODE_PRIVATE)

    fun createDocumentIntent(name: String, mimeType: String): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mimeType.ifBlank { "application/octet-stream" })
            .putExtra(Intent.EXTRA_TITLE, name)

    fun openDocumentIntent(): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/json", "application/octet-stream"))

    // ---------------------------------------------------------------------
    // Export
    // ---------------------------------------------------------------------

    @Synchronized
    fun beginExport(uri: Uri): String {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "wt")
            ?: throw PluginRejection("Kept could not open the selected file.")
        val reference = UUID.randomUUID().toString()
        exports[reference] = Export(uri, descriptor, FileOutputStream(descriptor.fileDescriptor))
        pendingPrefs.edit().putString(reference, uri.toString()).commit()
        return reference
    }

    @Synchronized
    fun writeExportChunk(reference: String, offset: Long, base64: String) {
        val export = exports[reference] ?: throw PluginRejection("The export is no longer open.")
        if (offset != export.written) throw PluginRejection("Export chunks must be written in order.")
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        if (bytes.size > MAX_CHUNK_BYTES) throw PluginRejection("The export chunk is too large.")
        export.output.write(bytes)
        export.written += bytes.size
    }

    @Synchronized
    fun finishExport(reference: String) {
        val export = exports.remove(reference) ?: throw PluginRejection("The export is no longer open.")
        export.output.flush()
        export.output.fd.sync()
        export.output.close()
        export.descriptor.close()
        pendingPrefs.edit().remove(reference).commit()
    }

    @Synchronized
    fun abortExport(reference: String) {
        val export = exports.remove(reference) ?: return
        runCatching { export.output.close() }
        runCatching { export.descriptor.close() }
        deleteDocument(export.uri)
        pendingPrefs.edit().remove(reference).commit()
    }

    // ---------------------------------------------------------------------
    // Import
    // ---------------------------------------------------------------------

    /** Kopiert die gewählte Datei in den Cache und liefert Referenz und Größe. */
    @Synchronized
    fun beginImport(uri: Uri): Pair<String, Long> {
        val reference = UUID.randomUUID().toString()
        val target = File(importDir, "$reference.import")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw PluginRejection("Kept could not open the selected file.")
            input.use { source -> FileOutputStream(target).use { source.copyTo(it, 64 * 1024) } }
        } catch (error: Exception) {
            target.delete()
            throw error
        }
        imports[reference] = target
        return reference to target.length()
    }

    /** Liest einen Bereich einer Import-Datei oder einer zwischengespeicherten Aktionsdatei. */
    @Synchronized
    fun readChunk(reference: String, offset: Long, length: Int): String {
        if (length !in 0..MAX_CHUNK_BYTES || offset < 0) throw PluginRejection("Invalid file range.")
        val file = imports[reference] ?: store.stagedFile(reference)
            ?: throw PluginRejection("The file is no longer available.")
        if (offset + length > file.length()) throw PluginRejection("The requested range is outside the file.")
        val bytes = ByteArray(length)
        RandomAccessFile(file, "r").use { random ->
            random.seek(offset)
            random.readFully(bytes)
        }
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    @Synchronized
    fun releaseImport(reference: String) {
        imports.remove(reference)?.delete()
    }

    /** Aufräumen nach einem Absturz: halbfertige Exporte löschen, alte Importkopien entfernen. */
    @Synchronized
    fun cleanUpAbandoned() {
        for ((reference, uri) in pendingPrefs.all) {
            if (reference in exports) continue
            (uri as? String)?.let { deleteDocument(Uri.parse(it)) }
            pendingPrefs.edit().remove(reference).commit()
        }
        importDir.listFiles()?.forEach { file -> if (imports.values.none { it == file }) file.delete() }
        store.cleanUpOrphans()
    }

    fun displayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    private fun deleteDocument(uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
    }

    companion object {
        const val MAX_CHUNK_BYTES = 256 * 1024
    }
}
