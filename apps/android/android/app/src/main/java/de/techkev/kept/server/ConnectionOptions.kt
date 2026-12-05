package de.techkev.kept.server

import android.app.Activity
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import de.techkev.kept.R
import de.techkev.kept.network.ClientCertificates
import de.techkev.kept.network.ConnectionHeaders

/**
 * Optionen für Server hinter einem Zugangs-Gateway: zusätzliche Header und ein
 * Client-Zertifikat. Werden bei der Verbindungsprüfung schon verwendet und erst
 * nach erfolgreicher Prüfung gespeichert.
 */
@Stable
class ConnectionOptionsState(initialHeaders: List<ConnectionHeaders.Entry>, initialAlias: String?) {
    val headers = mutableStateListOf<ConnectionHeaders.Entry>().apply { addAll(initialHeaders) }
    var certificateAlias by mutableStateOf(initialAlias)
    var expanded by mutableStateOf(initialHeaders.isNotEmpty() || initialAlias != null)

    val activeHeaders: List<ConnectionHeaders.Entry>
        get() = headers.filterNot { it.name.isBlank() && it.value.isBlank() }

    val problems: Map<Int, ConnectionHeaders.Problem>
        get() = ConnectionHeaders.validate(headers.toList().map { if (it.name.isBlank() && it.value.isBlank()) it.copy(name = "x", value = "x") else it })

    fun enabledHeaderMap(): Map<String, String> = activeHeaders.filter { it.enabled }.associate { it.name.trim() to it.value }

    /** Nach erfolgreicher Prüfung dauerhaft übernehmen. */
    fun persist(context: Context, url: String) {
        ConnectionHeaders.saveAll(context, activeHeaders)
        ConnectionHeaders.origin(url)?.let { ClientCertificates.save(context, it, certificateAlias) }
    }

    companion object {
        fun load(context: Context, url: String?): ConnectionOptionsState = ConnectionOptionsState(
            ConnectionHeaders.load(context),
            url?.let(ConnectionHeaders::origin)?.let { ClientCertificates.alias(context, it) }
        )
    }
}

@Composable
fun ConnectionOptionsSection(state: ConnectionOptionsState, url: String?, enabled: Boolean) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { state.expanded = !state.expanded }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.connection_advanced), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Icon(if (state.expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
        }
        if (!state.expanded) return@Column

        Text(
            stringResource(R.string.connection_headers_intro),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val problems = state.problems
        state.headers.forEachIndexed { index, entry ->
            HeaderRow(
                entry = entry,
                problem = problems[index],
                enabled = enabled,
                onChange = { state.headers[index] = it },
                onRemove = { state.headers.removeAt(index) }
            )
        }
        if (state.headers.size < ConnectionHeaders.MAX_ENTRIES) {
            TextButton(onClick = { state.headers.add(ConnectionHeaders.Entry("", "", true)) }, enabled = enabled) {
                Text(stringResource(R.string.connection_add_header))
            }
        }

        Text(stringResource(R.string.connection_certificate), style = MaterialTheme.typography.titleSmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                state.certificateAlias ?: stringResource(R.string.connection_certificate_none),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = {
                    val activity = context as? Activity ?: return@TextButton
                    val uri = url?.let(Uri::parse)
                    ClientCertificates.choose(activity, uri?.host, uri?.port ?: -1, state.certificateAlias) { alias ->
                        activity.runOnUiThread { if (alias != null) state.certificateAlias = alias }
                    }
                },
                enabled = enabled
            ) { Text(stringResource(R.string.connection_certificate_choose)) }
            if (state.certificateAlias != null) {
                IconButton(onClick = { state.certificateAlias = null }, enabled = enabled) {
                    Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.connection_certificate_remove))
                }
            }
        }
    }
}

@Composable
private fun HeaderRow(
    entry: ConnectionHeaders.Entry,
    problem: ConnectionHeaders.Problem?,
    enabled: Boolean,
    onChange: (ConnectionHeaders.Entry) -> Unit,
    onRemove: () -> Unit
) {
    val message = problem?.let { problemText(it) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = entry.name,
                onValueChange = { onChange(entry.copy(name = it)) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                enabled = enabled,
                isError = message != null,
                label = { Text(stringResource(R.string.connection_header_name)) }
            )
            Switch(
                checked = entry.enabled,
                onCheckedChange = { onChange(entry.copy(enabled = it)) },
                enabled = enabled,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
            IconButton(onClick = onRemove, enabled = enabled) {
                Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.connection_remove_header))
            }
        }
        var visible by remember { mutableStateOf(false) }
        OutlinedTextField(
            value = entry.value,
            onValueChange = { onChange(entry.copy(value = it)) },
            modifier = Modifier.fillMaxWidth().clickable { visible = !visible },
            singleLine = true,
            enabled = enabled,
            isError = message != null,
            label = { Text(stringResource(R.string.connection_header_value)) },
            visualTransformation = if (visible) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
            supportingText = message?.let { text -> { Text(text) } }
        )
    }
}

@Composable
private fun problemText(problem: ConnectionHeaders.Problem): String = when (problem) {
    ConnectionHeaders.Problem.EmptyName -> stringResource(R.string.connection_problem_empty_name)
    ConnectionHeaders.Problem.EmptyValue -> stringResource(R.string.connection_problem_empty_value)
    is ConnectionHeaders.Problem.InvalidName -> stringResource(R.string.connection_problem_invalid_name)
    is ConnectionHeaders.Problem.BlockedName -> stringResource(R.string.connection_problem_blocked, problem.name)
    is ConnectionHeaders.Problem.DuplicateName -> stringResource(R.string.connection_problem_duplicate, problem.name)
    ConnectionHeaders.Problem.TooMany -> stringResource(R.string.connection_problem_too_many, ConnectionHeaders.MAX_ENTRIES)
}
