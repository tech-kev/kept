package de.techkev.kept.server

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import de.techkev.kept.R
import de.techkev.kept.i18n.KeptLanguage
import de.techkev.kept.network.ConnectionHeaders
import de.techkev.kept.ui.KeptTheme
import kotlinx.coroutines.launch

/**
 * Anmeldung an einem Server für den Umzug „Nur auf dem Gerät“ → Server.
 * Ergebnis: [EXTRA_CONNECTION_ID] einer [PreparedConnection].
 */
class ServerSignInActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(KeptLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        NativeOidcRedirect.awaiting = true
        NativeOidcRedirect.consume()
        setContent {
            KeptTheme {
                SignInFlow(
                    onCancel = ::finish,
                    onSignedIn = { connection ->
                        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_CONNECTION_ID, connection.connectionId))
                        finish()
                    }
                )
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) NativeOidcRedirect.awaiting = false
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CONNECTION_ID = "connectionId"
        fun intent(context: Context) = Intent(context, ServerSignInActivity::class.java)
    }
}

private sealed interface Step {
    data object Address : Step
    data class Credentials(val url: String, val oidc: ServerAuth.OidcConfig, val options: ConnectionOptionsState) : Step
}

@Composable
private fun SignInFlow(onCancel: () -> Unit, onSignedIn: (PreparedConnection) -> Unit) {
    var step by remember { mutableStateOf<Step>(Step.Address) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    SetupCard(
        icon = Icons.Outlined.CloudUpload,
        title = stringResource(R.string.signin_title),
        intro = stringResource(R.string.signin_intro)
    ) {
        when (val current = step) {
            Step.Address -> ServerUrlForm(
                initialUrl = ServerSettings.serverUrl(context) ?: "",
                primaryLabel = stringResource(R.string.action_next),
                onCancel = onCancel,
                onVerified = { url, options ->
                    scope.launch { step = Step.Credentials(url, ServerAuth.oidcConfig(context, url), options) }
                }
            )
            is Step.Credentials -> CredentialsForm(current.url, current.oidc, current.options, onCancel, onSignedIn)
        }
    }
}

// Texte werden nur in Callbacks und Effekten gelesen, nicht während der Komposition.
@Suppress("LocalContextGetResourceValueCall")
@Composable
private fun CredentialsForm(
    url: String,
    oidc: ServerAuth.OidcConfig,
    options: ConnectionOptionsState,
    onCancel: () -> Unit,
    onSignedIn: (PreparedConnection) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var totp by remember { mutableStateOf("") }
    var needsTotp by remember { mutableStateOf(false) }
    // SOF-29: SSO-Code, der noch auf den 2FA-Code des Kept-Kontos wartet.
    var pendingOidcCode by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val oidcResult by NativeOidcRedirect.latest.collectAsState()

    fun finish(outcome: ServerAuth.Outcome) {
        busy = false
        when (outcome) {
            is ServerAuth.Outcome.Success -> {
                // Zertifikat sofort merken; die Header übernimmt activateServer mit der Sitzung.
                ConnectionHeaders.origin(url)?.let {
                    de.techkev.kept.network.ClientCertificates.save(context, it, options.certificateAlias)
                }
                onSignedIn(PreparedConnection.create(url, outcome.token, outcome.user, options.enabledHeaderMap()))
            }
            ServerAuth.Outcome.TwoFactorRequired -> {
                needsTotp = true
                error = if (totp.isNotBlank()) context.getString(R.string.signin_totp_invalid) else null
            }
            is ServerAuth.Outcome.Failed -> error = outcome.message
        }
    }

    LaunchedEffect(oidcResult) {
        when (val result = oidcResult) {
            is NativeOidcRedirect.Result.Code -> {
                NativeOidcRedirect.consume()
                busy = true
                val outcome = ServerAuth.exchangeOidcCode(context, url, result.code)
                if (outcome == ServerAuth.Outcome.TwoFactorRequired) pendingOidcCode = result.code
                finish(outcome)
            }
            is NativeOidcRedirect.Result.Error -> {
                NativeOidcRedirect.consume()
                error = context.getString(R.string.signin_oidc_failed, result.error)
            }
            null -> Unit
        }
    }

    fun submit() {
        busy = true
        error = null
        val oidcCode = pendingOidcCode
        scope.launch {
            if (oidcCode == null) finish(ServerAuth.login(context, url, username.trim(), password, totp.takeIf { needsTotp }))
            // Ist der Code abgelaufen (60 s), meldet der Server das; der SSO-Knopf beginnt neu.
            else finish(ServerAuth.exchangeOidcCode(context, url, oidcCode, totp))
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(url, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        if (oidc.passwordLoginEnabled && pendingOidcCode == null) {
            OutlinedTextField(
                value = username,
                onValueChange = { username = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !busy && !needsTotp,
                label = { Text(stringResource(R.string.signin_username)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next)
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !busy && !needsTotp,
                label = { Text(stringResource(R.string.signin_password)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (!busy) submit() })
            )
        }
        if (needsTotp && (oidc.passwordLoginEnabled || pendingOidcCode != null)) {
            OutlinedTextField(
                value = totp,
                onValueChange = { totp = it.filter { c -> c.isLetterOrDigit() }.take(8); error = null },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !busy,
                label = { Text(stringResource(R.string.signin_totp)) },
                supportingText = { Text(stringResource(R.string.signin_totp_hint)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (!busy) submit() })
            )
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (oidc.enabled) {
            OutlinedButton(
                onClick = {
                    error = null
                    pendingOidcCode = null
                    needsTotp = false
                    SsoBrowser.open(context, ServerAuth.oidcStartUri(url))
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.signin_oidc, oidc.name.ifBlank { "SSO" }))
            }
        }
        SetupActions(
            primaryLabel = stringResource(R.string.signin_submit),
            busy = busy,
            primaryEnabled = if (pendingOidcCode != null) totp.length >= 6
                else oidc.passwordLoginEnabled && username.isNotBlank() && password.isNotEmpty() &&
                    (!needsTotp || totp.length >= 6),
            onPrimary = ::submit,
            onCancel = onCancel
        )
    }
}
