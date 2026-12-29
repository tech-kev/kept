package de.techkev.kept.wear

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.techkev.kept.notifications.DebugLog
import de.techkev.kept.workspace.WorkspaceEvents
import de.techkev.kept.workspace.WorkspaceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Verbindung zur Uhr, austauschbar für Tests (echt: [DataLayerWatchLink]). */
interface WatchLink {
    /** Gibt es eine gekoppelte Uhr mit der Kept-App? */
    suspend fun hasWatch(): Boolean

    /** Alle Aktionen, die gerade von der Uhr anliegen (id → JSON). */
    suspend fun outbox(): Map<String, JSONObject>

    suspend fun publish(state: WearState, notes: ByteArray)
}

/** Merkt sich, was die Uhr zuletzt bekommen hat und welche ihrer Aktionen erledigt sind. */
class WearLedger(private val folder: File) {
    data class Content(val status: PhoneStatus?, val done: List<String>, val rejected: Map<String, String>, val notes: List<WearNote>)

    private val file get() = File(folder, "ledger.json")

    fun read(): Content {
        val json = runCatching { JSONObject(file.readText()) }.getOrNull()
            ?: return Content(null, emptyList(), emptyMap(), emptyList())
        val state = WearState.fromJson(json.optJSONObject("state") ?: JSONObject())
        val notes = json.optJSONArray("notes") ?: JSONArray()
        return Content(
            if (json.optBoolean("published")) state.status else null, state.done, state.rejected,
            (0 until notes.length()).mapNotNull { notes.optJSONObject(it)?.let(WearNote::fromJson) }
        )
    }

    fun write(content: Content) {
        folder.mkdirs()
        val state = WearState(content.status ?: PhoneStatus.OK, 0, content.done, content.rejected)
        val json = JSONObject().put("published", content.status != null).put("state", state.toJson())
            .put("notes", JSONArray().apply { content.notes.forEach { put(it.toJson()) } })
        val temp = File(folder, "ledger.json.tmp")
        temp.writeText(json.toString())
        if (!temp.renameTo(file)) {
            file.delete()
            check(temp.renameTo(file)) { "Could not write ledger" }
        }
    }
}

/** Führt Aktionen der Uhr aus und veröffentlicht den Notizstand; ohne Android-Abhängigkeit testbar. */
class WearSync(
    private val link: WatchLink,
    private val ledger: WearLedger,
    private val backend: () -> WearBackend?,
    private val watchAppVersion: Long = 0,
    private val now: () -> Long = System::currentTimeMillis
) {
    /**
     * [force]: Die Uhr hat ausdrücklich gefragt, sie bekommt auf jeden Fall eine Antwort.
     * Liefert false, wenn etwas liegen blieb und es später noch einmal versucht werden soll.
     */
    suspend fun run(force: Boolean): Boolean {
        val outbox = link.outbox()
        val before = ledger.read()
        val handled = before.done.toSet() + before.rejected.keys
        val waiting = outbox.filterKeys { it !in handled }
        if (!force && waiting.isEmpty() && !link.hasWatch()) return true

        val done = before.done.toMutableList()
        val rejected = LinkedHashMap(before.rejected)
        val backend = backend()
        var status = if (backend == null) PhoneStatus.SIGNED_OUT else PhoneStatus.OK

        val actions = waiting.mapNotNull { (id, json) ->
            WearAction.fromJson(json)?.takeIf { it.id == id } ?: run {
                rejected[id] = "unsupported action"
                null
            }
        }.sortedBy { it.createdAtMs }

        if (backend != null) for (action in actions) {
            when (val result = backend.apply(action)) {
                WearBackend.Result.Done -> done += action.id
                is WearBackend.Result.Rejected -> rejected[action.id] = result.reason
                is WearBackend.Result.Retry -> status = result.status
            }
            // Reihenfolge wahren: Was danach kommt, wartet mit.
            if (status != PhoneStatus.OK) break
            // Nach jeder Aktion festhalten, damit ein Abbruch nichts doppelt ausführt. Ohne Status:
            // Die Uhr weiß davon noch nichts, der nächste Lauf muss auf jeden Fall veröffentlichen.
            ledger.write(before.copy(status = null, done = done.takeLast(KEEP), rejected = rejected.newest()))
        }

        var notes = before.notes
        if (backend != null && status == PhoneStatus.OK) {
            when (val loaded = backend.load(before.notes)) {
                is WearBackend.Loaded.Notes -> notes = loaded.notes
                is WearBackend.Loaded.Failed -> status = loaded.status
            }
        }
        // Abgemeldet: nichts vom Konto auf der Uhr zurücklassen.
        if (status == PhoneStatus.SIGNED_OUT) notes = emptyList()

        val after = WearLedger.Content(status, done.takeLast(KEEP), rejected.newest(), notes)
        if (force || after != before) {
            link.publish(WearState(status, now(), after.done, after.rejected, watchAppVersion), WearProtocol.encodeNotes(notes))
        }
        ledger.write(after)
        return status != PhoneStatus.OFFLINE
    }

    private fun Map<String, String>.newest(): Map<String, String> = entries.toList().takeLast(KEEP).associate { it.key to it.value }

    companion object {
        /** So viele erledigte Aktionen bleiben vermerkt. */
        const val KEEP = 200
    }
}

/** Einstieg für den Rest der App. */
object WearBridge : WorkspaceEvents.Listener {
    private const val WORK = "kept-wear-sync"
    private val mutex = Mutex()

    fun register() = WorkspaceEvents.register(this)

    // Notizen in der offenen App geändert oder Konto gewechselt: kurz sammeln, dann zur Uhr.
    override fun onSnapshotPublished(context: Context, active: WorkspaceStore.Active) = schedule(context)

    override fun onWorkspaceSwitched(context: Context, previous: WorkspaceStore.Active?, current: WorkspaceStore.Active) = schedule(context)

    suspend fun sync(context: Context, force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        mutex.withLock {
            try {
                WearSync(WatchLinks.create(app), WearLedger(File(app.filesDir, "wear")), { WearBackend.of(app) }, WatchAppUpdate.version(app)).run(force)
            } catch (error: WatchUnavailableException) {
                true
            } catch (error: java.io.IOException) {
                DebugLog.add(app, "wear sync: ${error.message}")
                false
            }
        }
    }

    /** Im Hintergrund abgleichen, sobald Netz da ist. Ohne Uhr endet der Auftrag sofort. */
    fun schedule(context: Context, delaySeconds: Long = 5) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<WearSyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
        )
    }
}

class WearSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    // Höchstens ein paar Versuche; danach holt es der 15-Minuten-Abgleich oder die Uhr selbst nach.
    override suspend fun doWork(): Result =
        if (WearBridge.sync(applicationContext) || runAttemptCount >= 6) Result.success() else Result.retry()
}
