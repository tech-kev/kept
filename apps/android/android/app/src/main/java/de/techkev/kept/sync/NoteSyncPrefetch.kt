package de.techkev.kept.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.techkev.kept.notifications.DebugLog
import de.techkev.kept.reminders.ServerReminderSync
import de.techkev.kept.server.ServerHttp
import de.techkev.kept.wear.WearBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Notiz-Änderungen im Hintergrund vorab holen (SOF-168).
 *
 * Der Notizbestand liegt in der IndexedDB der WebView, die native Seite kann ihn
 * nicht selbst fortschreiben. Ein WorkManager-Job holt deshalb beim Verlassen der
 * App und danach alle 15 Minuten (das Minimum von Android) GET /api/sync/changes
 * ab dem Stand, den das Frontend zuletzt gemeldet hat, und legt die Antworten
 * unverändert ab. Beim nächsten Öffnen übernimmt das Frontend sie über denselben
 * Weg wie einen Abruf aus dem Netz, nur ohne darauf zu warten
 * (`src/app/utils/native-sync-prefetch.ts`, `OfflineSyncService.pullChanges`).
 *
 * Die Seiten bilden eine Kette: Seite n beginnt beim Cursor, mit dem Seite n-1
 * endet, die erste beim gemeldeten Stand des Frontends. Passt etwas nicht
 * zusammen (anderes Konto, anderer Server, Bestand neu geladen), wird verworfen.
 */
object NoteSyncPrefetch {
    private const val PERIODIC_WORK = "kept-note-prefetch"
    private const val ONE_TIME_WORK = "kept-note-prefetch-now"
    const val PAGE_LIMIT = 500
    /** Höchstens so viele Seiten vorhalten; den Rest holt das Frontend selbst. */
    const val MAX_PAGES = 20

    private val LOCK = Any()
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Stand, den das Frontend zuletzt gemeldet hat. */
    data class Base(val server: String, val partition: String, val tokenHash: String, val cursor: Long)

    /** Eine abgelegte Antwort von /api/sync/changes, abgefragt ab [from]. */
    class Page(val from: Long, val response: JSONObject) {
        val to: Long get() = response.optLong("cursor", from)
    }

    class State(var base: Base? = null, val pages: MutableList<Page> = mutableListOf())

