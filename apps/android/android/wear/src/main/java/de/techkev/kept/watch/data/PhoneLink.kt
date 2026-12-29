package de.techkev.kept.watch.data

import android.content.Context
import android.net.Uri
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import de.techkev.kept.wear.WearAction
import de.techkev.kept.wear.WearNote
import de.techkev.kept.wear.WearProtocol
import de.techkev.kept.wear.WearState
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Verbindung zum Handy, austauschbar für Tests (echt: [DataLayerPhoneLink]). */
interface PhoneLink {
    enum class Reach { OK, NO_PHONE, NO_APP }

    data class Snapshot(val state: WearState, val notes: List<WearNote>?)

    suspend fun send(action: WearAction)

    /** ids der Aktionen, die schon zur Zustellung bereitliegen. */
    suspend fun sentIds(): Set<String>

    suspend fun remove(ids: Collection<String>)

    /**
     * Letzter Stand vom Handy, null wenn es nie einen gab. Ist er nicht neuer als
     * [knownPublishedAtMs], bleiben die Notizen ungelesen.
     */
    suspend fun snapshot(knownPublishedAtMs: Long): Snapshot?

    /** Bittet das Handy um frische Notizen. */
    suspend fun requestRefresh(): Reach
}

/** Alle Aufrufe blockieren und gehören auf einen Hintergrund-Thread. */
class DataLayerPhoneLink(private val context: Context) : PhoneLink {
    private val data get() = Wearable.getDataClient(context)

    override suspend fun send(action: WearAction) {
        val request = PutDataMapRequest.create(WearProtocol.outboxPath(action.id)).apply {
            dataMap.putString(WearProtocol.KEY_JSON, action.toJson().toString())
        }.asPutDataRequest().setUrgent()
        await(data.putDataItem(request))
    }

    override suspend fun sentIds(): Set<String> {
        val buffer = await(data.getDataItems(wearUri(WearProtocol.PATH_OUTBOX + "/"), DataClient.FILTER_PREFIX))
        try {
            return buffer.mapNotNullTo(HashSet()) { it.uri.lastPathSegment }
        } finally {
            buffer.release()
        }
    }

    override suspend fun remove(ids: Collection<String>) {
        ids.forEach { await(data.deleteDataItems(wearUri(WearProtocol.outboxPath(it)))) }
    }

    override suspend fun snapshot(knownPublishedAtMs: Long): PhoneLink.Snapshot? {
        val buffer = await(data.getDataItems(wearUri(WearProtocol.PATH_STATE)))
        try {
            // Nach einem Handywechsel kann es zwei Stände geben, der neueste gilt.
            val (state, asset) = buffer.mapNotNull { item ->
                val map = DataMapItem.fromDataItem(item).dataMap
                val json = runCatching { JSONObject(map.getString(WearProtocol.KEY_JSON).orEmpty()) }.getOrNull()
                json?.let { WearState.fromJson(it) to map.getAsset(WearProtocol.KEY_NOTES) }
            }.maxByOrNull { it.first.publishedAtMs } ?: return null
            if (state.publishedAtMs == knownPublishedAtMs) return PhoneLink.Snapshot(state, null)
            return PhoneLink.Snapshot(state, asset?.let(::readNotes))
        } finally {
            buffer.release()
        }
    }

    private fun readNotes(asset: Asset): List<WearNote>? = runCatching {
        await(data.getFdForAsset(asset)).inputStream.use { WearProtocol.decodeNotes(it.readBytes()) }
    }.getOrNull()

    override suspend fun requestRefresh(): PhoneLink.Reach {
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        return sendToPhone(WearProtocol.PATH_REFRESH, installed.toString().toByteArray())
    }

    /** Bittet das Handy um die Uhr-App, die es mitbringt; sie kommt über [updateApk]. */
    fun requestUpdate(): PhoneLink.Reach = sendToPhone(WearProtocol.PATH_UPDATE, ByteArray(0))

    /** APK der Version [version], null solange sie nicht (ganz) angekommen ist. */
    fun updateApk(version: Long): InputStream? {
        val buffer = await(data.getDataItems(wearUri(WearProtocol.PATH_UPDATE)))
        try {
            val asset = buffer.map { DataMapItem.fromDataItem(it).dataMap }
                .firstOrNull { it.getLong(WearProtocol.KEY_VERSION) == version }?.getAsset(WearProtocol.KEY_APK) ?: return null
            return await(data.getFdForAsset(asset)).inputStream
        } finally {
            buffer.release()
        }
    }

    private fun sendToPhone(path: String, body: ByteArray): PhoneLink.Reach {
        val phones = await(
            Wearable.getCapabilityClient(context).getCapability(WearProtocol.CAPABILITY_PHONE, CapabilityClient.FILTER_REACHABLE)
        ).nodes
        if (phones.isEmpty()) {
            val connected = await(Wearable.getNodeClient(context).connectedNodes)
            return if (connected.isEmpty()) PhoneLink.Reach.NO_PHONE else PhoneLink.Reach.NO_APP
        }
        val phone = phones.firstOrNull { it.isNearby } ?: phones.first()
        await(Wearable.getMessageClient(context).sendMessage(phone.id, path, body))
        return PhoneLink.Reach.OK
    }

    private fun wearUri(path: String): Uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME).path(path).build()

    private fun <T> await(task: Task<T>): T = try {
        Tasks.await(task, TIMEOUT_SECONDS, TimeUnit.SECONDS)
    } catch (error: ExecutionException) {
        throw IOException(error.cause ?: error)
    } catch (error: TimeoutException) {
        throw IOException("Data Layer timeout", error)
    }

    companion object {
        private const val TIMEOUT_SECONDS = 15L
    }
}
