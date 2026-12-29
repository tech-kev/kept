package de.techkev.kept.watch.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CheckboxButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import de.techkev.kept.watch.R
import de.techkev.kept.watch.data.Pending
import de.techkev.kept.wear.WearAction
import de.techkev.kept.wear.WearNote

/** Ganze Notiz zum Lesen, Checklisten lassen sich abhaken. */
@Composable
fun NoteScreen(note: WearNote?, loaded: Boolean, onCheck: (WearNote, Long, Boolean) -> Unit) {
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    // Absatzweise, damit auch lange Texte flüssig scrollen.
    val paragraphs = remember(note?.text) { note?.text?.let(::splitParagraphs).orEmpty() }
    // Erledigtes ans Ende, wie in der Handy-App. Solange die Notiz offen ist, bleibt die
    // Reihenfolge stehen: Sonst spränge die Liste beim Abhaken jedes Mal ans Ende.
    val order = remember(note?.id) {
        note?.items.orEmpty().sortedBy { it.done }.withIndex().associate { (index, item) -> item.id to index }
    }
    val items = remember(note?.items) { note?.items.orEmpty().sortedBy { order[it.id] ?: Int.MAX_VALUE } }

    ScreenScaffold(scrollState = listState) { padding ->
        TransformingLazyColumn(state = listState, contentPadding = padding) {
            when {
                note == null -> if (loaded) {
                    roundTop()
                    hint("gone", R.string.note_gone)
                }
                note.locked -> {
                    item { ListHeader { Text(stringResource(R.string.note_locked)) } }
                    hint("locked", R.string.note_locked_text)
                }
                else -> {
                    if (note.title.isEmpty()) roundTop() else item(key = "title") {
                        ListHeader(Modifier.transformedHeight(this, spec)) { Text(note.title, textAlign = TextAlign.Center) }
                    }
                    items(paragraphs.size, key = { "text-$it" }) { index ->
                        Text(
                            paragraphs[index], Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                    items(items, key = { "item-${it.id}" }) { item ->
                        CheckboxButton(
                            checked = item.done,
                            onCheckedChange = { onCheck(note, item.id, it) },
                            enabled = !note.readOnly,
                            modifier = Modifier.fillMaxWidth().padding(start = (item.indent * 10).dp).transformedHeight(this, spec),
                            transformation = SurfaceTransformation(spec)
                        ) {
                            Text(item.text, textDecoration = if (item.done) TextDecoration.LineThrough else null)
                        }
                    }
                    if (note.hasImages) hint("images", R.string.note_images)
                    if (note.truncated) hint("truncated", R.string.note_truncated)
                    if (!note.hasImages && paragraphs.isEmpty() && items.isEmpty() && note.title.isEmpty()) hint("empty", R.string.note_empty)
                }
            }
        }
    }
}

/** Neue Notiz, die noch auf der Uhr liegt oder abgelehnt wurde. */
@Composable
fun DraftScreen(draft: Pending?, onRetry: () -> Unit, onDelete: () -> Unit, onGone: () -> Unit) {
    if (draft == null) LaunchedEffect(Unit) { onGone() }
    val listState = rememberTransformingLazyColumnState()
    val failed = draft?.state == Pending.State.FAILED
    ScreenScaffold(scrollState = listState) { padding ->
        TransformingLazyColumn(state = listState, contentPadding = padding) {
            if (draft == null) return@TransformingLazyColumn
            roundTop()
            item {
                Text(
                    stringResource(if (failed) R.string.note_failed_text else R.string.note_waiting),
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp), textAlign = TextAlign.Center,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            item {
                Text(
                    (draft.action as WearAction.CreateNote).text, Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    style = MaterialTheme.typography.bodyLarge
                )
            }
            if (failed) {
                item { Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_retry)) } }
                item { FilledTonalButton(onClick = onDelete, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_delete)) } }
            }
        }
    }
}

/** Abstand statt Überschrift: Ganz oben ist das runde Display zu schmal für Text. */
private fun TransformingLazyColumnScope.roundTop() = item(key = "top") { Spacer(Modifier.height(28.dp)) }

private fun TransformingLazyColumnScope.hint(key: String, text: Int) = item(key = key) {
    Text(
        stringResource(text), Modifier.fillMaxWidth().padding(horizontal = 12.dp), textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall
    )
}

/** Zerlegt an Zeilenumbrüchen und teilt überlange Absätze an Wortgrenzen. */
fun splitParagraphs(text: String, limit: Int = 400): List<String> = text.split(Regex("\n+")).flatMap { line ->
    val parts = mutableListOf<String>()
    var rest = line.trim()
    while (rest.length > limit) {
        val cut = rest.lastIndexOf(' ', limit).takeIf { it > 0 } ?: limit
        parts += rest.substring(0, cut)
        rest = rest.substring(cut).trim()
    }
    if (rest.isNotEmpty()) parts += rest
    parts
}
