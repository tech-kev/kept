package de.techkev.kept.wear

import android.content.Context
import android.net.Uri
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Auf diesem Handy gibt es keine Wear-Unterstützung (keine Play Services, nie eine Uhr gekoppelt). */
class WatchUnavailableException(cause: Throwable) : Exception(cause)

/** Wear Data Layer der Google Play Services. */
class DataLayerWatchLink(private val context: Context) : WatchLink {

    override suspend fun hasWatch(): Boolean =
        await(Wearable.getCapabilityClient(context).getCapability(WearProtocol.CAPABILITY_WATCH, CapabilityClient.FILTER_ALL))
            .nodes.isNotEmpty()

    override suspend fun outbox(): Map<String, JSONObject> {
        val uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME).path(WearProtocol.PATH_OUTBOX + "/").build()
        val buffer = await(Wearable.getDataClient(context).getDataItems(uri, DataClient.FILTER_PREFIX))
        try {
            return buffer.mapNotNull { item ->
                val id = item.uri.lastPathSegment ?: return@mapNotNull null
                val json = DataMapItem.fromDataItem(item).dataMap.getString(WearProtocol.KEY_JSON).orEmpty()
                id to (runCatching { JSONObject(json) }.getOrNull() ?: JSONObject())
            }.toMap()
        } finally {
            buffer.release()
        }
    }

    override suspend fun publish(state: WearState, notes: ByteArray) {
        val request = PutDataMapRequest.create(WearProtocol.PATH_STATE).apply {
            dataMap.putString(WearProtocol.KEY_JSON, state.toJson().toString())
            dataMap.putAsset(WearProtocol.KEY_NOTES, Asset.createFromBytes(notes))
        }.asPutDataRequest().setUrgent()
        await(Wearable.getDataClient(context).putDataItem(request))
    }

    private fun <T> await(task: Task<T>): T = try {
        Tasks.await(task, TIMEOUT_SECONDS, TimeUnit.SECONDS)
    } catch (error: ExecutionException) {
        val cause = error.cause ?: error
        if (cause is ApiException && cause.statusCode == CommonStatusCodes.API_NOT_CONNECTED) throw WatchUnavailableException(cause)
        throw IOException(cause)
    } catch (error: TimeoutException) {
        throw IOException("Data Layer timeout", error)
    }

    companion object {
        private const val TIMEOUT_SECONDS = 15L
    }
}

/**
 * Wird von den Play Services geweckt, sobald die Uhr etwas schickt, auch wenn die
 * Handy-App geschlossen ist.
 */
class WearBridgeService : WearableListenerService() {

    override fun onDataChanged(events: DataEventBuffer) {
        // Gelöschte Einträge sind nur die Uhr, die nach der Quittung aufräumt.
        if (events.any { it.type == DataEvent.TYPE_CHANGED }) handle(force = false)
    }

    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            WearProtocol.PATH_REFRESH -> {
                handle(force = true)
                WatchAppUpdate.withdraw(applicationContext, String(event.data).toLongOrNull())
            }
            WearProtocol.PATH_UPDATE -> WatchAppUpdate.offer(applicationContext)
        }
    }

    /** Läuft auf dem Hintergrund-Thread des Dienstes; so lange hält ihn das System am Leben. */
    private fun handle(force: Boolean) {
        val finished = runBlocking { withTimeoutOrNull(LIMIT_MS) { WearBridge.sync(applicationContext, force) } }
        // Kein Netz (z. B. Handy im Ruhezustand): WorkManager versucht es weiter.
        if (finished != true) WearBridge.schedule(applicationContext, delaySeconds = 10)
    }

    companion object {
        private const val LIMIT_MS = 45_000L
    }
}
