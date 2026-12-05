package de.techkev.kept.widget

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.techkev.kept.MainActivity
import de.techkev.kept.R
import de.techkev.kept.workspace.WorkspaceEvents
import de.techkev.kept.workspace.WorkspaceStore
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Neuzeichnen und Abgleich aller Widgets. */
object WidgetUpdates : WorkspaceEvents.Listener {
    private const val PERIODIC_WORK = "kept-widget-refresh"
    private const val ONE_SHOT_WORK = "kept-widget-refresh-now"

    fun register() = WorkspaceEvents.register(this)

    override fun onSnapshotPublished(context: Context, active: WorkspaceStore.Active) = redrawAll(context)

    override fun onWorkspaceSwitched(context: Context, previous: WorkspaceStore.Active?, current: WorkspaceStore.Active) {
        redrawAll(context)
        schedule(context)
    }

    /** Alle Widgets mit den vorhandenen Daten neu zeichnen (ohne Netzwerk). */
    fun redrawAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val listIds = manager.getAppWidgetIds(ComponentName(context, ListWidgetProvider::class.java))
        val singleIds = manager.getAppWidgetIds(ComponentName(context, SingleNoteWidgetProvider::class.java))
        listIds.forEach { ListWidgetProvider.update(context, manager, it) }
        singleIds.forEach { SingleNoteWidgetProvider.update(context, manager, it) }
        if (listIds.isNotEmpty()) manager.notifyAppWidgetViewDataChanged(listIds, R.id.widget_list)
        if (singleIds.isNotEmpty()) manager.notifyAppWidgetViewDataChanged(singleIds, R.id.single_list)
    }

    fun hasWidgets(context: Context): Boolean {
        val manager = AppWidgetManager.getInstance(context)
        return manager.getAppWidgetIds(ComponentName(context, ListWidgetProvider::class.java)).isNotEmpty() ||
            manager.getAppWidgetIds(ComponentName(context, SingleNoteWidgetProvider::class.java)).isNotEmpty()
    }

    /** Sofortiger Abgleich mit dem Server (Server-Modus), danach Neuzeichnen. */
    fun refreshNow(context: Context) {
        redrawAll(context)
        WorkManager.getInstance(context).enqueueUniqueWork(
            ONE_SHOT_WORK, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<WidgetRefreshWorker>().build()
        )
    }

    /** Regelmäßiger Abgleich, solange es Widgets gibt. */
    fun schedule(context: Context) {
        val work = WorkManager.getInstance(context)
        if (!hasWidgets(context)) {
            work.cancelUniqueWork(PERIODIC_WORK)
            return
        }
        work.enqueueUniquePeriodicWork(
            PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<WidgetRefreshWorker>(30, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
        )
    }

    // ---------------------------------------------------------------------
    // PendingIntents
    // ---------------------------------------------------------------------

    fun openAppIntent(context: Context, uri: android.net.Uri?, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = uri
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun refreshIntent(context: Context, requestCode: Int): PendingIntent = PendingIntent.getBroadcast(
        context, requestCode,
        Intent(context, WidgetRefreshReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** Vorlage für Klicks in Widget-Listen; die Zeilen ergänzen Aktion und Notiz. */
    fun itemTemplate(context: Context, requestCode: Int): PendingIntent = PendingIntent.getActivity(
        context, requestCode,
        Intent(context, WidgetActionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    )

    fun openFillIn(noteId: Long, workspaceId: String?, generation: String?) = Intent()
        .putExtra(WidgetActionActivity.EXTRA_ACTION, WidgetActionActivity.ACTION_OPEN)
        .putExtra(WidgetActionActivity.EXTRA_NOTE_ID, noteId)
        .putExtra(WidgetActionActivity.EXTRA_WORKSPACE, workspaceId)
        .putExtra(WidgetActionActivity.EXTRA_GENERATION, generation)

    fun toggleFillIn(syncId: String, checkboxId: Long, done: Boolean, workspaceId: String, generation: String) = Intent()
        .putExtra(WidgetActionActivity.EXTRA_ACTION, WidgetActionActivity.ACTION_TOGGLE)
        .putExtra(WidgetActionActivity.EXTRA_SYNC_ID, syncId)
        .putExtra(WidgetActionActivity.EXTRA_CHECKBOX, checkboxId)
        .putExtra(WidgetActionActivity.EXTRA_DONE, done)
        .putExtra(WidgetActionActivity.EXTRA_WORKSPACE, workspaceId)
        .putExtra(WidgetActionActivity.EXTRA_GENERATION, generation)
}

/**
 * Unsichtbare Zwischen-Activity für Klicks in Widget-Listen: öffnet eine Notiz
 * oder hakt einen Checklisten-Eintrag ab (als Aktion checklist.set).
 */
class WidgetActionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val extras = intent
        when (extras.getStringExtra(EXTRA_ACTION)) {
            ACTION_OPEN -> {
                val noteId = extras.getLongExtra(EXTRA_NOTE_ID, 0)
                if (noteId > 0) {
                    val uri = WidgetIntents.openNoteUri(noteId, extras.getStringExtra(EXTRA_WORKSPACE), extras.getStringExtra(EXTRA_GENERATION))
                    startActivity(Intent(this, MainActivity::class.java).apply {
                        action = Intent.ACTION_VIEW
                        data = uri
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    })
                }
            }
            ACTION_TOGGLE -> toggle(
                extras.getStringExtra(EXTRA_SYNC_ID),
                extras.getLongExtra(EXTRA_CHECKBOX, -1),
                extras.getBooleanExtra(EXTRA_DONE, false),
                extras.getStringExtra(EXTRA_WORKSPACE),
                extras.getStringExtra(EXTRA_GENERATION)
            )
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun toggle(syncId: String?, checkboxId: Long, done: Boolean, workspaceId: String?, generation: String?) {
        if (syncId.isNullOrBlank() || checkboxId < 0 || workspaceId == null || generation == null) return
        val store = WorkspaceStore.get(this)
        val active = store.active() ?: return
        if (active.id != workspaceId || active.generation != generation) return
        store.enqueue(
            workspaceId = workspaceId,
            generation = generation,
            kind = "checklist.set",
            targetSyncId = syncId,
            payload = JSONObject().put("checkboxId", checkboxId).put("done", done),
            baseRevision = store.snapshotRevision(workspaceId, generation)
        )
        WorkspaceEvents.actionsQueued(this)
        WidgetUpdates.redrawAll(this)
    }

    companion object {
        const val EXTRA_ACTION = "action"
        const val EXTRA_NOTE_ID = "noteId"
        const val EXTRA_SYNC_ID = "syncId"
        const val EXTRA_CHECKBOX = "checkboxId"
        const val EXTRA_DONE = "done"
        const val EXTRA_WORKSPACE = "workspaceId"
        const val EXTRA_GENERATION = "generation"
        const val ACTION_OPEN = "open"
        const val ACTION_TOGGLE = "toggle"
    }
}

class WidgetRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = WidgetUpdates.refreshNow(context.applicationContext)
}

/** Holt im Server-Modus frische Notizen für die Widgets. */
class WidgetRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        WidgetRepository.refreshFromServer(applicationContext)
        WidgetUpdates.redrawAll(applicationContext)
        return Result.success()
    }
}
