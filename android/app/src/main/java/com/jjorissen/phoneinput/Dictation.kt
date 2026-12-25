package com.jjorissen.phoneinput

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/** Continuous dictation using only the on-device recognizer. Use from the main thread. */
class Dictation(
    private val context: Context,
    private val onPartial: (String) -> Unit,
    private val onPhrase: (String) -> Unit,
    private val onStopped: (String?) -> Unit,
) : RecognitionListener {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var failures = 0
    var active = false
        private set

    private val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        if (Build.VERSION.SDK_INT >= 33)
            putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
    }

    fun start() {
        if (active) return
        close() // Drop a previous run that is still finishing.
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            onStopped("On-device speech recognition isn't available on this phone")
            return
        }
        active = true
        failures = 0
        recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context).also {
            it.setRecognitionListener(this)
            it.startListening(intent)
        }
    }

    /** Finishes the current phrase, then stops. */
    fun stop() {
        if (!active) return
        active = false
        recognizer?.stopListening()
        main.postDelayed({ end(null) }, 3000) // In case the recognizer never answers.
    }

    fun close() {
        active = false
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
    }

    private fun end(problem: String?) {
        close()
        onPartial("")
        onStopped(problem)
    }

    // The recognizer ends after each pause, so start it again until the user stops.
    private fun next(delayMs: Long) {
        onPartial("")
        if (active) main.postDelayed({ recognizer?.startListening(intent) }, delayMs) else end(null)
    }

    private fun text(b: Bundle?) =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().let(KeyMap::singleLine)

    override fun onResults(results: Bundle?) {
        failures = 0
        text(results).takeIf { it.isNotEmpty() }?.let(onPhrase)
        next(0)
    }

    override fun onPartialResults(partialResults: Bundle?) = onPartial(text(partialResults))

    override fun onError(error: Int) {
        when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> next(100)
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> end("Microphone permission is needed")
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ->
                end("${Locale.getDefault().displayName} isn't supported by on-device recognition")
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                if (Build.VERSION.SDK_INT >= 33) recognizer?.triggerModelDownload(intent)
                end("The speech model needs downloading. Accept the download, then try again")
            }
            else -> when {
                !active -> end(null)
                ++failures <= 5 -> next(500)
                else -> end("Speech recognition failed (error $error)")
            }
        }
    }

    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}
}
