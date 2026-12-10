package de.techkev.kept.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import de.techkev.kept.R
import de.techkev.kept.i18n.KeptLanguage

/** Widget mit einer Liste von Notizen (zuletzt geändert, angepinnt, nach Label oder Binder). */
class ListWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, widgetIds: IntArray) {
        widgetIds.forEach { update(context, manager, it) }
        manager.notifyAppWidgetViewDataChanged(widgetIds, R.id.widget_list)
        WidgetUpdates.schedule(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, widgetId: Int, options: Bundle) {
        update(context, manager, widgetId)
        manager.notifyAppWidgetViewDataChanged(intArrayOf(widgetId), R.id.widget_list)
    }

    override fun onDeleted(context: Context, widgetIds: IntArray) = WidgetPrefs.remove(context, widgetIds)

    override fun onDisabled(context: Context) = WidgetUpdates.schedule(context)

    companion object {
        fun update(context: Context, manager: AppWidgetManager, widgetId: Int) {
            val text = KeptLanguage.localized(context)
            val config = WidgetPrefs.listConfig(context, widgetId)
            val data = WidgetRepository.load(context)
            val views = RemoteViews(context.packageName, R.layout.widget_list)

            views.setTextViewText(R.id.widget_title, WidgetRender.modeTitle(text, config))
            val status = WidgetRender.statusText(text, data.status)
            views.setTextViewText(R.id.widget_status, status ?: "")
            views.setViewVisibility(R.id.widget_status, if (status == null) View.GONE else View.VISIBLE)
            views.setTextViewText(R.id.widget_empty, WidgetRender.emptyText(text, data, config))

            val service = Intent(context, ListWidgetService::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            service.data = Uri.parse(service.toUri(Intent.URI_INTENT_SCHEME))
            views.setRemoteAdapter(R.id.widget_list, service)
            views.setEmptyView(R.id.widget_list, R.id.widget_empty)
            views.setPendingIntentTemplate(R.id.widget_list, WidgetUpdates.itemTemplate(context, widgetId))

            views.setOnClickPendingIntent(R.id.widget_refresh, WidgetUpdates.refreshIntent(context, widgetId))
            views.setOnClickPendingIntent(R.id.widget_settings, WidgetConfigActivity.reconfigureIntent(context, widgetId))
            views.setOnClickPendingIntent(R.id.widget_header, WidgetUpdates.openAppIntent(context, null, widgetId * 10))

            // Optionen werden bei jedem Neuzeichnen frisch gelesen; die Einrichtung ruft update() direkt nach
            // dem Speichern auf, Änderungen wirken also sofort und nicht erst nach Neuanlage (SOF-140).
            views.setViewVisibility(R.id.widget_create_strip, if (config.showCreateButtons) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widget_header_create, if (config.showHeaderCreate) View.VISIBLE else View.GONE)
            val workspace = data.workspace
            fun create(type: String, slot: Int) = WidgetUpdates.openAppIntent(
                context, WidgetIntents.createNoteUri(type, workspace?.id, workspace?.generation), widgetId * 10 + slot
            )
            val createPlain = create(WidgetIntents.TYPE_PLAIN, 1)
            views.setOnClickPendingIntent(R.id.widget_create_plain, createPlain)
            // „+“ in der Kopfzeile statt Seitenleiste: neue Textnotiz wie der Hauptknopf der Leiste (SOF-140).
            views.setOnClickPendingIntent(R.id.widget_header_create, createPlain)
            views.setOnClickPendingIntent(R.id.widget_create_checklist, create(WidgetIntents.TYPE_CHECKLIST, 2))
            views.setOnClickPendingIntent(R.id.widget_create_drawing, create(WidgetIntents.TYPE_DRAWING, 3))
            views.setOnClickPendingIntent(R.id.widget_create_camera, WidgetCameraActivity.pendingIntent(context, widgetId))

            manager.updateAppWidget(widgetId, views)
        }
    }
}

class ListWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        ListWidgetFactory(applicationContext, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
}

private class ListWidgetFactory(private val context: Context, private val widgetId: Int) : RemoteViewsService.RemoteViewsFactory {
    private var notes: List<WidgetNote> = emptyList()
    private var workspace: de.techkev.kept.workspace.WorkspaceStore.Active? = null
    private var config = ListWidgetConfig()

