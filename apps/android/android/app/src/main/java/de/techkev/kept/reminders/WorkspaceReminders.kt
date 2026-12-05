package de.techkev.kept.reminders

import android.content.Context
import org.json.JSONArray

/** Platzhalter bis Etappe 2: Erinnerungsplanung des Arbeitsbereichs. */
object WorkspaceReminders {
    data class Skipped(val id: String, val reason: String)
    data class SyncResult(val exact: Boolean, val skipped: List<Skipped>)

    fun sync(context: Context, workspaceId: String, generation: String, reminders: JSONArray): SyncResult =
        SyncResult(true, emptyList())

    fun cancel(context: Context, workspaceId: String, generation: String, reminderSyncIds: List<String>?, dismissOnly: Boolean) {}

    fun suppressWorkspace(context: Context, workspaceId: String, generation: String) {}
}
