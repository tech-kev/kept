package de.techkev.kept.ai

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Diktat für Smart Capture über die Android-Spracherkennung (wenn möglich auf dem Gerät).
 * Android beendet die Erkennung nach einer Sprechpause; solange nicht gestoppt wird,
 * hört die Aufnahme danach weiter zu und hängt die Sätze aneinander.
 */
class VoiceCapture(
    private val context: Context,
    private val onUpdate: (text: String, isFinal: Boolean, status: String, listening: Boolean, error: String?) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var language: String? = null
    private val finished = StringBuilder()
    private var partial = ""
    private var active = false
    private var stopping = false
    private var stopCallback: ((String) -> Unit)? = null

    val text: String get() = listOf(finished.toString().trim(), partial.trim()).filter { it.isNotEmpty() }.joinToString(" ")

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context) ||
        (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context))

    fun start(languageTag: String?) = main.post {
        cancelInternal()
        finished.clear()
        partial = ""
        language = languageTag
        active = true
        stopping = false
        onUpdate("", false, "starting", true, null)
        listen()
    }

    /** Beendet die Aufnahme und liefert den fertigen Text (nach höchstens 3 s). */
    fun stop(callback: (String) -> Unit) = main.post {
        if (!active) {
            callback(text)
            return@post
        }
        stopping = true
        stopCallback = callback
        onUpdate(text, false, "transcribing", false, null)
        recognizer?.stopListening()
        main.postDelayed({ finish() }, 3000)
    }

    fun cancel() = main.post {
        cancelInternal()
        onUpdate(text, false, "cancelled", false, null)
    }

    private fun listen() {
        val speech = recognizer ?: create().also { recognizer = it }
        speech.setRecognitionListener(listener)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            language?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
            if (Build.VERSION.SDK_INT >= 33) putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500)
        }
        speech.startListening(intent)
    }

    private fun create(): SpeechRecognizer =
        if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = onUpdate(text, false, "listening", true, null)
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onPartialResults(partialResults: Bundle?) {
            partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            onUpdate(text, false, "listening", true, null)
        }

        override fun onResults(results: Bundle?) {
            val segment = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (segment.isNotBlank()) finished.append(' ').append(segment.trim())
            partial = ""
            if (stopping || !active) finish() else {
                onUpdate(text, false, "listening", true, null)
                listen()
            }
        }

        override fun onError(error: Int) {
            val silence = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            when {
                stopping || !active -> finish()
                // Pause ohne Sprache: weiter zuhören.
                silence -> listen()
                else -> {
                    active = false
                    onUpdate(text, false, "error", false, errorText(error))
                }
            }
        }
    }

    private fun finish() {
        if (!active && stopCallback == null) return
        active = false
        stopping = false
        if (partial.isNotBlank()) {
            finished.append(' ').append(partial.trim())
            partial = ""
        }
        recognizer?.cancel()
        val result = text
        onUpdate(result, true, "final", false, null)
        stopCallback?.invoke(result)
        stopCallback = null
    }

    private fun cancelInternal() {
        active = false
        stopping = false
        stopCallback = null
        recognizer?.cancel()
    }

    fun destroy() = main.post {
        cancelInternal()
        recognizer?.destroy()
        recognizer = null
    }

    private fun errorText(code: Int) = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "audio"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "permission"
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "busy"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "language"
        else -> "error-$code"
    }
}