    override fun onCreate() = Unit
    override fun onDestroy() = Unit

    override fun onDataSetChanged() {
        val data = WidgetRepository.load(context)
        workspace = data.workspace
        config = WidgetPrefs.listConfig(context, widgetId)
        notes = config.select(data.notes)
    }

    override fun getCount() = notes.size
    override fun getItemId(position: Int) = notes.getOrNull(position)?.id ?: position.toLong()
    override fun hasStableIds() = true
    override fun getViewTypeCount() = 1
    override fun getLoadingView(): RemoteViews = RemoteViews(context.packageName, R.layout.widget_loading)

    override fun getViewAt(position: Int): RemoteViews {
        val note = notes.getOrNull(position) ?: return RemoteViews(context.packageName, R.layout.widget_loading)
        return WidgetRender.noteRow(context, note, workspace, widgetWidthPx(), config)
    }

    private fun widgetWidthPx(): Int {
        val options = AppWidgetManager.getInstance(context).getAppWidgetOptions(widgetId)
        val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 260).coerceAtLeast(120)
        return (widthDp * context.resources.displayMetrics.density).toInt()
    }
}

/** Gemeinsame Darstellung für beide Widget-Typen. */
object WidgetRender {
    private const val CHECKLIST_LINES = 4
    private val CHECK_LINE_IDS = intArrayOf(R.id.row_check_1, R.id.row_check_2, R.id.row_check_3, R.id.row_check_4)

    fun isDarkTheme(context: Context): Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    fun modeTitle(text: Context, config: ListWidgetConfig): String = when (config.mode) {
        ListWidgetConfig.Mode.RECENT -> text.getString(R.string.widget_mode_recent)
        ListWidgetConfig.Mode.PINNED -> text.getString(R.string.widget_mode_pinned)
        ListWidgetConfig.Mode.LABEL, ListWidgetConfig.Mode.BINDER ->
            config.filters.sorted().joinToString(", ").ifBlank {
                text.getString(if (config.mode == ListWidgetConfig.Mode.LABEL) R.string.widget_mode_label else R.string.widget_mode_binder)
            }
    }

    fun statusText(text: Context, status: WidgetRepository.Status): String? = when (status) {
        WidgetRepository.Status.OK -> null
        WidgetRepository.Status.NO_WORKSPACE -> text.getString(R.string.widget_status_open_app)
        WidgetRepository.Status.SIGNED_OUT -> text.getString(R.string.widget_status_signed_out)
        WidgetRepository.Status.OFFLINE -> text.getString(R.string.widget_status_offline)
    }

    fun emptyText(text: Context, data: WidgetRepository.Snapshot, config: ListWidgetConfig): String = when {
        data.workspace == null -> text.getString(R.string.widget_empty_open_app)
        (config.mode == ListWidgetConfig.Mode.LABEL || config.mode == ListWidgetConfig.Mode.BINDER) && config.filters.isEmpty() ->
            text.getString(R.string.widget_empty_choose_filter)
        config.mode == ListWidgetConfig.Mode.PINNED -> text.getString(R.string.widget_empty_pinned)
        else -> text.getString(R.string.widget_empty_notes)
    }

