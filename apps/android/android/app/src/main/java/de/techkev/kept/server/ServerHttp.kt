package de.techkev.kept.server

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTP-Zugriffe der nativen Seite auf den Kept-Server.
 * Hier hängen sich später Verbindungs-Header und Client-Zertifikate ein,
 * damit alle nativen Anfragen dieselben Zugangsdaten nutzen.
 */
object ServerHttp {
    const val TIMEOUT_MS = 10_000

    class Response(val code: Int, val body: String) {
        val ok: Boolean get() = code in 200..299
    }

    /** Hook für Header und Client-Zertifikate (siehe network/). */
    fun interface Customizer {
        fun apply(context: Context, connection: HttpURLConnection)
    }

    @Volatile
    var customizer: Customizer? = null

    fun open(context: Context, url: String, method: String = "GET"): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("Accept", "application/json")
        customizer?.apply(context.applicationContext, connection)
        return connection
    }

    @Throws(IOException::class)
    fun request(
        context: Context,
        url: String,
        method: String = "GET",
        jsonBody: String? = null,
        headers: Map<String, String> = emptyMap(),
        configure: (HttpURLConnection) -> Unit = {}
    ): Response {
        val connection = open(context, url, method)
        try {
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            configure(connection)
            if (jsonBody != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(jsonBody.toByteArray()) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return Response(code, body)
        } finally {
            connection.disconnect()
        }
    }
}
