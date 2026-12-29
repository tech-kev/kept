package de.techkev.kept.wear

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import de.techkev.kept.server.ServerHttp
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import kotlin.concurrent.thread

/** Nur Debug: spricht mit scripts/wear-relay.mjs statt mit der Data Layer. */
class RelayWatchLink(private val context: Context, private val relay: String) : WatchLink {
    override suspend fun hasWatch() = true

    override suspend fun outbox(): Map<String, JSONObject> {
        val items = JSONObject(ServerHttp.request(context, "$relay/phone/seen").body)
        return items.keys().asSequence().filter { it.startsWith(WearProtocol.PATH_OUTBOX + "/") }
            .associate { it.substringAfterLast('/') to JSONObject(items.getString(it)) }
    }

    override suspend fun publish(state: WearState, notes: ByteArray) {
        val body = JSONObject().put("state", state.toJson()).put("notes", Base64.getEncoder().encodeToString(notes)).toString()
        val response = ServerHttp.request(context, "$relay/phone/item?path=${WearProtocol.PATH_STATE}", "PUT", body)
        if (!response.ok) throw java.io.IOException("relay ${response.code}")
    }
}

/** Schaltet die Testverbindung ein, wenn files/relay.txt eine Adresse enthält. */
class RelaySetup : ContentProvider() {
    override fun onCreate(): Boolean {
        val context = context!!.applicationContext
        val relay = File(context.filesDir, "relay.txt").takeIf { it.isFile }?.readText()?.trim()?.ifBlank { null } ?: return true
        WatchLinks.override = { RelayWatchLink(it, relay) }
        thread(isDaemon = true) {
            var missed = true
            while (true) {
                try {
                    // Nach einer Unterbrechung (App eingefroren, Relay neu) nachholen, was liegt.
                    if (missed) runBlocking { WearBridge.sync(context) }
                    missed = false
                    val connection = URL("$relay/phone/events").openConnection() as HttpURLConnection
                    connection.readTimeout = 30_000
                    val events = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
                    val kinds = (0 until events.length()).map { events.getString(it) }
                    if (kinds.isEmpty()) continue
                    // Wie WearBridgeService.
                    val finished = runBlocking { WearBridge.sync(context, force = "message" in kinds) }
                    if (!finished) WearBridge.schedule(context, delaySeconds = 10)
                } catch (_: java.io.IOException) {
                    missed = true
                    Thread.sleep(1_000)
                }
            }
        }
        return true
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}
