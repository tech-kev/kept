package de.techkev.kept.plugins

import android.net.Uri
import android.util.Base64
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import de.techkev.kept.network.ClientCertificates
import de.techkev.kept.network.ConnectionHeaders
import de.techkev.kept.network.NativeHttp
import de.techkev.kept.server.ServerSettings
import de.techkev.kept.util.PluginRejection
import de.techkev.kept.util.jsObjectOf
import de.techkev.kept.util.respond
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gateway-Header und Client-Zertifikat der Serververbindung. Das Frontend liest die
 * aktiven Header für seine Anfragen; kept-http-bridge.js schickt API-Anfragen über
 * [performRequest], damit kein CORS-Preflight am Gateway scheitert.
 */
@CapacitorPlugin(name = "KeptConnectionHeaders")
class KeptConnectionHeadersPlugin : Plugin() {

    @PluginMethod
    fun getEnabledHeaders(call: PluginCall) {
        val server = ServerSettings.serverUrl(context)
        val headers = if (server == null) emptyMap() else ConnectionHeaders.enabledHeaderMap(context, server)
        call.resolve(jsObjectOf("headers" to JSONArray(headers.map { (name, value) ->
            JSONObject().put("name", name).put("value", value)
        })))
    }

    @PluginMethod
    fun getAllHeaders(call: PluginCall) = respond(call, TAG) {
        jsObjectOf("headers" to JSONArray(ConnectionHeaders.load(context).map {
            JSONObject().put("name", it.name).put("value", it.value).put("enabled", it.enabled)
        }))
    }

    @PluginMethod
    fun saveAllHeaders(call: PluginCall) = respond(call, TAG) {
        val array = call.getArray("headers") ?: JSONArray()
        val entries = (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let {
                ConnectionHeaders.Entry(it.optString("name").trim(), it.optString("value"), it.optBoolean("enabled", true))
            }
        }.filterNot { it.name.isBlank() && it.value.isBlank() }
        val problems = ConnectionHeaders.validate(entries)
        if (problems.isNotEmpty()) throw PluginRejection("Invalid connection headers.", "INVALID_HEADERS")
        ConnectionHeaders.saveAll(context, entries)
        null
    }

    @PluginMethod
    fun clearAllHeaders(call: PluginCall) {
        ConnectionHeaders.clear(context)
        call.resolve()
    }

    @PluginMethod
    fun getClientCertificate(call: PluginCall) {
        val origin = ServerSettings.serverUrl(context)?.let(ConnectionHeaders::origin)
        call.resolve(jsObjectOf("alias" to (ClientCertificates.alias(context, origin) ?: JSONObject.NULL), "origin" to (origin ?: JSONObject.NULL)))
    }

    @PluginMethod
    fun chooseClientCertificate(call: PluginCall) {
        val server = ServerSettings.serverUrl(context) ?: return call.reject("No server is configured.")
        val origin = ConnectionHeaders.origin(server) ?: return call.reject("No server is configured.")
        val uri = Uri.parse(server)
        ClientCertificates.choose(activity, uri.host, uri.port, ClientCertificates.alias(context, origin)) { alias ->
            if (alias != null) ClientCertificates.save(context, origin, alias)
            call.resolve(jsObjectOf("alias" to (alias ?: JSONObject.NULL)))
        }
    }

    @PluginMethod
    fun clearClientCertificate(call: PluginCall) {
        ServerSettings.serverUrl(context)?.let(ConnectionHeaders::origin)?.let { ClientCertificates.save(context, it, null) }
        call.resolve()
    }

    /** Führt eine API-Anfrage nativ aus (nur an den eingerichteten Server). */
    @PluginMethod
    fun performRequest(call: PluginCall) = respond(call, TAG) {
        val url = call.getString("url") ?: throw PluginRejection("url is required")
        val server = ServerSettings.serverUrl(context) ?: throw PluginRejection("No server is configured.")
        if (ConnectionHeaders.origin(url) != ConnectionHeaders.origin(server)) throw PluginRejection("Only requests to the Kept server are bridged.")
        val headers = call.getObject("headers")?.let { json ->
            json.keys().asSequence().associateWith { json.optString(it) }
        } ?: emptyMap()
        val body = call.getString("bodyBase64")?.takeIf { it.isNotEmpty() }?.let { Base64.decode(it, Base64.DEFAULT) }
        val timeout = (call.getInt("timeoutMs") ?: 60_000).coerceIn(1_000, 600_000)
        val response = NativeHttp.perform(context, url, call.getString("method") ?: "GET", headers, body, timeout)
        jsObjectOf(
            "status" to response.status,
            "statusText" to response.statusText,
            "url" to response.url,
            "headers" to JSObject().apply { response.headers.forEach { (name, value) -> put(name, value) } },
            "bodyBase64" to Base64.encodeToString(response.body, Base64.NO_WRAP)
        )
    }

    companion object {
        private const val TAG = "KeptConnectionHeaders"
    }
}
