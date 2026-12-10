package de.techkev.kept.widget

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.techkev.kept.R
import de.techkev.kept.i18n.KeptLanguage
import de.techkev.kept.ui.KeptTheme

/** Einrichtung des Listen-Widgets (beim Hinzufügen und über das Zahnrad). */
class WidgetConfigActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(KeptLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        // Abbrechen beim Hinzufügen entfernt das Widget wieder.
        setResult(Activity.RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        // Auch beim Umkonfigurieren über den Launcher (ohne EXTRA_RECONFIGURE) „Speichern“ statt „Hinzufügen“ zeigen.
        val isNew = !intent.getBooleanExtra(EXTRA_RECONFIGURE, false) && !WidgetPrefs.hasListConfig(this, widgetId)
        val notes = WidgetRepository.load(this).notes.filter { !it.trashed }
        val labels = notes.flatMap { it.labels }.distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
        val binders = notes.mapNotNull { it.binder }.distinctBy { it.lowercase() }.sortedBy { it.lowercase() }

        setContent {
            KeptTheme {
                ListConfigScreen(
                    initial = WidgetPrefs.listConfig(this, widgetId),
                    labels = labels,
                    binders = binders,
                    isNew = isNew,
                    onSave = { config ->
                        // Speichern und sofort neu zeichnen: Kopfzeile/Seitenleiste über update(),
                        // die Zeilen (Abhaken an/aus) über notifyAppWidgetViewDataChanged (SOF-140).
                        WidgetPrefs.saveListConfig(this, widgetId, config)
                        val manager = AppWidgetManager.getInstance(this)
                        ListWidgetProvider.update(this, manager, widgetId)
                        manager.notifyAppWidgetViewDataChanged(intArrayOf(widgetId), R.id.widget_list)
                        WidgetUpdates.schedule(this)
                        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
                        finish()
                    }
                )
            }
        }
    }

    companion object {
        const val EXTRA_RECONFIGURE = "reconfigure"

        fun reconfigureIntent(context: Context, widgetId: Int): PendingIntent = PendingIntent.getActivity(
            context, 200_000 + widgetId,
            Intent(context, WidgetConfigActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                .putExtra(EXTRA_RECONFIGURE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        fun reconfigureSingleIntent(context: Context, widgetId: Int): PendingIntent = PendingIntent.getActivity(
            context, 300_000 + widgetId,
            Intent(context, SingleNoteConfigActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                .putExtra(EXTRA_RECONFIGURE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ListConfigScreen(
    initial: ListWidgetConfig,
    labels: List<String>,
    binders: List<String>,
    isNew: Boolean,
    onSave: (ListWidgetConfig) -> Unit
) {
    var mode by remember { mutableStateOf(initial.mode) }
    var filters by remember { mutableStateOf(initial.filters) }
    var pinnedFirst by remember { mutableStateOf(initial.pinnedFirst) }
    var showCreate by remember { mutableStateOf(initial.showCreateButtons) }
    var checkItems by remember { mutableStateOf(initial.checkItems) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.widget_config_title), style = MaterialTheme.typography.headlineSmall)
            Text(
                stringResource(R.string.widget_config_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            HorizontalDivider()
            Text(stringResource(R.string.widget_config_content), style = MaterialTheme.typography.titleSmall)
            listOf(
                ListWidgetConfig.Mode.RECENT to R.string.widget_mode_recent,
                ListWidgetConfig.Mode.PINNED to R.string.widget_mode_pinned,
                ListWidgetConfig.Mode.LABEL to R.string.widget_mode_label,
                ListWidgetConfig.Mode.BINDER to R.string.widget_mode_binder
            ).forEach { (value, label) ->
                Row(
                    Modifier.fillMaxWidth().selectable(selected = mode == value, onClick = {
                        if (mode != value) filters = emptySet()
                        mode = value
                    }),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = mode == value, onClick = null)
                    Spacer(Modifier.padding(start = 8.dp))
                    Text(stringResource(label))
                }
            }
            if (mode == ListWidgetConfig.Mode.LABEL || mode == ListWidgetConfig.Mode.BINDER) {
                val choices = if (mode == ListWidgetConfig.Mode.LABEL) labels else binders
                if (choices.isEmpty()) {
                    Text(
                        stringResource(R.string.widget_config_no_choices),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        choices.forEach { name ->
                            val selected = filters.any { it.equals(name, true) }
                            FilterChip(
                                selected = selected,
                                onClick = { filters = if (selected) filters.filterNot { it.equals(name, true) }.toSet() else filters + name },
                                label = { Text(name) }
                            )
                        }
                    }
                }
            }
            HorizontalDivider()
            ToggleRow(stringResource(R.string.widget_config_pinned_first), pinnedFirst) { pinnedFirst = it }
            ToggleRow(stringResource(R.string.widget_config_create_buttons), showCreate) { showCreate = it }
            if (!showCreate) {
                Text(
                    stringResource(R.string.widget_config_create_buttons_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ToggleRow(stringResource(R.string.widget_config_check_items), checkItems) { checkItems = it }
            Text(
                stringResource(if (checkItems) R.string.widget_config_check_items_on else R.string.widget_config_check_items_off),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onSave(ListWidgetConfig(mode, filters, pinnedFirst, showCreate, checkItems)) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(if (isNew) R.string.widget_config_add else R.string.widget_config_save))
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Auswahl der Notiz für ein Einzelnotiz-Widget. */
class SingleNoteConfigActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(KeptLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        setResult(Activity.RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        val data = WidgetRepository.load(this)
        val notes = data.notes.filter { !it.trashed }.sortedByDescending { it.updatedAtMs }

        setContent {
            KeptTheme {
                NotePicker(notes, hasWorkspace = data.workspace != null) { note ->
                    WidgetPrefs.saveSingleConfig(
                        this, widgetId,
                        SingleNoteWidgetConfig(note.id, note.syncId, data.workspace?.id, data.workspace?.generation)
                    )
                    val manager = AppWidgetManager.getInstance(this)
                    SingleNoteWidgetProvider.update(this, manager, widgetId)
                    manager.notifyAppWidgetViewDataChanged(intArrayOf(widgetId), R.id.single_list)
                    WidgetUpdates.schedule(this)
                    setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
                    finish()
                }
            }
        }
    }
}

@Composable
private fun NotePicker(notes: List<WidgetNote>, hasWorkspace: Boolean, onPick: (WidgetNote) -> Unit) {
    var query by remember { mutableStateOf("") }
    val untitled = stringResource(R.string.widget_untitled)
    val locked = stringResource(R.string.widget_locked_note)
    val filtered = remember(query, notes) {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) notes
        else notes.filter { note ->
            !note.locked && (note.title.lowercase().contains(needle) || note.preview.lowercase().contains(needle) ||
                note.checklist.any { it.text.lowercase().contains(needle) })
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().padding(horizontal = 24.dp, vertical = 16.dp)) {
            Text(stringResource(R.string.widget_single_config_title), style = MaterialTheme.typography.headlineSmall)
            Text(
                stringResource(R.string.widget_single_config_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                placeholder = { Text(stringResource(R.string.widget_single_config_search)) }
            )
            Spacer(Modifier.height(8.dp))
            if (filtered.isEmpty()) {
                Text(
                    stringResource(if (!hasWorkspace || notes.isEmpty()) R.string.widget_single_config_no_notes else R.string.widget_single_config_no_match),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 24.dp)
                )
            }
            LazyColumn {
                items(filtered, key = { it.id }) { note ->
                    Column(Modifier.fillMaxWidth().clickable { onPick(note) }.padding(vertical = 12.dp)) {
                        Text(
                            when {
                                note.locked -> locked
                                note.title.isNotBlank() -> note.title
                                else -> note.preview.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() }
                                    ?: note.checklist.firstOrNull()?.text ?: untitled
                            },
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val detail = if (note.locked) "" else if (note.checklist.isNotEmpty()) {
                            note.checklist.take(3).joinToString(" · ") { it.text }
                        } else note.preview
                        if (detail.isNotBlank()) Text(
                            detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