    fun noteRow(
        context: Context,
        note: WidgetNote,
        workspace: de.techkev.kept.workspace.WorkspaceStore.Active?,
        widthPx: Int,
        config: ListWidgetConfig
    ): RemoteViews {
        val text = KeptLanguage.localized(context)
        val colors = NoteColors.of(note.color, isDarkTheme(context))
        val views = RemoteViews(context.packageName, R.layout.widget_note_row)

        views.setInt(R.id.row_card, "setColorFilter", colors.background)
        val patternBitmap = note.pattern?.takeIf { NotePatterns.isKnown(context, it) }?.let { pattern ->
            val density = context.resources.displayMetrics.density
            NotePatterns.render(context, pattern, colors, (widthPx * 0.6f).toInt(), (64 * density * 0.6f).toInt())
        }
        if (patternBitmap != null) {
            views.setImageViewBitmap(R.id.row_pattern, patternBitmap)
            views.setViewVisibility(R.id.row_pattern, View.VISIBLE)
        } else {
            views.setViewVisibility(R.id.row_pattern, View.GONE)
        }

        val title = when {
            note.locked -> text.getString(R.string.widget_locked_note)
            note.title.isNotBlank() -> note.title
            note.isChecklist || note.preview.isNotBlank() -> null
            else -> text.getString(R.string.widget_untitled)
        }
        views.setTextViewText(R.id.row_title, title ?: "")
        views.setViewVisibility(R.id.row_title, if (title == null) View.GONE else View.VISIBLE)
        views.setTextColor(R.id.row_title, colors.text)
        views.setViewVisibility(R.id.row_lock, if (note.locked) View.VISIBLE else View.GONE)
        views.setInt(R.id.row_lock, "setColorFilter", colors.secondaryText)

        val thumbnail = note.thumbnailDataUrl?.let(::decodeDataUrl)
        if (thumbnail != null && !note.locked) {
            views.setImageViewBitmap(R.id.row_image, thumbnail)
            views.setViewVisibility(R.id.row_image, View.VISIBLE)
        } else {
            views.setViewVisibility(R.id.row_image, View.GONE)
        }

        val showChecklist = !note.locked && note.checklist.isNotEmpty()
        val preview = if (note.locked || showChecklist) "" else note.preview
        views.setTextViewText(R.id.row_preview, preview)
        views.setTextColor(R.id.row_preview, colors.secondaryText)
        views.setViewVisibility(R.id.row_preview, if (preview.isBlank()) View.GONE else View.VISIBLE)

        val open = WidgetUpdates.openFillIn(note.id, workspace?.id, workspace?.generation)
        views.setOnClickFillInIntent(R.id.row_root, open)

        // Offene Einträge zuerst; ein Tipp auf einen Eintrag hakt ihn ab, außer Abhaken ist
        // für dieses Widget abgeschaltet (SOF-140), dann öffnet er die Notiz.
        val items = if (showChecklist) note.checklist.sortedBy { it.done } else emptyList()
        CHECK_LINE_IDS.forEachIndexed { index, viewId ->
            val item = items.getOrNull(index)
            if (item == null) {
                views.setViewVisibility(viewId, View.GONE)
                return@forEachIndexed
            }
            views.setViewVisibility(viewId, View.VISIBLE)
            views.setTextViewText(viewId, (if (item.done) "☑ " else "☐ ") + item.text)
            views.setTextColor(viewId, colors.secondaryText)
            views.setInt(viewId, "setPaintFlags", if (item.done) Paint.STRIKE_THRU_TEXT_FLAG or Paint.ANTI_ALIAS_FLAG else Paint.ANTI_ALIAS_FLAG)
            val syncId = note.syncId
            val tap = config.itemTap(canToggle = syncId != null && workspace != null)
            // Null-Prüfung erneut, damit Kotlin syncId und workspace als nicht-null kennt.
            if (tap == ListWidgetConfig.ItemTap.TOGGLE && syncId != null && workspace != null) {
                views.setOnClickFillInIntent(viewId, WidgetUpdates.toggleFillIn(syncId, item.id, !item.done, workspace.id, workspace.generation))
            } else {
                views.setOnClickFillInIntent(viewId, open)
            }
        }
        val remaining = items.size - CHECKLIST_LINES
        if (remaining > 0) {
            views.setTextViewText(R.id.row_more, text.resources.getQuantityString(R.plurals.widget_more_items, remaining, remaining))
            views.setTextColor(R.id.row_more, colors.secondaryText)
            views.setViewVisibility(R.id.row_more, View.VISIBLE)
        } else {
            views.setViewVisibility(R.id.row_more, View.GONE)
        }
        return views
    }

    fun decodeDataUrl(dataUrl: String): Bitmap? = runCatching {
        val bytes = Base64.decode(dataUrl.substringAfter("base64,"), Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
}
