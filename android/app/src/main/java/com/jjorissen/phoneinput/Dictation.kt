package com.jjorissen.phoneinput

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.io.IOException
import java.util.Locale

/**
 * Continuous dictation using only the on-device recognizer. Use from the main thread.
 *
 * The recognizer chimes each time it starts and stops. So where Android allows it (13 and later), this
 * records the audio itself and keeps one session open across pauses. If that doesn't work, it falls back
 * to restarting the recognizer after each pause, with media sound muted to hide the chimes.
 */
class Dictation(
    private val context: Context,
    private val onPartial: (String) -> Unit,
    private val onPhrase: (String) -> Unit,
    private val onLevel: (Float) -> Unit,
    private val onStopped: (String?) -> Unit,
) : RecognitionListener {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var failures = 0
    private var ownAudio = false
    private var feed: AudioFeed? = null
    private var sessionsWithoutWords = 0
    private val sound = context.getSystemService(AudioManager::class.java)
    private val soundHandler = Handler(Looper.getMainLooper())
    private var muted = false
    private var heard = "" // Live words not yet finalized.

    /** True until the last phrase has arrived, which is shortly after [active] turns false. */
    val busy get() = recognizer != null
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
        keepHeard() // A previous run may still be finishing.
        close()
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            onStopped("On-device speech recognition isn't available on this phone")
            return
        }
        active = true
        failures = 0
        sessionsWithoutWords = 0
        ownAudio = Build.VERSION.SDK_INT >= 33
        recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context).also { it.setRecognitionListener(this) }
        listen()
    }

    private fun listen() {
        val request = Intent(intent)
        if (ownAudio && Build.VERSION.SDK_INT >= 33) {
            try {
                val f = feed ?: AudioFeed { level -> main.post { onLevel(level) } }.also { feed = it }
                request.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, f.attach())
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, AudioFeed.RATE)
                    // Keep going through pauses until the audio ends.
                    .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            } catch (e: IOException) {
                Log.w("PhoneInputDictation", "using the recognizer's own recording", e)
                useRecognizerAudio()
            }
        }
        recognizer?.startListening(request)
    }

    private fun useRecognizerAudio() {
        ownAudio = false
        feed?.close()
        feed = null
        mute()
    }

    private fun mute() {
        soundHandler.removeCallbacksAndMessages(null)
        if (muted || sound.isStreamMute(AudioManager.STREAM_MUSIC)) return
        sound.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        muted = true
    }

    private fun unmuteSoon() {
        if (!muted) return
        // Waits for the closing chime.
        soundHandler.postDelayed({
            sound.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            muted = false
        }, 500)
    }

    /** Finishes the current phrase, then stops. */
    fun stop() {
        if (!active) return
        active = false
        val f = feed
        if (f != null) {
            f.finish() // The recognizer finishes when the audio does.
            main.postDelayed({ recognizer?.stopListening() }, 1000)
        } else recognizer?.stopListening()
        main.postDelayed({ end(null) }, 3000) // In case the recognizer never answers.
    }

    /** Stops at once, dropping any live words. */
    fun close() {
        active = false
        heard = ""
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        feed?.close()
        feed = null
        unmuteSoon()
    }

    // The recognizer sometimes gives up on words it has already shown, so keep them.
    private fun keepHeard() {
        val words = heard
        heard = ""
        if (words.isEmpty()) return
        sessionsWithoutWords = -1
        onPhrase(words)
    }

    private fun end(problem: String?) {
        keepHeard()
        close()
        onStopped(problem)
    }

    // The session ended by itself, so start another unless the user has stopped.
    private fun next(delayMs: Long) {
        keepHeard()
        if (!active) return end(null)
        mute()
        // Never hearing words suggests the recognizer ignores our audio.
        if (ownAudio && ++sessionsWithoutWords >= 2) useRecognizerAudio()
        main.postDelayed({ listen() }, delayMs)
    }

    private fun text(b: Bundle?) =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().let(KeyMap::singleLine)

    override fun onResults(results: Bundle?) {
        failures = 0
        text(results).takeIf { it.isNotEmpty() }?.let { heard = it }
        next(0)
    }

    override fun onSegmentResults(segmentResults: Bundle) {
        failures = 0
        text(segmentResults).takeIf { it.isNotEmpty() }?.let { heard = it }
        keepHeard()
    }

    override fun onEndOfSegmentedSession() = next(0)

    override fun onPartialResults(partialResults: Bundle?) {
        val words = text(partialResults)
        if (words.isEmpty()) return
        heard = words
        onPartial(words)
    }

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
                ++failures <= 5 -> {
                    if (ownAudio) useRecognizerAudio()
                    next(500)
                }
                else -> end("Speech recognition failed (error $error)")
            }
        }
    }

    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    // About -2 to 10 dB. With our own audio, the feed measures loudness instead.
    override fun onRmsChanged(rmsdB: Float) { if (feed == null) onLevel(((rmsdB + 2) / 12).coerceIn(0f, 1f)) }
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}
}
