package de.techkev.kept.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import de.techkev.kept.workspace.WorkspaceStore

/**
 * Was das Frontend nach einem Tipp im Widget tun soll: eine Notiz öffnen
 * (kept://note/<id>) oder eine neue anlegen (kept://note/new?type=plain|checklist|drawing).
 * Das Frontend holt den Wunsch über das Plugin KeptWidgetIntents ab.
 */
object WidgetIntents {
    const val TYPE_PLAIN = "plain"
    const val TYPE_CHECKLIST = "checklist"
    const val TYPE_DRAWING = "drawing"

    data class Target(val workspaceId: String?, val generation: String?)
    /** [reminder] = Erinnerungsdialog zur Notiz öffnen (Aktion „Erneut erinnern“). */
    data class PendingOpen(val noteId: Long, val target: Target, val reminder: Boolean = false)
    data class PendingCreate(val type: String, val target: Target)

    private const val PREFS = "kept_widget_intents"

    fun openNoteUri(noteId: Long, workspaceId: String?, generation: String?): Uri =
        Uri.parse("kept://note/$noteId").withTarget(workspaceId, generation)

    fun createNoteUri(type: String, workspaceId: String?, generation: String?): Uri =
        Uri.parse("kept://note/new").buildUpon().appendQueryParameter("type", type).build().withTarget(workspaceId, generation)

    private fun Uri.withTarget(workspaceId: String?, generation: String?): Uri = buildUpon().apply {
        workspaceId?.let { appendQueryParameter("workspace", it) }
        generation?.let { appendQueryParameter("generation", it) }
    }.build()

    /**
     * Merkt sich Öffnen- oder Anlegen-Wünsche aus einem kept://note-Link.
     * Der Link geht trotzdem an das Frontend weiter (Capacitor appUrlOpen).
     */
    fun capture(context: Context, intent: Intent) {
        val data = intent.data ?: return
        if (data.scheme != "kept" || data.host != "note") return
        val active = WorkspaceStore.get(context).active()
        val target = Target(
            data.getQueryParameter("workspace")?.takeIf { it.isNotBlank() } ?: active?.id,
            data.getQueryParameter("generation")?.takeIf { it.isNotBlank() } ?: active?.generation
        )
        if (data.lastPathSegment == "new") {
            val type = data.getQueryParameter("type")?.takeIf { it in setOf(TYPE_PLAIN, TYPE_CHECKLIST, TYPE_DRAWING) } ?: return
            prefs(context).edit()
                .putString("create_type", type)
                .putString("create_workspace", target.workspaceId)
                .putString("create_generation", target.generation)
                .apply()
            return
        }
        val noteId = data.lastPathSegment?.toLongOrNull()?.takeIf { it > 0 } ?: return
        prefs(context).edit()
            .putLong("open_note", noteId)
            .putBoolean("open_reminder", data.getQueryParameter("reminder") == "1")
            .putString("open_workspace", target.workspaceId)
            .putString("open_generation", target.generation)
            .apply()
    }

    fun pendingOpen(context: Context): PendingOpen? {
        val prefs = prefs(context)
        val noteId = prefs.getLong("open_note", 0).takeIf { it > 0 } ?: return null
        return PendingOpen(
            noteId, Target(prefs.getString("open_workspace", null), prefs.getString("open_generation", null)),
            prefs.getBoolean("open_reminder", false)
        )
    }

    fun acknowledgeOpen(context: Context) =
        prefs(context).edit().remove("open_note").remove("open_workspace").remove("open_generation").remove("open_reminder").apply()

    fun pendingCreate(context: Context): PendingCreate? {
        val prefs = prefs(context)
        val type = prefs.getString("create_type", null) ?: return null
        return PendingCreate(type, Target(prefs.getString("create_workspace", null), prefs.getString("create_generation", null)))
    }

    fun acknowledgeCreate(context: Context) =
        prefs(context).edit().remove("create_type").remove("create_workspace").remove("create_generation").apply()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
