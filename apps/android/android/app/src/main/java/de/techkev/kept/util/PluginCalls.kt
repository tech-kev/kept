package de.techkev.kept.util

import android.util.Log
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Fehler, deren Meldung unverändert an das Frontend geht (Code optional). */
class PluginRejection(message: String, val code: String? = null) : Exception(message)

/** Gemeinsamer Hintergrund-Scope für Plugin-Arbeit, die den UI-Thread nicht blockieren darf. */
object PluginScope {
    val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}

/**
 * Führt [body] im Hintergrund aus und beantwortet den Aufruf:
 * Rückgabe null → resolve(), JSObject → resolve(obj), PluginRejection → reject mit Code.
 */
fun Plugin.respond(call: PluginCall, tag: String, body: suspend () -> JSObject?) {
    PluginScope.io.launch {
        try {
            val result = body()
            if (result == null) call.resolve() else call.resolve(result)
        } catch (rejection: PluginRejection) {
            call.reject(rejection.message, rejection.code)
        } catch (error: Exception) {
            Log.e(tag, "${call.methodName} fehlgeschlagen", error)
            call.reject(error.message ?: error.javaClass.simpleName, error)
        }
    }
}

fun PluginCall.requireString(key: String): String =
    getString(key)?.takeIf { it.isNotBlank() } ?: throw PluginRejection("$key is required")

fun jsObjectOf(vararg pairs: Pair<String, Any?>): JSObject = JSObject().apply {
    for ((key, value) in pairs) put(key, value)
}
