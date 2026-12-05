package de.techkev.kept.plugins

import android.content.Intent
import android.util.Base64
import androidx.core.content.FileProvider
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import de.techkev.kept.R
import de.techkev.kept.i18n.keptString
import de.techkev.kept.server.ServerSettings
import de.techkev.kept.util.PluginRejection
import de.techkev.kept.util.jsObjectOf
import de.techkev.kept.util.respond
import java.io.File

/** Serveradresse für das Frontend und Teilen von Dateien über das Android-Teilen-Menü. */
@CapacitorPlugin(name = "KeptWebBridge")
class KeptWebBridgePlugin : Plugin() {

    @PluginMethod
    fun getServerURL(call: PluginCall) {
        call.resolve(jsObjectOf("url" to (ServerSettings.serverUrl(context) ?: "")))
    }

    @PluginMethod
    fun clearServerURL(call: PluginCall) {
        if (ServerSettings.forget(context)) call.resolve()
        else call.reject(context.keptString(R.string.server_forget_failed))
    }

    @PluginMethod
    fun shareFile(call: PluginCall) = respond(call, TAG) {
        val data = call.getString("base64")?.takeIf { it.isNotEmpty() }
            ?: throw PluginRejection("base64 data is required")
        val filename = KeptDownloadsPlugin.safeFilename(call.getString("filename") ?: "kept-file")
        val mimeType = call.getString("mimeType")?.takeIf { it.isNotBlank() } ?: "application/octet-stream"

        val folder = File(context.cacheDir, SHARE_DIR).apply { mkdirs() }
        folder.listFiles()?.forEach { it.delete() }
        val file = File(folder, filename)
        file.writeBytes(Base64.decode(data, Base64.DEFAULT))

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        activity.runOnUiThread { activity.startActivity(chooser) }
        null
    }

    companion object {
        private const val TAG = "KeptWebBridge"
        private const val SHARE_DIR = "shared-files"
    }
}
