package de.techkev.kept.watch.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.CardDefaults
import androidx.wear.compose.material3.CompactButton
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import de.techkev.kept.watch.R
import de.techkev.kept.watch.data.Pending
import de.techkev.kept.watch.data.PhoneLink
import de.techkev.kept.watch.data.WatchRepository
import de.techkev.kept.watch.data.WatchUpdate
import de.techkev.kept.wear.PhoneStatus
import de.techkev.kept.wear.WearAction
import de.techkev.kept.wear.WearNote
import kotlinx.coroutines.flow.drop

/** Startbildschirm: oben neue Notiz, darunter alle Notizen (Krone oder Wischen zum Blättern). */
@Composable
fun NotesScreen(
    view: WatchRepository.View,
    onCapture: (Capture) -> Unit,
    /** null = die Uhr-App ist aktuell. */
    update: WatchUpdate.State?,
    onUpdate: () -> Unit,
    onRefresh: () -> Unit,
    onOpenNote: (Long) -> Unit,
    onOpenDraft: (String) -> Unit
) {
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val notes = view.data.shownNotes
    val drafts = view.data.drafts
    val status = statusText(view)

    // Wer oben steht, bleibt oben: Sonst schöbe eine neue Statuszeile oder Notiz die
    // Knöpfe aus dem Bild. Wer schon geblättert hat, behält seine Stelle.
    var atTop by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.drop(1)
            .collect { scrolling -> if (!scrolling) atTop = !listState.canScrollBackward }
    }
    // Eine eben erfasste Notiz steht oben und soll zu sehen sein.
    val newest = view.data.drafts.maxOfOrNull { it.action.createdAtMs } ?: 0L
    var seen by rememberSaveable { mutableStateOf(newest) }
    LaunchedEffect(status, newest, notes.firstOrNull()?.id) {
        if (atTop || newest > seen) listState.scrollToItem(0)
        seen = maxOf(seen, newest)
    }

    ScreenScaffold(scrollState = listState) { padding ->
        TransformingLazyColumn(state = listState, contentPadding = padding) {
            item(key = "capture") {
                CaptureButtons(onCapture, Modifier.fillMaxWidth().padding(top = 6.dp).transformedHeight(this, spec))
            }
            if (status != null) {
                item(key = "status") {
                    Text(
                        status, Modifier.fillMaxWidth().padding(horizontal = 12.dp).transformedHeight(this, spec),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center
                    )
                }
            }
            if (update != null) {
                item(key = "update") {
                    val label = when (update) {
                        WatchUpdate.State.IDLE -> R.string.update_install
                        WatchUpdate.State.LOADING -> R.string.update_loading
                        WatchUpdate.State.INSTALLING -> R.string.update_installing
                        WatchUpdate.State.FAILED -> R.string.update_failed
                    }
                    FilledTonalButton(
                        onClick = onUpdate, modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        enabled = update == WatchUpdate.State.IDLE || update == WatchUpdate.State.FAILED,
                        transformation = SurfaceTransformation(spec)
                    ) { Text(stringResource(label)) }
                }
            }
            items(drafts, key = { "draft-${it.action.id}" }) { draft ->
                DraftCard(
                    draft, onClick = { onOpenDraft(draft.action.id) },
                    Modifier.fillMaxWidth().transformedHeight(this, spec), SurfaceTransformation(spec)
                )
            }
            items(notes, key = { it.id }) { note ->
                NoteCard(
                    note, onClick = { onOpenNote(note.id) },
                    Modifier.fillMaxWidth().transformedHeight(this, spec), SurfaceTransformation(spec)
                )
            }
            if (view.loaded && !view.refreshing) {
                item(key = "refresh") {
                    CompactButton(
                        onClick = onRefresh,
                        modifier = Modifier.transformedHeight(this, spec),
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        icon = { Icon(painterResource(R.drawable.ic_refresh), null, Modifier.size(18.dp)) },
                        label = { Text(stringResource(R.string.action_refresh)) }
                    )
                }
            }
        }
    }
}

