package de.techkev.kept.network

import android.content.Context
import de.techkev.kept.server.ServerHttp
import de.techkev.kept.server.ServerSettings
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection

/**
 * Anfragen der WebView, die nativ laufen müssen: API-Aufrufe über die HTTP-Bridge
 * (kept-http-bridge.js) und Bilder vom Server, wenn ein Gateway eigene Header verlangt.
 */
object NativeHttp {

    data class Response(
        val status: Int,
        val statusText: String,
        val headers: Map<String, String>,
        val body: ByteArray,
        val url: String
    )

    /**
     * Vorläufige Verbindungsoptionen während der Einrichtung, bevor sie gespeichert sind.
     * Gelten nur für Anfragen an [origin].
     */
    data class Draft(val origin: String, val headers: Map<String, String>, val certificateAlias: String?)

    @Volatile
    var draft: Draft? = null

    /** Hängt Gateway-Header und Client-Zertifikat an alle nativen Anfragen an den Server. */
    fun install(context: Context) {
        val app = context.applicationContext
        ServerHttp.customizer = ServerHttp.Customizer { _, connection ->
            val url = connection.url.toString()
            val current = draft?.takeIf { it.origin == ConnectionHeaders.origin(url) }
            val headers = current?.headers ?: ConnectionHeaders.enabledHeaderMap(app, url)
            headers.forEach { (name, value) ->
                if (connection.getRequestProperty(name) == null) connection.setRequestProperty(name, value)
            }
            if (current != null) {
                current.certificateAlias?.let { ClientCertificates.apply(app, connection, it) }
            } else {
                ClientCertificates.apply(app, connection)
            }
        }
    }

    /** true, wenn Anfragen an [url] wegen Gateway-Headern nativ laufen sollen. */
    fun needsBridge(context: Context, url: String): Boolean {
        val server = ServerSettings.serverUrl(context) ?: return false
        val origin = ConnectionHeaders.origin(url) ?: return false
        return origin == ConnectionHeaders.origin(server) && ConnectionHeaders.enabledHeaderMap(context, server).isNotEmpty()
    }

    fun perform(
        context: Context,
        url: String,
        method: String,
        headers: Map<String, String>,
        body: ByteArray?,
        timeoutMs: Int = 60_000
    ): Response {
        val connection = ServerHttp.open(context, url, method.uppercase())
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.setRequestProperty("Accept", headers.entries.firstOrNull { it.key.equals("accept", true) }?.value ?: "*/*")
            headers.forEach { (name, value) ->
                if (!name.equals("content-length", true) && !name.equals("host", true)) connection.setRequestProperty(name, value)
            }
            if (body != null && method.uppercase() !in setOf("GET", "HEAD")) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val bytes = stream?.use { input ->
                ByteArrayOutputStream().also { out -> input.copyTo(out, 64 * 1024) }.toByteArray()
            } ?: ByteArray(0)
            return Response(status, connection.responseMessage ?: "", responseHeaders(connection), bytes, connection.url.toString())
        } finally {
            connection.disconnect()
        }
    }

    private fun responseHeaders(connection: HttpURLConnection): Map<String, String> =
        connection.headerFields.orEmpty()
            .filterKeys { it != null }
            .mapKeys { it.key!!.lowercase() }
            .mapValues { it.value.joinToString(", ") }
}
