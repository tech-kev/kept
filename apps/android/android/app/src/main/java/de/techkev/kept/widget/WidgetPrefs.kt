package de.techkev.kept.widget

import android.content.Context

/** Einstellungen je Listen-Widget. */
data class ListWidgetConfig(
    val mode: Mode = Mode.RECENT,
    /** Label- oder Binder-Namen bei den Modi LABEL und BINDER. */
    val filters: Set<String> = emptySet(),
    val pinnedFirst: Boolean = false,
    /** Seitenleiste mit Schnellerfassung rechts; ausgeblendet ersetzt sie ein „+“ in der Kopfzeile (SOF-140). */
    val showCreateButtons: Boolean = true,
    /** Tipp auf einen Checklisten-Eintrag hakt ihn ab; aus = Tipp öffnet die Notiz (SOF-140). */
    val checkItems: Boolean = true
) {
    enum class Mode { RECENT, PINNED, LABEL, BINDER }

    /** Was ein Tipp auf einen Checklisten-Eintrag im Widget auslöst. */
    enum class ItemTap { TOGGLE, OPEN }

    /** Das „+“ in der Kopfzeile erscheint nur, wenn die Seitenleiste ausgeblendet ist. */
    val showHeaderCreate: Boolean get() = !showCreateButtons

    /** [canToggle] = die Notiz ist synchronisiert und ein Arbeitsbereich aktiv. */
    fun itemTap(canToggle: Boolean): ItemTap = if (checkItems && canToggle) ItemTap.TOGGLE else ItemTap.OPEN

    /** Auswahl der angezeigten Notizen, neueste zuerst. */
    fun select(notes: List<WidgetNote>, maxRows: Int = 50): List<WidgetNote> {
        val wanted = filters.map { it.trim() }.filter { it.isNotEmpty() }
        val visible = notes.filter { !it.trashed && !it.archived }
        val matching = when (mode) {
            Mode.RECENT -> visible
            Mode.PINNED -> visible.filter { it.pinned }
            Mode.LABEL -> if (wanted.isEmpty()) emptyList()
                else visible.filter { note -> note.labels.any { label -> wanted.any { it.equals(label, true) } } }
            Mode.BINDER -> if (wanted.isEmpty()) emptyList()
                else visible.filter { note -> wanted.any { it.equals(note.binder, true) } }
        }.sortedByDescending { it.updatedAtMs }
        val ordered = if (pinnedFirst) matching.sortedBy { if (it.pinned) 0 else 1 } else matching
        return ordered.take(maxRows)
    }
}

/** Einstellung je Einzelnotiz-Widget: welche Notiz in welchem Arbeitsbereich. */
data class SingleNoteWidgetConfig(val noteId: Long, val syncId: String?, val workspaceId: String?, val generation: String?)

object WidgetPrefs {
    private const val PREFS = "kept_widgets"

    fun listConfig(context: Context, widgetId: Int): ListWidgetConfig {
        val prefs = prefs(context)
        return ListWidgetConfig(
            mode = runCatching { ListWidgetConfig.Mode.valueOf(prefs.getString("list_${widgetId}_mode", null) ?: "RECENT") }
                .getOrDefault(ListWidgetConfig.Mode.RECENT),
            filters = prefs.getStringSet("list_${widgetId}_filters", emptySet()) ?: emptySet(),
            pinnedFirst = prefs.getBoolean("list_${widgetId}_pinned_first", false),
            showCreateButtons = prefs.getBoolean("list_${widgetId}_create", true),
            checkItems = prefs.getBoolean("list_${widgetId}_check_items", true)
        )
    }

    /** true, wenn das Listen-Widget schon einmal eingerichtet wurde. */
    fun hasListConfig(context: Context, widgetId: Int): Boolean = prefs(context).contains("list_${widgetId}_mode")

    fun saveListConfig(context: Context, widgetId: Int, config: ListWidgetConfig) {
        prefs(context).edit()
            .putString("list_${widgetId}_mode", config.mode.name)
            .putStringSet("list_${widgetId}_filters", config.filters)
            .putBoolean("list_${widgetId}_pinned_first", config.pinnedFirst)
            .putBoolean("list_${widgetId}_create", config.showCreateButtons)
            .putBoolean("list_${widgetId}_check_items", config.checkItems)
            .apply()
    }

    fun singleConfig(context: Context, widgetId: Int): SingleNoteWidgetConfig? {
        val prefs = prefs(context)
        val noteId = prefs.getLong("single_${widgetId}_note", 0).takeIf { it > 0 } ?: return null
        return SingleNoteWidgetConfig(
            noteId,
            prefs.getString("single_${widgetId}_sync", null),
            prefs.getString("single_${widgetId}_workspace", null),
            prefs.getString("single_${widgetId}_generation", null)
        )
    }

    fun saveSingleConfig(context: Context, widgetId: Int, config: SingleNoteWidgetConfig) {
        prefs(context).edit()
            .putLong("single_${widgetId}_note", config.noteId)
            .putString("single_${widgetId}_sync", config.syncId)
            .putString("single_${widgetId}_workspace", config.workspaceId)
            .putString("single_${widgetId}_generation", config.generation)
            .apply()
    }

    fun remove(context: Context, widgetIds: IntArray) {
        val prefs = prefs(context)
        val editor = prefs.edit()
        for (id in widgetIds) prefs.all.keys.filter { it.startsWith("list_${id}_") || it.startsWith("single_${id}_") }.forEach(editor::remove)
        editor.apply()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
