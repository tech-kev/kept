package de.techkev.kept.server

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import de.techkev.kept.R
import de.techkev.kept.network.ConnectionHeaders
import de.techkev.kept.network.NativeHttp
import kotlinx.coroutines.launch

/** Rahmen der nativen Einrichtungsbildschirme: zentrierte Karte mit Symbol und Titel. */
@Composable
fun SetupCard(
    icon: ImageVector,
    title: String,
    intro: String?,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            Card(
                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(top = 32.dp),
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(40.dp))
                    Text(title, style = MaterialTheme.typography.headlineSmall)
                    if (intro != null) {
                        Text(intro, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    content()
                }
            }
        }
    }
}

/** Zeile mit Abbrechen und einer Hauptaktion samt Ladeanzeige. */
@Composable
fun SetupActions(
    primaryLabel: String,
    busy: Boolean,
    primaryEnabled: Boolean,
    onPrimary: () -> Unit,
    onCancel: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = onCancel, enabled = !busy) { Text(stringResource(R.string.action_cancel)) }
        Spacer(Modifier.size(8.dp))
        Button(onClick = onPrimary, enabled = !busy && primaryEnabled) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(8.dp))
            }
            Text(primaryLabel)
        }
    }
}

/**
 * Eingabe und Prüfung der Serveradresse. Fragt bei HTTP und bei einem Server
 * ohne Konten nach und meldet die geprüfte Basis-URL über [onVerified].
 */
// Texte werden nur in Callbacks gelesen, nicht während der Komposition.
@Suppress("LocalContextGetResourceValueCall")
@Composable
fun ServerUrlForm(
    initialUrl: String,
    primaryLabel: String,
    onCancel: () -> Unit,
    onVerified: (url: String, options: ConnectionOptionsState) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf(initialUrl) }
    val options = remember { ConnectionOptionsState.load(context, initialUrl.ifBlank { null }) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmCleartext by remember { mutableStateOf<String?>(null) }
    var confirmEmptyServer by remember { mutableStateOf<String?>(null) }

    fun verify(url: String) {
        busy = true
        error = null
        NativeHttp.draft = ConnectionHeaders.origin(url)?.let {
            NativeHttp.Draft(it, options.enabledHeaderMap(), options.certificateAlias)
        }
        scope.launch {
            val result = ServerCheck.check(context, url)
            busy = false
            if (result is ServerCheck.Result.Ok) {
                if (result.hasUsers) onVerified(url, options) else confirmEmptyServer = url
            } else {
                error = checkMessage(context, result)
            }
        }
    }

    fun submit() {
        val url = ServerSettings.normalize(input)
        when {
            url == null -> error = context.getString(R.string.server_error_invalid_url)
            options.problems.isNotEmpty() -> options.expanded = true
            ServerSettings.isCleartext(url) -> confirmCleartext = url
            else -> verify(url)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it; error = null },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !busy,
            label = { Text(stringResource(R.string.server_setup_url_label)) },
            placeholder = { Text("https://kept.example.com") },
            isError = error != null,
            supportingText = error?.let { message -> { Text(message) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (!busy) submit() })
        )
        ConnectionOptionsSection(options, ServerSettings.normalize(input), enabled = !busy)
        SetupActions(primaryLabel, busy, input.isNotBlank(), ::submit, onCancel)
    }

    confirmCleartext?.let { url ->
        AlertDialog(
            onDismissRequest = { confirmCleartext = null },
            title = { Text(stringResource(R.string.server_cleartext_title)) },
            text = { Text(stringResource(R.string.server_cleartext_text, url)) },
            confirmButton = {
                TextButton(onClick = { confirmCleartext = null; verify(url) }) {
                    Text(stringResource(R.string.server_cleartext_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmCleartext = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    confirmEmptyServer?.let { url ->
        AlertDialog(
            onDismissRequest = { confirmEmptyServer = null },
            title = { Text(stringResource(R.string.server_empty_title)) },
            text = { Text(stringResource(R.string.server_empty_text)) },
            confirmButton = {
                TextButton(onClick = { confirmEmptyServer = null; onVerified(url, options) }) { Text(primaryLabel) }
            },
            dismissButton = {
                TextButton(onClick = { confirmEmptyServer = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}

fun checkMessage(context: Context, result: ServerCheck.Result): String = when (result) {
    is ServerCheck.Result.Ok -> ""
    ServerCheck.Result.UnknownHost -> context.getString(R.string.server_error_unknown_host)
    is ServerCheck.Result.Unreachable -> context.getString(R.string.server_error_unreachable, result.detail)
    is ServerCheck.Result.Certificate -> context.getString(R.string.server_error_certificate, result.detail)
    is ServerCheck.Result.Blocked -> context.getString(R.string.server_error_blocked, result.code)
    is ServerCheck.Result.HttpError -> context.getString(R.string.server_error_http, result.code)
    ServerCheck.Result.NotKept -> context.getString(R.string.server_error_not_kept)
}
