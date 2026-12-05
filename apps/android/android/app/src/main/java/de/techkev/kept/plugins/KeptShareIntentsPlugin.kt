package de.techkev.kept.plugins

import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import de.techkev.kept.share.ShareIntake
import de.techkev.kept.util.PluginRejection
import de.techkev.kept.util.jsObjectOf
import de.techkev.kept.util.requireString
import de.techkev.kept.util.respond
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Ältere Teilen-Schnittstelle: Das Frontend holt Freigaben selbst ab.
 * Mit „durableActions“ nutzt es stattdessen die Aktionen aus [ShareIntake.drain];
 * diese Schnittstelle bleibt für Vollständigkeit erhalten.
 */
@CapacitorPlugin(name = "KeptShareIntents")
class KeptShareIntentsPlugin : Plugin() {

    @PluginMethod
    fun processQueue(call: PluginCall) = respond(call, TAG) {
        val pending = ShareIntake.pending(context)
        pending.forEach { notifyListeners(EVENT, intentJson(it), true) }
        jsObjectOf("successCount" to pending.size, "failureCount" to 0)
    }

    @PluginMethod
    fun getFileURL(call: PluginCall) = respond(call, TAG) {
        val relative = call.requireString("relativePath")
        val root = ShareIntake.storageRoot(context).canonicalFile
        val file = File(root, relative).canonicalFile
        if (!file.path.startsWith(root.path + File.separator) || !file.isFile) throw PluginRejection("File not found.")
        jsObjectOf("url" to bridge.localUrl + "/_capacitor_file_" + file.absolutePath)
    }

    @PluginMethod
    fun markProcessed(call: PluginCall) = respond(call, TAG) {
        ShareIntake.remove(context, call.requireString("intentId"))
        null
    }

    @PluginMethod
    fun getPendingCount(call: PluginCall) = call.resolve(jsObjectOf("count" to ShareIntake.pending(context).size))

    private fun intentJson(record: ShareIntake.Record): JSObject = jsObjectOf(
        "intentId" to record.intentId,
        "sourceType" to record.sourceType,
        "content" to (record.content ?: JSONObject.NULL),
        "url" to (record.url ?: JSONObject.NULL),
        "fileReferences" to JSONArray(record.files.map {
            JSONObject()
                .put("id", it.id)
                .put("filename", it.filename)
                .put("pathInContainer", "${record.intentId}/${File(it.path).name}")
                .put("mimeType", it.mimeType)
                .put("fileSize", it.size)
        })
    )

    companion object {
        private const val TAG = "KeptShareIntents"
        private const val EVENT = "shareIntent"
    }
}
