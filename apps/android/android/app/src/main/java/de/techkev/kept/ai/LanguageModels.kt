package de.techkev.kept.ai

import android.content.Context
import android.util.Log
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection

/**
 * Lokales Sprachmodell (Gemma 3 1B, int4) für Smart Capture auf Geräten ohne
 * Gemini Nano. Wird auf Wunsch heruntergeladen (~555 MB) und läuft vollständig
 * auf dem Gerät (MediaPipe LLM Inference).
 */
object LocalModel {
    const val NAME = "gemma3-1b-it-int4"
    const val VERSION = "1.0.0"
    const val SIZE_BYTES = 554_661_243L
    private const val DOWNLOAD_URL = "https://huggingface.co/typosbro/Gemma3-1B-IT/resolve/main/gemma3-1b-it-int4.task?download=true"
    private const val TAG = "LocalModel"

    data class Status(
        val installed: Boolean,
        val downloading: Boolean,
        val progress: Double?,
        val error: String?
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("installed", installed)
            put("downloading", downloading)
            progress?.let { put("downloadProgress", it) }
            put("modelName", NAME)
            put("modelVersion", VERSION)
            put("sizeBytes", SIZE_BYTES)
            error?.let { put("error", it) }
        }
    }

    @Volatile private var downloading = false
    @Volatile private var progress: Double? = null
    @Volatile private var lastError: String? = null
    private val downloadLock = Mutex()
    private val inferenceLock = Mutex()
    private var engine: LlmInference? = null

    private fun file(context: Context) = File(File(context.filesDir, "models"), "$NAME.task")

    fun isInstalled(context: Context): Boolean = file(context).let { it.isFile && it.length() == SIZE_BYTES }

    fun status(context: Context) = Status(isInstalled(context), downloading, progress ?: if (isInstalled(context)) 1.0 else null, lastError)

    /** Lädt das Modell herunter (setzt abgebrochene Downloads fort) und wartet bis zum Ende. */
    suspend fun download(context: Context): Status = downloadLock.withLock {
        if (isInstalled(context)) return status(context)
        withContext(Dispatchers.IO) {
            downloading = true
            lastError = null
            val target = file(context)
            val partial = File(target.parentFile, "${target.name}.part")
            try {
                target.parentFile?.mkdirs()
                var connection = open(DOWNLOAD_URL, partial.length())
                if (connection.responseCode == 416) {
                    partial.delete()
                    connection = open(DOWNLOAD_URL, 0)
                }
                val resumed = connection.responseCode == 206
                if (!resumed) partial.delete()
                if (connection.responseCode !in 200..299) error("HTTP ${connection.responseCode}")
                var written = partial.length()
                connection.inputStream.use { input ->
                    FileOutputStream(partial, resumed).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                            progress = (written.toDouble() / SIZE_BYTES).coerceIn(0.0, 0.999)
                        }
                        output.fd.sync()
                    }
                }
                if (partial.length() != SIZE_BYTES) error("The download is incomplete (${partial.length()} bytes).")
                if (!partial.renameTo(target)) error("The model file could not be saved.")
                progress = 1.0
            } catch (error: Exception) {
                Log.w(TAG, "download failed", error)
                lastError = error.message ?: error.javaClass.simpleName
            } finally {
                downloading = false
            }
        }
        status(context)
    }

    suspend fun delete(context: Context) = inferenceLock.withLock {
        engine?.close()
        engine = null
        file(context).delete()
        File(file(context).parentFile, "${file(context).name}.part").delete()
        progress = null
        lastError = null
    }

    /** Antwort des Modells auf [prompt]; null, wenn das Modell fehlt oder scheitert. */
    suspend fun generate(context: Context, prompt: String): String? = inferenceLock.withLock {
        if (!isInstalled(context)) return null
        withContext(Dispatchers.Default) {
            runCatching {
                val llm = engine ?: LlmInference.createFromOptions(
                    context.applicationContext,
                    LlmInference.LlmInferenceOptions.builder()
                        .setModelPath(file(context).absolutePath)
                        .setMaxTokens(1280)
                        .build()
                ).also { engine = it }
                llm.generateResponse("<start_of_turn>user\n$prompt<end_of_turn>\n<start_of_turn>model\n")
            }.onFailure { Log.w(TAG, "inference failed", it) }.getOrNull()
        }
    }

    private fun open(url: String, offset: Long): HttpURLConnection =
        (java.net.URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "KeptAndroid-tech-kev/1.0")
            if (offset > 0) setRequestProperty("Range", "bytes=$offset-")
        }
}

/** Gemini Nano über ML Kit GenAI (nur auf Geräten mit AICore, z. B. Pixel 9 und neuer). */
object NanoModel {
    private const val TAG = "NanoModel"

    data class Status(val available: Boolean, val downloading: Boolean, val baseModelName: String?, val reason: String?, val code: String) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("available", available)
            put("provider", "gemini-nano")
            put("downloading", downloading)
            baseModelName?.let { put("baseModelName", it) }
            reason?.let { put("reasonUnavailable", it) }
            put("statusCode", code)
        }
    }

    private val client: GenerativeModel? by lazy { runCatching { Generation.getClient() }.getOrNull() }

    suspend fun status(): Status {
        val model = client ?: return Status(false, false, null, "Gemini Nano is not supported on this device.", "UNAVAILABLE")
        return try {
            when (model.checkStatus()) {
                FeatureStatus.AVAILABLE -> Status(true, false, runCatching { model.getBaseModelName() }.getOrNull(), null, "AVAILABLE")
                FeatureStatus.DOWNLOADING -> Status(false, true, null, "Gemini Nano is still downloading.", "DOWNLOADING")
                FeatureStatus.DOWNLOADABLE -> Status(false, false, null, "Gemini Nano can be downloaded by the system.", "DOWNLOADABLE")
                else -> Status(false, false, null, "Gemini Nano is not available on this device.", "UNAVAILABLE")
            }
        } catch (error: Exception) {
            Status(false, false, null, error.message ?: "Gemini Nano is not available.", "UNAVAILABLE")
        }
    }

    suspend fun generate(prompt: String): String? {
        val model = client ?: return null
        return try {
            if (model.checkStatus() != FeatureStatus.AVAILABLE) return null
            model.generateContent(prompt).candidates.firstOrNull()?.text
        } catch (error: Exception) {
            Log.w(TAG, "generation failed", error)
            null
        }
    }
}
