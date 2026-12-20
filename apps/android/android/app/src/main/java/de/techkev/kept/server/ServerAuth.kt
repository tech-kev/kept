package de.techkev.kept.server

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Native Anmeldung an einem Kept-Server. Wird für den Umzug vom Nur-Gerät-Modus
 * auf einen Server gebraucht (KeptWorkspace.prepareServerConnection); dort lädt
 * das Frontend die Notizen selbst hoch und braucht nur Token und Adresse.
 */
object ServerAuth {
    const val OIDC_RETURN_URL = "kept://auth/oidc"

    data class OidcConfig(val enabled: Boolean, val name: String, val passwordLoginEnabled: Boolean)

    sealed interface Outcome {
        data class Success(val token: String, val user: JSONObject) : Outcome
        data object TwoFactorRequired : Outcome
        data class Failed(val message: String) : Outcome
    }

    suspend fun oidcConfig(context: Context, baseUrl: String): OidcConfig = withContext(Dispatchers.IO) {
        val response = runCatching { ServerHttp.request(context, "$baseUrl/api/auth/oidc/config") }.getOrNull()
        val json = response?.takeIf { it.ok }?.let { runCatching { JSONObject(it.body) }.getOrNull() }
        OidcConfig(
            enabled = json?.optBoolean("enabled") == true,
            name = json?.optString("name").orEmpty(),
            passwordLoginEnabled = json?.optBoolean("passwordLoginEnabled", true) ?: true
        )
    }

    suspend fun login(context: Context, baseUrl: String, username: String, password: String, totp: String?): Outcome {
        val body = JSONObject().put("username", username).put("password", password)
        if (!totp.isNullOrBlank()) body.put("totpToken", totp.trim())
        return post(context, "$baseUrl/api/auth/login", body)
    }

    suspend fun exchangeOidcCode(context: Context, baseUrl: String, code: String, totp: String? = null): Outcome {
        val body = JSONObject().put("code", code)
        // SOF-29: Kept-2FA, wenn der Provider keine MFA gemeldet hat (amr).
        if (!totp.isNullOrBlank()) body.put("totpToken", totp.trim())
        return post(context, "$baseUrl/api/auth/oidc/exchange", body)
    }

    fun oidcStartUri(baseUrl: String): Uri =
        Uri.parse("$baseUrl/api/auth/oidc/start").buildUpon()
            .appendQueryParameter("return_url", OIDC_RETURN_URL)
            .build()

    private suspend fun post(context: Context, url: String, body: JSONObject): Outcome = withContext(Dispatchers.IO) {
        val response = try {
            ServerHttp.request(context, url, method = "POST", jsonBody = body.toString())
        } catch (error: IOException) {
            return@withContext Outcome.Failed(error.message ?: error.javaClass.simpleName)
        }
        val json = runCatching { JSONObject(response.body) }.getOrNull()
        when {
            response.ok && json != null && json.optString("token").isNotEmpty() && json.optJSONObject("user") != null ->
                Outcome.Success(json.getString("token"), json.getJSONObject("user"))
            json?.optBoolean("requires2FA") == true -> Outcome.TwoFactorRequired
            else -> Outcome.Failed(json?.optString("error")?.takeIf { it.isNotBlank() } ?: "HTTP ${response.code}")
        }
    }

    /** Sitzungsobjekt im Format von AuthService.storeLoginResult (localStorage „gk_session“). */
    fun sessionJson(token: String, user: JSONObject): String = JSONObject().apply {
        put("token", token)
        put("id", user.opt("id"))
        put("username", user.optString("username"))
        put("displayName", user.opt("displayName") ?: JSONObject.NULL)
        put("role", user.optString("role"))
        put("theme", user.optString("theme").ifEmpty { "light" })
        put("defaultNoteColor", user.optString("defaultNoteColor"))
        put("followSystemTheme", user.optBoolean("followSystemTheme"))
        put("language", user.optString("language").ifEmpty { "system" })
        put("languagePreferencesSupported", user.optBoolean("languagePreferencesSupported"))
        put("avatarDataUrl", user.optString("avatarDataUrl"))
        put("avatarPreset", user.optString("avatarPreset").ifEmpty { "cat" })
        put("showPastReminders", user.optBoolean("showPastReminders"))
        put("inheritSharedLabels", user.optBoolean("inheritSharedLabels", true))
        put("inheritSharedBinders", user.optBoolean("inheritSharedBinders", true))
        put("totpEnabled", user.opt("totpEnabled") ?: false)
        put("hasBackupCodes", user.opt("hasBackupCodes") ?: false)
        put("demoNotesCreatedAt", user.opt("demoNotesCreatedAt") ?: JSONObject.NULL)
    }.toString()
}

/** Ergebnis einer nativen Anmeldung, bis das Frontend den Umzug abschließt. */
data class PreparedConnection(
    val connectionId: String,
    val url: String,
    val accountId: Long,
    val token: String,
    val sessionJson: String,
    val headers: Map<String, String>
) {
    companion object {
        private val prepared = ConcurrentHashMap<String, PreparedConnection>()

        fun create(url: String, token: String, user: JSONObject, headers: Map<String, String>) = PreparedConnection(
            connectionId = UUID.randomUUID().toString(),
            url = url,
            accountId = user.optLong("id"),
            token = token,
            sessionJson = ServerAuth.sessionJson(token, user),
            headers = headers
        ).also { prepared[it.connectionId] = it }

        fun get(connectionId: String): PreparedConnection? = prepared[connectionId]
        fun remove(connectionId: String) = prepared.remove(connectionId)
    }
}

/**
 * Nimmt die Rückleitung kept://auth/oidc entgegen, solange eine native Anmeldung
 * läuft. Sonst geht der Link an das Frontend (Capacitor-Ereignis appUrlOpen).
 */
object NativeOidcRedirect {
    sealed interface Result {
        data class Code(val code: String) : Result
        data class Error(val error: String) : Result
    }

    @Volatile
    var awaiting = false

    private val results = MutableStateFlow<Result?>(null)
    val latest: StateFlow<Result?> = results

    fun consume() {
        results.value = null
    }

    /** true, wenn der Intent zur nativen Anmeldung gehörte. */
    fun handle(intent: Intent): Boolean {
        val data = intent.data ?: return false
        if (!awaiting || data.scheme != "kept" || data.host != "auth" || data.path != "/oidc") return false
        val code = data.getQueryParameter("oidc_code")
        results.value = if (!code.isNullOrBlank()) Result.Code(code)
        else Result.Error(data.getQueryParameter("oidc_error") ?: "oidc_failed")
        return true
    }
}