    fun tokenHash(token: String): String =
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }

    // ---------------------------------------------------------------------
    // Kette (ohne Android, siehe NoteSyncPrefetchTest)
    // ---------------------------------------------------------------------

    /** Neuer Stand des Frontends: übernommene Seiten fallen weg, bei anderem Konto alle. */
    fun applyReport(state: State, base: Base) {
        val previous = state.base
        state.base = base
        if (previous == null || previous.server != base.server || previous.partition != base.partition ||
            previous.tokenHash != base.tokenHash) {
            state.pages.clear()
            return
        }
        // Übernommen, oder der Stand liegt mitten in der Seite (nach einem neuen Bootstrap).
        state.pages.removeAll { it.from < base.cursor }
        if (state.pages.firstOrNull()?.from?.let { it != base.cursor } == true) state.pages.clear()
    }

    /** Cursor, ab dem der Job weiterholt. */
    fun nextCursor(state: State): Long? = state.base?.let { base -> state.pages.lastOrNull()?.to ?: base.cursor }

    /** Hängt eine Antwort an, wenn sie an die Kette anschließt und der Stand derselbe ist. */
    fun append(state: State, base: Base, from: Long, response: JSONObject): Boolean {
        if (state.base != base || nextCursor(state) != from || state.pages.size >= MAX_PAGES) return false
        state.pages.add(Page(from, response))
        return true
    }

    /** Die Seiten ab [cursor], wenn sie zum Konto passen. */
    fun pagesFrom(state: State, partition: String, tokenHash: String, cursor: Long): List<Page> {
        val base = state.base ?: return emptyList()
        if (base.partition != partition || base.tokenHash != tokenHash) return emptyList()
        val start = state.pages.indexOfFirst { it.from == cursor }
        if (start < 0) return emptyList()
        val chain = mutableListOf<Page>()
        for (page in state.pages.drop(start)) {
            if (chain.isNotEmpty() && chain.last().to != page.from) break
            chain.add(page)
        }
        return chain
    }

    // ---------------------------------------------------------------------
    // Ablage unter files/sync-prefetch/state.json
    // ---------------------------------------------------------------------

    private fun file(context: Context) = File(context.applicationContext.filesDir, "sync-prefetch/state.json")

    fun <T> transaction(context: Context, body: (State) -> T): T = synchronized(LOCK) {
        val target = file(context)
        val state = runCatching { decode(JSONObject(target.readText())) }.getOrNull() ?: State()
        val before = encode(state).toString()
        val result = body(state)
        val after = encode(state).toString()
        if (after != before) {
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, "${target.name}.tmp")
            temp.writeText(after)
            if (!temp.renameTo(target)) {
                target.delete()
                temp.renameTo(target)
            }
        }
        result
    }

    internal fun encode(state: State): JSONObject = JSONObject().apply {
        state.base?.let {
            put("base", JSONObject().put("server", it.server).put("partition", it.partition)
                .put("tokenHash", it.tokenHash).put("cursor", it.cursor))
        }
        put("pages", JSONArray().apply { state.pages.forEach { put(JSONObject().put("from", it.from).put("response", it.response)) } })
    }

    internal fun decode(json: JSONObject): State {
        val base = json.optJSONObject("base")?.let {
            Base(it.getString("server"), it.getString("partition"), it.getString("tokenHash"), it.getLong("cursor"))
        }
        val pages = mutableListOf<Page>()
        json.optJSONArray("pages")?.let { array ->
            for (i in 0 until array.length()) array.optJSONObject(i)?.let { pages.add(Page(it.getLong("from"), it.getJSONObject("response"))) }
        }
        return State(base, pages)
    }

    // ---------------------------------------------------------------------
    // Frontend und Job
    // ---------------------------------------------------------------------

    /** Vom Frontend nach jedem Abgleich: so weit ist der Bestand auf dem Gerät. */
    fun report(context: Context, partition: String, tokenHash: String, cursor: Long) {
        val session = ServerReminderSync.session(context)
        if (session == null) {
            stop(context)
            return
        }
        transaction(context) { applyReport(it, Base(session.url, partition, tokenHash, cursor)) }
        schedule(context)
    }

    fun take(context: Context, partition: String, tokenHash: String, cursor: Long): List<Page> =
        transaction(context) { pagesFrom(it, partition, tokenHash, cursor) }

    /** Nach jeder Übernahme des Tokens: einrichten oder ohne Sitzung beenden. */
    fun onSessionChanged(context: Context, syncImmediately: Boolean) {
        if (ServerReminderSync.session(context) == null) {
            stop(context)
            return
        }
        if (transaction(context) { it.base } == null) return
        schedule(context)
        if (syncImmediately) {
            val request = OneTimeWorkRequestBuilder<NoteSyncPrefetchWorker>().setConstraints(network).build()
            WorkManager.getInstance(context).enqueueUniqueWork(ONE_TIME_WORK, ExistingWorkPolicy.REPLACE, request)
        }
    }

    private fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<NoteSyncPrefetchWorker>(15, TimeUnit.MINUTES).setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Abgemeldet: Job beenden und abgelegte Änderungen löschen. */
    fun stop(context: Context) {
        val work = WorkManager.getInstance(context)
        work.cancelUniqueWork(PERIODIC_WORK)
        work.cancelUniqueWork(ONE_TIME_WORK)
        synchronized(LOCK) { file(context).delete() }
    }

    /** Holt Seiten, bis der Server nichts mehr hat oder [MAX_PAGES] erreicht ist. */
    @Throws(IOException::class)
    internal fun fetch(context: Context): Boolean {
        val session = ServerReminderSync.session(context) ?: return true
        val hash = tokenHash(session.token)
        repeat(MAX_PAGES) {
            val (base, from) = transaction(context) { state ->
                val base = state.base
                if (base == null || base.server != session.url || base.tokenHash != hash || state.pages.size >= MAX_PAGES) null
                else base to nextCursor(state)!!
            } ?: return true
            val response = ServerHttp.request(
                context,
                "${session.url}/api/sync/changes?cursor=$from&limit=$PAGE_LIMIT&protocolVersion=2&notePositions=1",
                headers = mapOf("Authorization" to "Bearer ${session.token}")
            )
            // Abgemeldet oder Token abgelaufen: das Frontend meldet die neue Sitzung.
            if (response.code == 401 || response.code == 403) return true
            if (!response.ok) return false
            val json = runCatching { JSONObject(response.body) }.getOrNull() ?: return false
            val changes = json.optJSONArray("changes")
            if ((changes == null || changes.length() == 0) && json.optLong("cursor", from) == from) return true
            if (!transaction(context) { append(it, base, from, json) }) return true
            if (!json.optBoolean("hasMore")) return true
        }
        return true
    }
}

class NoteSyncPrefetchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val fetched = NoteSyncPrefetch.fetch(applicationContext)
            // Bei der Gelegenheit auch die Uhr auf Stand bringen (ohne Uhr ein kurzer Leerlauf).
            WearBridge.sync(applicationContext)
            if (fetched) Result.success() else Result.retry()
        } catch (error: IOException) {
            DebugLog.add(applicationContext, "note prefetch: ${error.message}")
            Result.retry()
        }
    }
}