/** Was nicht stimmt, sonst null. Beim Aktualisieren stört nur eine leere Liste. */
@Composable
private fun statusText(view: WatchRepository.View): String? {
    val empty = view.data.shownNotes.isEmpty() && view.data.drafts.isEmpty()
    return when {
        !view.loaded -> null
        view.reach == PhoneLink.Reach.NO_PHONE -> stringResource(R.string.status_no_phone)
        view.reach == PhoneLink.Reach.NO_APP -> stringResource(R.string.status_no_app)
        view.refreshing && empty -> stringResource(R.string.status_loading)
        view.data.status == PhoneStatus.SIGNED_OUT -> stringResource(R.string.status_signed_out)
        view.data.status == PhoneStatus.OFFLINE -> stringResource(R.string.status_offline)
        empty -> stringResource(R.string.list_empty)
        else -> null
    }
}

@Composable
private fun CaptureButtons(onCapture: (Capture) -> Unit, modifier: Modifier) {
    Row(modifier, Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        FilledIconButton(onClick = { onCapture(Capture.VOICE) }, modifier = Modifier.size(60.dp)) {
            Icon(painterResource(R.drawable.ic_mic), stringResource(R.string.action_dictate), Modifier.size(30.dp))
        }
        FilledTonalIconButton(onClick = { onCapture(Capture.TEXT) }, modifier = Modifier.size(IconButtonDefaults.DefaultButtonSize)) {
            Icon(painterResource(R.drawable.ic_keyboard), stringResource(R.string.action_type), Modifier.size(26.dp))
        }
    }
}

@Composable
private fun DraftCard(draft: Pending, onClick: () -> Unit, modifier: Modifier, transformation: SurfaceTransformation) {
    val tint = NoteTint.of(null)
    Card(
        onClick = onClick, modifier = modifier, transformation = transformation,
        colors = CardDefaults.cardColors(containerColor = tint.container, contentColor = tint.text)
    ) {
        Text((draft.action as WearAction.CreateNote).text, color = tint.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
        when (draft.state) {
            Pending.State.WAITING -> Caption(null, stringResource(R.string.note_waiting), MaterialTheme.colorScheme.primary)
            Pending.State.FAILED -> Caption(null, stringResource(R.string.note_failed), MaterialTheme.colorScheme.error)
            Pending.State.DELIVERED -> Unit
        }
    }
}

@Composable
private fun NoteCard(note: WearNote, onClick: () -> Unit, modifier: Modifier, transformation: SurfaceTransformation) {
    val tint = NoteTint.of(note.color)
    Card(
        onClick = onClick, modifier = modifier, transformation = transformation,
        colors = CardDefaults.cardColors(containerColor = tint.container, contentColor = tint.text)
    ) {
        if (note.locked) {
            Caption(R.drawable.ic_lock, stringResource(R.string.note_locked), tint.text)
            return@Card
        }
        if (note.title.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    note.title, Modifier.weight(1f, fill = false), color = tint.text,
                    fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                if (note.pinned) Icon(
                    painterResource(R.drawable.ic_pin), stringResource(R.string.note_pinned), Modifier.size(14.dp), tint.secondary
                )
            }
        }
        if (note.text.isNotEmpty()) {
            Text(note.text.take(PREVIEW_CHARS), color = tint.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        val open = note.items.filter { !it.done }
        open.take(PREVIEW_ITEMS).forEach { item ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(R.drawable.ic_box_unchecked), null, Modifier.size(14.dp), tint.secondary)
                Text(item.text, color = tint.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (open.size > PREVIEW_ITEMS) {
            val more = open.size - PREVIEW_ITEMS
            Caption(null, pluralStringResource(R.plurals.items_more, more, more), tint.secondary)
        }
        val done = note.items.size - open.size
        if (done > 0) Caption(null, pluralStringResource(R.plurals.items_done, done, done), tint.secondary)
        if (note.title.isEmpty() && note.text.isEmpty() && note.items.isEmpty()) {
            Text(stringResource(if (note.hasImages) R.string.note_image_only else R.string.note_empty), color = tint.secondary)
        }
        if (note.pinned && note.title.isEmpty()) Caption(R.drawable.ic_pin, stringResource(R.string.note_pinned), tint.secondary)
    }
}

/** Kleine Zeile unter dem Inhalt, wahlweise mit Symbol. */
@Composable
fun Caption(@DrawableRes icon: Int?, text: String, color: Color) {
    Row(
        Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(12.dp), color)
        Text(text, color = color, style = MaterialTheme.typography.bodySmall)
    }
}

private const val PREVIEW_CHARS = 300
private const val PREVIEW_ITEMS = 4
