package de.techkev.kept.plugins

import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import de.techkev.kept.widget.WidgetIntents
import org.json.JSONObject

/** Liefert dem Frontend, welche Notiz ein Widget öffnen oder anlegen will. */
@CapacitorPlugin(name = "KeptWidgetIntents")
class KeptWidgetIntentsPlugin : Plugin() {

    @PluginMethod
    fun getPendingOpenNoteId(call: PluginCall) {
        val pending = WidgetIntents.pendingOpen(context)
        val result = JSObject().put("noteId", pending?.noteId ?: JSONObject.NULL).put("reminder", pending?.reminder == true)
        call.resolve(withTarget(result, pending?.target))
    }

    @PluginMethod
    fun acknowledgeOpenNoteId(call: PluginCall) {
        WidgetIntents.acknowledgeOpen(context)
        call.resolve()
    }

    @PluginMethod
    fun getPendingCreateType(call: PluginCall) {
        val pending = WidgetIntents.pendingCreate(context)
        call.resolve(withTarget(JSObject().put("type", pending?.type ?: JSONObject.NULL), pending?.target))
    }

    @PluginMethod
    fun acknowledgeCreateType(call: PluginCall) {
        WidgetIntents.acknowledgeCreate(context)
        call.resolve()
    }

    private fun withTarget(result: JSObject, target: WidgetIntents.Target?): JSObject = result.apply {
        target?.workspaceId?.let { put("workspaceId", it) }
        target?.generation?.let { put("generation", it) }
    }
}
