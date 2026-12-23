package de.techkev.kept.plugins

import com.getcapacitor.JSArray
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import de.techkev.kept.sync.NoteSyncPrefetch

/**
 * Brücke zu [NoteSyncPrefetch] (SOF-168): Das Frontend meldet nach jedem Abgleich
 * seinen Stand und holt beim Abgleich die im Hintergrund abgelegten Änderungen.
 * Aufgerufen von src/app/utils/native-sync-prefetch.ts.
 */
@CapacitorPlugin(name = "KeptSyncPrefetch")
class KeptSyncPrefetchPlugin : Plugin() {

    @PluginMethod
    fun report(call: PluginCall) {
        val partition = call.getString("partition")?.takeIf { it.isNotBlank() } ?: return call.reject("partition is required")
        val tokenHash = call.getString("tokenHash")?.takeIf { it.isNotBlank() } ?: return call.reject("tokenHash is required")
        val cursor = call.getLong("cursor") ?: return call.reject("cursor is required")
        execute {
            try {
                NoteSyncPrefetch.report(context, partition, tokenHash, cursor)
                call.resolve()
            } catch (error: Exception) {
                call.reject(error.message ?: "report failed", error)
            }
        }
    }

    @PluginMethod
    fun take(call: PluginCall) {
        val partition = call.getString("partition").orEmpty()
        val tokenHash = call.getString("tokenHash").orEmpty()
        val cursor = call.getLong("cursor") ?: return call.reject("cursor is required")
        execute {
            try {
                val pages = JSArray()
                NoteSyncPrefetch.take(context, partition, tokenHash, cursor).forEach { page ->
                    val item = JSObject()
                    item.put("from", page.from)
                    item.put("response", JSObject(page.response.toString()))
                    pages.put(item)
                }
                val result = JSObject()
                result.put("pages", pages)
                call.resolve(result)
            } catch (error: Exception) {
                call.reject(error.message ?: "take failed", error)
            }
        }
    }
}
