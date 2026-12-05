package de.techkev.kept.plugins

import android.Manifest
import android.content.ContentValues
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.widget.Toast
import com.getcapacitor.PermissionState
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import com.getcapacitor.annotation.Permission
import com.getcapacitor.annotation.PermissionCallback
import de.techkev.kept.R
import de.techkev.kept.i18n.keptString
import de.techkev.kept.util.PluginRejection
import de.techkev.kept.util.jsObjectOf
import de.techkev.kept.util.respond
import java.io.File

/** Speichert Anhänge und Exporte im öffentlichen Ordner „Downloads“. */
@CapacitorPlugin(
    name = "KeptDownloads",
    permissions = [Permission(alias = "storage", strings = [Manifest.permission.WRITE_EXTERNAL_STORAGE])]
)
class KeptDownloadsPlugin : Plugin() {

    @PluginMethod
    fun saveFile(call: PluginCall) {
        if (call.getString("filename").isNullOrBlank()) return call.reject("filename is required")
        if (call.getString("base64Data").isNullOrEmpty()) return call.reject("base64Data is required")
        // Ab Android 10 schreibt MediaStore ohne Berechtigung in „Downloads“.
        if (Build.VERSION.SDK_INT < 29 && getPermissionState("storage") != PermissionState.GRANTED) {
            requestPermissionForAlias("storage", call, "storagePermissionResult")
            return
        }
        save(call)
    }

    @PermissionCallback
    private fun storagePermissionResult(call: PluginCall) {
        if (getPermissionState("storage") == PermissionState.GRANTED) save(call)
        else call.reject("storage_permission_denied")
    }

    private fun save(call: PluginCall) = respond(call, TAG) {
        val filename = safeFilename(call.getString("filename")!!)
        val mimeType = call.getString("mimeType")?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        val bytes = try {
            Base64.decode(call.getString("base64Data")!!, Base64.DEFAULT)
        } catch (error: IllegalArgumentException) {
            throw PluginRejection("save_failed: invalid base64")
        }
        val uri = if (Build.VERSION.SDK_INT >= 29) saveViaMediaStore(filename, mimeType, bytes)
        else saveLegacy(filename, mimeType, bytes)
        activity?.runOnUiThread {
            Toast.makeText(context, context.keptString(R.string.download_saved, filename), Toast.LENGTH_SHORT).show()
        }
        jsObjectOf("success" to true, "uri" to uri.toString())
    }

    @androidx.annotation.RequiresApi(29)
    private fun saveViaMediaStore(filename: String, mimeType: String, bytes: ByteArray): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw PluginRejection("save_failed")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw PluginRejection("save_failed")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
        return uri
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(filename: String, mimeType: String, bytes: ByteArray): Uri {
        val folder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        folder.mkdirs()
        val target = uniqueFile(folder, filename)
        target.writeBytes(bytes)
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mimeType), null)
        return Uri.fromFile(target)
    }

    private fun uniqueFile(folder: File, filename: String): File {
        val base = filename.substringBeforeLast('.', filename)
        val extension = filename.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var candidate = File(folder, filename)
        var counter = 1
        while (candidate.exists()) candidate = File(folder, "$base ($counter)$extension").also { counter++ }
        return candidate
    }

    companion object {
        private const val TAG = "KeptDownloads"

        fun safeFilename(name: String): String =
            name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().ifEmpty { "kept-download" }.take(180)
    }
}
