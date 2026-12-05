package de.techkev.kept.plugins

import android.Manifest
import com.getcapacitor.JSObject
import com.getcapacitor.PermissionState
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import com.getcapacitor.annotation.Permission
import com.getcapacitor.annotation.PermissionCallback
import de.techkev.kept.ai.CaptureContext
import de.techkev.kept.ai.LocalModel
import de.techkev.kept.ai.ModelPlanner
import de.techkev.kept.ai.NanoModel
import de.techkev.kept.ai.RulesPlanner
import de.techkev.kept.ai.VoiceCapture
import de.techkev.kept.location.LocationPermissions
import de.techkev.kept.location.LocationResolver
import de.techkev.kept.util.PluginRejection
import de.techkev.kept.util.jsObjectOf
import de.techkev.kept.util.respond
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Smart Capture: Diktat und Umwandlung eines Satzes in einen Aktionsplan.
 * Reihenfolge der Planer: Gemini Nano (falls vorhanden) → lokales Gemma-Modell
 * (falls installiert) → Regeln. Das Frontend prüft und führt den Plan aus.
 */
@CapacitorPlugin(
    name = "KeptSmartCapture",
    permissions = [Permission(alias = "microphone", strings = [Manifest.permission.RECORD_AUDIO])]
)
class KeptSmartCapturePlugin : Plugin() {

    private val voice by lazy {
        VoiceCapture(context) { text, isFinal, status, listening, error ->
            notifyListeners("voiceTranscript", jsObjectOf(
                "text" to text, "isFinal" to isFinal, "status" to status, "listening" to listening
            ).apply { error?.let { put("error", it) } })
        }
    }

    override fun handleOnDestroy() {
        voice.destroy()
        super.handleOnDestroy()
    }

    // ---------------------------------------------------------------------
    // Berechtigungen
    // ---------------------------------------------------------------------

    @PluginMethod
    override fun checkPermissions(call: PluginCall) = call.resolve(permissionStatus())

    @PluginMethod
    fun requestMicrophoneAccess(call: PluginCall) {
        if (getPermissionState("microphone") == PermissionState.GRANTED) return call.resolve(permissionStatus())
        requestPermissionForAlias("microphone", call, "microphoneResult")
    }

    @PermissionCallback
    private fun microphoneResult(call: PluginCall) = call.resolve(permissionStatus())

    /** Android kennt keine eigene Freigabe für Spracherkennung; das Mikrofon genügt. */
    @PluginMethod
    fun requestSpeechAccess(call: PluginCall) = call.resolve(permissionStatus())

    private fun permissionStatus(): JSObject {
        val microphone = when (getPermissionState("microphone")) {
            PermissionState.GRANTED -> "granted"
            PermissionState.DENIED -> "denied"
            else -> "prompt"
        }
        val available = voice.isAvailable()
        return jsObjectOf(
            "microphone" to microphone,
            "speechRecognition" to if (available) "granted" else "denied",
            "speechRecognitionAvailable" to available
        )
    }

    // ---------------------------------------------------------------------
    // Diktat
    // ---------------------------------------------------------------------

    @PluginMethod
    fun startVoiceCapture(call: PluginCall) {
        if (getPermissionState("microphone") != PermissionState.GRANTED) {
            return call.reject("Microphone permission is required.", "PERMISSION_DENIED")
        }
        if (!voice.isAvailable()) return call.reject("Speech recognition is not available on this device.", "UNAVAILABLE")
        val language = call.getString("locale")?.takeIf { it.isNotBlank() } ?: call.getString("language")
        voice.start(language?.replace('_', '-'))
        call.resolve(jsObjectOf("listening" to true, "text" to ""))
    }

    @PluginMethod
    fun stopVoiceCapture(call: PluginCall) {
        voice.stop { text ->
            call.resolve(jsObjectOf("text" to text, "isFinal" to true, "status" to "final", "listening" to false))
        }
    }

    @PluginMethod
    fun cancelVoiceCapture(call: PluginCall) {
        voice.cancel()
        call.resolve()
    }

    // ---------------------------------------------------------------------
    // Planung
    // ---------------------------------------------------------------------

    @PluginMethod
    fun getStatus(call: PluginCall) = respond(call, TAG) {
        val nano = NanoModel.status()
        val local = LocalModel.status(context)
        val provider = when {
            nano.available -> "gemini-nano"
            local.installed -> "local-model"
            else -> "rules"
        }
        jsObjectOf(
            "currentProvider" to provider,
            "available" to true,
            "nano" to nano.toJson(),
            "localModel" to local.toJson()
        )
    }

    @PluginMethod
    fun analyze(call: PluginCall) = respond(call, TAG) {
        val text = call.getString("text")?.trim()?.takeIf { it.isNotEmpty() } ?: throw PluginRejection("text is required")
        val zone = runCatching { ZoneId.of(call.getString("timezone") ?: "") }.getOrDefault(ZoneId.systemDefault())
        val language = call.getString("locale")?.takeIf { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag()
        val capture = CaptureContext.fromJson(call.getObject("context"), ZonedDateTime.now(zone), language, ::resolvePlace)

        var provider = "rules"
        val prompt = ModelPlanner.prompt(text, capture)
        val modelPlan = NanoModel.generate(prompt)?.let { ModelPlanner.parse(it, text, capture) }?.also { provider = "gemini-nano" }
            ?: LocalModel.generate(context, prompt)?.let { ModelPlanner.parse(it, text, capture) }?.also { provider = "local-model" }
        val plan = modelPlan ?: RulesPlanner.plan(text, capture)
        jsObjectOf("actionPlan" to plan, "transcript" to text, "text" to text, "provider" to provider)
    }

    private fun resolvePlace(phrase: String): CaptureContext.Place? {
        val result = LocationResolver.resolve(context, phrase, emptyList(), LocationPermissions.status(context).foreground, null)
        val location = when (result) {
            is LocationResolver.Result.Found -> result.location
            is LocationResolver.Result.Ambiguous -> result.candidates.firstOrNull()
            else -> null
        } ?: return null
        return CaptureContext.Place(location.displayName, null, location.latitude, location.longitude, location.radiusMeters)
    }

    companion object {
        private const val TAG = "KeptSmartCapture"
    }
}

/** Download und Verwaltung des lokalen Gemma-Modells. */
@CapacitorPlugin(name = "KeptModelManager")
class KeptModelManagerPlugin : Plugin() {

    @PluginMethod
    fun getStatus(call: PluginCall) = call.resolve(JSObject.fromJSONObject(LocalModel.status(context).toJson()))

    @PluginMethod
    fun downloadModel(call: PluginCall) = respond(call, "KeptModelManager") {
        JSObject.fromJSONObject(LocalModel.download(context).toJson())
    }

    @PluginMethod
    fun deleteModel(call: PluginCall) = respond(call, "KeptModelManager") {
        LocalModel.delete(context)
        null
    }
}
