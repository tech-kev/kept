package de.techkev.kept.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import de.techkev.kept.R
import de.techkev.kept.i18n.KeptLanguage

/** Widget, das eine einzelne Notiz vollständig zeigt; Checklisten lassen sich direkt abhaken. */
class SingleNoteWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, widgetIds: IntArray) {
        widgetIds.forEach { update(context, manager, it) }
        manager.notifyAppWidgetViewDataChanged(widgetIds, R.id.single_list)
        WidgetUpdates.schedule(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, widgetId: Int, options: Bundle) {
        update(context, manager, widgetId)
    }

    override fun onDeleted(context: Context, widgetIds: IntArray) = WidgetPrefs.remove(context, widgetIds)

    override fun onDisabled(context: Context) = WidgetUpdates.schedule(context)

    companion object {
        /** Die gewählte Notiz im aktuellen Bestand (per syncId, sonst per id). */
        fun findNote(context: Context, widgetId: Int): Pair<WidgetNote?, WidgetRepository.Snapshot> {
            val data = WidgetRepository.load(context)
            val config = WidgetPrefs.singleConfig(context, widgetId) ?: return null to data
            val note = data.notes.firstOrNull { config.syncId != null && it.syncId == config.syncId }
                ?: data.notes.firstOrNull { it.id == config.noteId }
            return note to data
        }

        fun update(context: Context, manager: AppWidgetManager, widgetId: Int) {
            val text = KeptLanguage.localized(context)
            val (note, data) = findNote(context, widgetId)
            val colors = NoteColors.of(note?.color, WidgetRender.isDarkTheme(context))
            val views = RemoteViews(context.packageName, R.layout.widget_single)

            views.setInt(R.id.single_card, "setColorFilter", colors.background)
            val options = manager.getAppWidgetOptions(widgetId)
            val density = context.resources.displayMetrics.density
            val pattern = note?.pattern?.takeIf { NotePatterns.isKnown(context, it) }?.let {
                val width = (options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 200) * density * 0.6f).toInt()
                val height = (options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 200) * density * 0.6f).toInt()
                NotePatterns.render(context, it, colors, width, height)
            }
            if (pattern != null) {
                views.setImageViewBitmap(R.id.single_pattern, pattern)
                views.setViewVisibility(R.id.single_pattern, View.VISIBLE)
            } else {
                views.setViewVisibility(R.id.single_pattern, View.GONE)
            }

            val title = when {
                note == null -> text.getString(R.string.widget_single_missing_title)
                note.locked -> text.getString(R.string.widget_locked_note)
                else -> note.title.ifBlank { text.getString(R.string.widget_untitled) }
            }
            views.setTextViewText(R.id.single_title, title)
            views.setTextColor(R.id.single_title, colors.text)
            views.setViewVisibility(R.id.single_lock, if (note?.locked == true) View.VISIBLE else View.GONE)
            views.setInt(R.id.single_lock, "setColorFilter", colors.secondaryText)
            views.setInt(R.id.single_refresh, "setColorFilter", colors.secondaryText)
            views.setInt(R.id.single_open, "setColorFilter", colors.secondaryText)
            views.setTextColor(R.id.single_empty, colors.secondaryText)
            views.setTextViewText(R.id.single_empty, when {
                data.workspace == null -> text.getString(R.string.widget_empty_open_app)
                note == null -> text.getString(R.string.widget_single_missing_text)
                note.locked -> text.getString(R.string.widget_locked_text)
                else -> text.getString(R.string.widget_single_empty_note)
            })

            val service = Intent(context, SingleNoteWidgetService::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            service.data = Uri.parse(service.toUri(Intent.URI_INTENT_SCHEME))
            views.setRemoteAdapter(R.id.single_list, service)
            views.setEmptyView(R.id.single_list, R.id.single_empty)
            views.setPendingIntentTemplate(R.id.single_list, WidgetUpdates.itemTemplate(context, 100_000 + widgetId))

            val workspace = data.workspace
            val openUri = note?.let { WidgetIntents.openNoteUri(it.id, workspace?.id, workspace?.generation) }
            val open = WidgetUpdates.openAppIntent(context, openUri, 100_000 + widgetId)
            views.setOnClickPendingIntent(R.id.single_open, open)
            views.setOnClickPendingIntent(R.id.single_header, if (note == null) {
                WidgetConfigActivity.reconfigureSingleIntent(context, widgetId)
            } else open)
            views.setOnClickPendingIntent(R.id.single_refresh, WidgetUpdates.refreshIntent(context, 100_000 + widgetId))
            manager.updateAppWidget(widgetId, views)
        }
    }
}

class SingleNoteWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        SingleNoteFactory(applicationContext, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
}

private class SingleNoteFactory(private val context: Context, private val widgetId: Int) : RemoteViewsService.RemoteViewsFactory {

    private sealed interface Row {
        data class Paragraph(val text: String) : Row
        data class Item(val item: WidgetNote.ChecklistItem) : Row
    }

    private var note: WidgetNote? = null
    private var workspace: de.techkev.kept.workspace.WorkspaceStore.Active? = null
    private var rows: List<Row> = emptyList()

    override fun onCreate() = Unit
    override fun onDestroy() = Unit

    override fun onDataSetChanged() {
        val (found, data) = SingleNoteWidgetProvider.findNote(context, widgetId)
        note = found
        workspace = data.workspace
        rows = when {
            found == null || found.locked -> emptyList()
            found.checklist.isNotEmpty() -> {
                val open = found.checklist.filter { !it.done }
                val done = found.checklist.filter { it.done }
                (if (found.preview.isNotBlank() && !found.isChecklist) listOf(Row.Paragraph(found.preview)) else emptyList()) +
                    (open + done).map { Row.Item(it) }
            }
            else -> found.preview.split(Regex("\n{2,}")).map { it.trim() }.filter { it.isNotEmpty() }.map { Row.Paragraph(it) }
        }
    }

    override fun getCount() = rows.size
    override fun getItemId(position: Int) = when (val row = rows.getOrNull(position)) {
        is Row.Item -> row.item.id
        else -> -position.toLong() - 1
    }
    override fun hasStableIds() = true
    override fun getViewTypeCount() = 1
    override fun getLoadingView(): RemoteViews = RemoteViews(context.packageName, R.layout.widget_loading)

    override fun getViewAt(position: Int): RemoteViews {
        val current = note
        val row = rows.getOrNull(position)
        val views = RemoteViews(context.packageName, R.layout.widget_single_item)
        if (current == null || row == null) return views
        val colors = NoteColors.of(current.color, WidgetRender.isDarkTheme(context))
        val space = workspace
        val open = WidgetUpdates.openFillIn(current.id, space?.id, space?.generation)
        views.setTextColor(R.id.item_text, colors.text)
        when (row) {
            is Row.Paragraph -> {
                views.setViewVisibility(R.id.item_box, View.GONE)
                views.setTextViewText(R.id.item_text, row.text)
                views.setInt(R.id.item_text, "setPaintFlags", Paint.ANTI_ALIAS_FLAG)
                views.setOnClickFillInIntent(R.id.item_root, open)
            }
            is Row.Item -> {
                val item = row.item
                views.setViewVisibility(R.id.item_box, View.VISIBLE)
                views.setImageViewResource(R.id.item_box, if (item.done) R.drawable.ic_box_checked else R.drawable.ic_box_unchecked)
                views.setInt(R.id.item_box, "setColorFilter", colors.secondaryText)
                val density = context.resources.displayMetrics.density
                views.setViewPadding(
                    R.id.item_root,
                    ((14 + item.indent * 16) * density).toInt(), (3 * density).toInt(), (14 * density).toInt(), (3 * density).toInt()
                )
                views.setTextViewText(R.id.item_text, item.text)
                if (item.done) views.setTextColor(R.id.item_text, colors.secondaryText)
                views.setInt(R.id.item_text, "setPaintFlags",
                    if (item.done) Paint.STRIKE_THRU_TEXT_FLAG or Paint.ANTI_ALIAS_FLAG else Paint.ANTI_ALIAS_FLAG)
                val syncId = current.syncId
                views.setOnClickFillInIntent(R.id.item_root, if (syncId != null && space != null) {
                    WidgetUpdates.toggleFillIn(syncId, item.id, !item.done, space.id, space.generation)
                } else open)
            }
        }
        return views
    }
}
