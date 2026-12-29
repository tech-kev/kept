package de.techkev.kept.watch.data

import android.content.Context
import android.util.Log
import de.techkev.kept.wear.WearAction
import de.techkev.kept.wear.WearNote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Notizstand der Uhr. Was auf der Uhr passiert, liegt zuerst auf ihrer Platte und
 * geht dann ans Handy; es übersteht also Neustart, leeren Akku und fehlende Verbindung.
 */
class WatchRepository(
    private val store: WatchStore,
    private val link: PhoneLink,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val now: () -> Long = System::currentTimeMillis
) {
    data class View(
        val data: WatchData = WatchData(),
        /** false, bis der gespeicherte Stand gelesen ist. */
        val loaded: Boolean = false,
        val refreshing: Boolean = false,
        /** null = noch nicht geprüft. */
        val reach: PhoneLink.Reach? = null
    )

    private val state = MutableStateFlow(View())
    val view: StateFlow<View> = state

    private val lock = Mutex()
    private var refreshJob: Job? = null
    private var refreshedAtMs = 0L

    /** App geöffnet oder wieder im Vordergrund. */
    fun open() {
        if (refreshJob?.isActive == true || now() - refreshedAtMs in 0 until REFRESH_PAUSE_MS) {
            scope.launch { quietly { receive() } }
        } else {
            refresh()
        }
    }

    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = scope.launch {
            load()
            state.value = state.value.copy(refreshing = true)
            try {
                quietly {
                    receive()
                    resend()
                }
                val before = state.value.data.publishedAtMs
                val reach = try {
                    link.requestRefresh()
                } catch (error: IOException) {
                    Log.w(TAG, "refresh failed", error)
                    PhoneLink.Reach.NO_PHONE
                }
                state.value = state.value.copy(reach = reach)
                if (reach == PhoneLink.Reach.OK) {
                    withTimeoutOrNull(ANSWER_MS) { state.first { it.data.publishedAtMs != before } }
                    refreshedAtMs = now()
                }
            } finally {
                state.value = state.value.copy(refreshing = false)
            }
        }
    }

    /** Übernimmt den letzten Stand vom Handy (auch aus dem [PhoneListenerService]). */
    suspend fun receive() {
        load()
        lock.withLock {
            val snapshot = link.snapshot(state.value.data.publishedAtMs) ?: return@withLock
            if (snapshot.state.publishedAtMs != state.value.data.publishedAtMs) {
                update(state.value.data.receive(snapshot.state, snapshot.notes))
                // Etwas Neues vom Handy: Es ist offensichtlich wieder da.
                state.value = state.value.copy(reach = PhoneLink.Reach.OK)
            }
        }
        cleanUp()
    }

    fun create(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        enqueue(WearAction.CreateNote(UUID.randomUUID().toString(), now(), trimmed))
    }

    fun setChecked(note: WearNote, itemId: Long, done: Boolean) =
        enqueue(WearAction.SetChecked(UUID.randomUUID().toString(), now(), note.id, note.syncId, itemId, done))

    /** Abgelehnte Notiz noch einmal schicken, als neue Aktion. */
    fun retry(id: String) {
        scope.launch {
            val failed = state.value.data.pending.firstOrNull { it.action.id == id }?.action as? WearAction.CreateNote ?: return@launch
            discardNow(id)
            enqueue(failed.copy(id = UUID.randomUUID().toString()))
        }
    }

    fun discard(id: String) {
        scope.launch { discardNow(id) }
    }

    private suspend fun discardNow(id: String) {
        lock.withLock { update(state.value.data.copy(pending = state.value.data.pending.filterNot { it.action.id == id })) }
        quietly { cleanUp() }
    }

    private fun enqueue(action: WearAction) {
        scope.launch {
            load()
            lock.withLock {
                update(state.value.data.copy(pending = state.value.data.pending + Pending(action, Pending.State.WAITING)))
            }
            quietly { link.send(action) }
        }
    }

    /** Aktionen, die es nie bis zur Data Layer geschafft haben. */
    private suspend fun resend() {
        val sent = link.sentIds()
        state.value.data.pending
            .filter { it.state == Pending.State.WAITING && it.action.id !in sent }
            .forEach { link.send(it.action) }
    }

    /** Quittierte Aktionen aus der Data Layer nehmen. */
    private suspend fun cleanUp() {
        val sent = link.sentIds()
        if (sent.isEmpty()) return
        lock.withLock {
            val waiting = state.value.data.pending.filter { it.state == Pending.State.WAITING }.mapTo(HashSet()) { it.action.id }
            link.remove(sent - waiting)
        }
    }

    private suspend fun load() = lock.withLock {
        if (!state.value.loaded) state.value = state.value.copy(data = store.read(), loaded = true)
    }

    private fun update(data: WatchData) {
        store.write(data)
        state.value = state.value.copy(data = data)
    }

    private inline fun quietly(body: () -> Unit) {
        try {
            body()
        } catch (error: IOException) {
            Log.w(TAG, "phone link failed", error)
        }
    }

    companion object {
        private const val TAG = "KeptWatch"
        /** Beim Zurückkehren in die App nicht jedes Mal neu fragen. */
        private const val REFRESH_PAUSE_MS = 15_000L
        /** So lange zeigt die Uhr „wird geholt“, dann bleibt der alte Stand stehen. */
        private const val ANSWER_MS = 30_000L

        /** Debug-Builds können hier eine Testverbindung einsetzen (siehe src/debug). */
        @Volatile
        var linkOverride: ((Context) -> PhoneLink)? = null

        @Volatile
        private var instance: WatchRepository? = null

        fun get(context: Context): WatchRepository = instance ?: synchronized(this) {
            val app = context.applicationContext
            instance ?: WatchRepository(
                WatchStore(File(app.filesDir, "watch.json")),
                linkOverride?.invoke(app) ?: DataLayerPhoneLink(app)
            ).also { instance = it }
        }
    }
}
