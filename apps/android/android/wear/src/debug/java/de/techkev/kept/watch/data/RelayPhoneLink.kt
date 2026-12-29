package de.techkev.kept.watch.data

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import de.techkev.kept.wear.WearAction
import de.techkev.kept.wear.WearProtocol
import de.techkev.kept.wear.WearState
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import kotlin.concurrent.thread

/** Nur Debug: spricht mit scripts/wear-relay.mjs statt mit der Data Layer. */
class RelayPhoneLink(private val relay: String) : PhoneLink {
    override suspend fun send(action: WearAction) {
        call("PUT", "/watch/item?path=${WearProtocol.outboxPath(action.id)}", action.toJson().toString())
    }

    override suspend fun sentIds(): Set<String> =
        JSONObject(call("GET", "/watch/own")).keys().asSequence().map { it.substringAfterLast('/') }.toSet()

    override suspend fun remove(ids: Collection<String>) =
        ids.forEach { call("DELETE", "/watch/item?path=${WearProtocol.outboxPath(it)}") }

    override suspend fun snapshot(knownPublishedAtMs: Long): PhoneLink.Snapshot? {
        val item = JSONObject(call("GET", "/watch/seen")).optString(WearProtocol.PATH_STATE).ifBlank { return null }
        val json = JSONObject(item)
        return PhoneLink.Snapshot(
            WearState.fromJson(json.getJSONObject("state")),
            WearProtocol.decodeNotes(Base64.getDecoder().decode(json.getString("notes")))
        )
    }

    override suspend fun requestRefresh(): PhoneLink.Reach =
        if (JSONObject(call("POST", "/watch/message")).getBoolean("delivered")) PhoneLink.Reach.OK else PhoneLink.Reach.NO_PHONE

    private fun call(method: String, path: String, body: String? = null): String {
        val connection = URL(relay + path).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.readTimeout = 30_000
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        if (connection.responseCode != 200) throw IOException("relay ${connection.responseCode}")
        return connection.inputStream.bufferedReader().use { it.readText() }
    }

    fun awaitEvents(): Int = JSONArray(call("GET", "/watch/events")).length()
}

/** Schaltet die Testverbindung ein, wenn files/relay.txt eine Adresse enthält. */
class RelaySetup : ContentProvider() {
    override fun onCreate(): Boolean {
        val context = context!!.applicationContext
        val relay = File(context.filesDir, "relay.txt").takeIf { it.isFile }?.readText()?.trim()?.ifBlank { null } ?: return true
        WatchRepository.linkOverride = { RelayPhoneLink(relay) }
        thread(isDaemon = true) {
            var missed = true
            while (true) {
                try {
                    if (missed || RelayPhoneLink(relay).awaitEvents() > 0) runBlocking { WatchRepository.get(context).receive() }
                    missed = false
                } catch (_: IOException) {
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
