package de.techkev.kept.watch.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.SuccessConfirmationDialog
import androidx.wear.compose.material3.confirmationDialogCurvedText
import androidx.wear.compose.material3.ConfirmationDialogDefaults
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import de.techkev.kept.watch.R
import de.techkev.kept.watch.data.PhoneLink
import de.techkev.kept.watch.data.WatchRepository
import de.techkev.kept.watch.data.WatchUpdate
import kotlinx.coroutines.flow.MutableStateFlow

@Composable
fun WatchApp(repository: WatchRepository, captureRequest: MutableStateFlow<Capture?>) = WatchTheme {
    val view by repository.view.collectAsStateWithLifecycle()
    val request by captureRequest.collectAsStateWithLifecycle()
    val update by WatchUpdate.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val navController = rememberSwipeDismissableNavController()
    var saved by rememberSaveable { mutableStateOf(false) }

    val capture = rememberNoteCapture { text ->
        repository.create(text)
        navController.popBackStack(ROUTE_NOTES, inclusive = false)
        saved = true
    }
    LaunchedEffect(request) {
        request?.let {
            captureRequest.value = null
            capture.start(it)
        }
    }

    AppScaffold {
        SwipeDismissableNavHost(navController, startDestination = ROUTE_NOTES) {
            composable(ROUTE_NOTES) {
                NotesScreen(
                    view = view,
                    onCapture = capture::start,
                    update = update.takeIf { view.data.offeredVersion > 0 && WatchUpdate.isNewer(context, view.data.offeredVersion) },
                    onUpdate = { WatchUpdate.start(context, view.data.offeredVersion) },
                    onRefresh = repository::refresh,
                    onOpenNote = { navController.navigate("note/$it") },
                    onOpenDraft = { navController.navigate("draft/$it") }
                )
            }
            composable("note/{id}", listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                val id = entry.arguments?.getLong("id")
                NoteScreen(
                    note = view.data.shownNotes.firstOrNull { it.id == id },
                    loaded = view.loaded,
                    onCheck = repository::setChecked
                )
            }
            composable("draft/{id}") { entry ->
                val id = entry.arguments?.getString("id").orEmpty()
                DraftScreen(
                    draft = view.data.drafts.firstOrNull { it.action.id == id },
                    onRetry = {
                        repository.retry(id)
                        navController.popBackStack()
                    },
                    onDelete = {
                        repository.discard(id)
                        navController.popBackStack()
                    },
                    // Inzwischen angekommen: Die Notiz steht jetzt in der Liste.
                    onGone = { navController.popBackStack(ROUTE_NOTES, inclusive = false) }
                )
            }
        }

        val message = stringResource(if (view.reach == PhoneLink.Reach.OK) R.string.saved else R.string.saved_waiting)
        val style = ConfirmationDialogDefaults.curvedTextStyle
        SuccessConfirmationDialog(
            visible = saved,
            onDismissRequest = { saved = false },
            curvedText = { confirmationDialogCurvedText(message, style) }
        )
    }
}

private const val ROUTE_NOTES = "notes"
