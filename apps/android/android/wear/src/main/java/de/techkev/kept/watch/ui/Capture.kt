package de.techkev.kept.watch.ui

import android.app.RemoteInput
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.wear.input.RemoteInputIntentHelper
import androidx.wear.input.wearableExtender
import de.techkev.kept.watch.R
import java.util.Locale

/** Wie eine neue Notiz entsteht. */
enum class Capture { VOICE, TEXT }

/**
 * Notiz über die Systemdialoge der Uhr erfassen: Diktat oder Texteingabe
 * (Tastatur, Diktat und Emojis, je nach eingestellter Eingabe-App).
 */
class NoteCapture(
    private val context: Context,
    private val launcher: ManagedActivityResultLauncher<Intent, ActivityResult>
) {
    fun start(capture: Capture) {
        val intents = when (capture) {
            // Ohne Spracherkennung gleich zur Texteingabe, die hat meist ein eigenes Mikrofon.
            Capture.VOICE -> listOf(voiceIntent(), textIntent())
            Capture.TEXT -> listOf(textIntent())
        }
        for (intent in intents) {
            try {
                launcher.launch(intent)
                return
            } catch (_: ActivityNotFoundException) {
                continue
            }
        }
        Toast.makeText(context, R.string.input_missing, Toast.LENGTH_LONG).show()
    }

    private fun voiceIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        .putExtra(RecognizerIntent.EXTRA_PROMPT, context.getString(R.string.prompt_new_note))

    private fun textIntent(): Intent {
        val input = RemoteInput.Builder(KEY_TEXT)
            .setLabel(context.getString(R.string.prompt_new_note))
            .wearableExtender {
                setEmojisAllowed(true)
                setInputActionType(EditorInfo.IME_ACTION_DONE)
            }
            .build()
        return RemoteInputIntentHelper.createActionRemoteInputIntent().also {
            RemoteInputIntentHelper.putRemoteInputsExtra(it, listOf(input))
        }
    }

    companion object {
        private const val KEY_TEXT = "note"

        fun textFrom(data: Intent?): String? {
            if (data == null) return null
            val spoken = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            val typed = RemoteInput.getResultsFromIntent(data)?.getCharSequence(KEY_TEXT)?.toString()
            return (spoken ?: typed)?.trim()?.takeIf { it.isNotEmpty() }
        }
    }
}

@Composable
fun rememberNoteCapture(onText: (String) -> Unit): NoteCapture {
    val context = LocalContext.current
    val current = rememberUpdatedState(onText)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        NoteCapture.textFrom(result.data)?.let { current.value(it) }
    }
    return remember(context, launcher) { NoteCapture(context, launcher) }
}
