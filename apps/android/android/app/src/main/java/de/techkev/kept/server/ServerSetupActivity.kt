package de.techkev.kept.server

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.ui.res.stringResource
import de.techkev.kept.R
import de.techkev.kept.i18n.KeptLanguage
import de.techkev.kept.network.NativeHttp
import de.techkev.kept.ui.KeptTheme

/**
 * Einrichtung der Serververbindung. Wird vom Frontend über
 * KeptWorkspace.chooseServer() geöffnet; bei Erfolg lädt die App neu
 * und zeigt die Anmeldung des Servers.
 */
class ServerSetupActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(KeptLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val initial = ServerSettings.serverUrl(this) ?: ""
        setContent {
            KeptTheme {
                SetupCard(
                    icon = Icons.Outlined.Dns,
                    title = stringResource(R.string.server_setup_title),
                    intro = stringResource(R.string.server_setup_intro)
                ) {
                    ServerUrlForm(
                        initialUrl = initial,
                        primaryLabel = stringResource(R.string.server_setup_connect),
                        onCancel = ::finish,
                        onVerified = { url, options ->
                            options.persist(this@ServerSetupActivity, url)
                            NativeHttp.draft = null
                            ServerSettings.save(this@ServerSetupActivity, url)
                            setResult(Activity.RESULT_OK)
                            finish()
                        }
                    )
                }
            }
        }
    }

    companion object {
        fun intent(context: Context) = Intent(context, ServerSetupActivity::class.java)
    }
}
