package de.techkev.kept.plugins

import android.content.Intent
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin

/**
 * „Senden“ im Notizmenü (SOF-106): öffnet den Android-Teilen-Dialog mit dem Text
 * der Notiz, wie in Google Keep. Aufgerufen von src/app/utils/keep-share.ts.
 */
@CapacitorPlugin(name = "KeptShareText")
class KeptShareTextPlugin : Plugin() {

    @PluginMethod
    fun share(call: PluginCall) {
        val text = call.getString("text")?.takeIf { it.isNotBlank() } ?: return call.reject("text is required")
        val title = call.getString("title").orEmpty()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            if (title.isNotBlank()) {
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TITLE, title)
            }
        }
        activity.runOnUiThread {
            try {
                activity.startActivity(Intent.createChooser(send, title.ifBlank { null }))
                call.resolve()
            } catch (error: Exception) {
                call.reject(error.message ?: "share failed", error)
            }
        }
    }
}
