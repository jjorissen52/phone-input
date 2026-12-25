package com.jjorissen.phoneinput

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.media.AudioManager
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.View
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.io.File
import java.time.Duration

/** Runs the real screen against a fake recognizer, and saves pictures to build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ScreenTest {
    private fun words(s: String) =
        Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(s)) }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun save(a: MainActivity, name: String) {
        idle()
        val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File("build/screens").apply { mkdirs() }.resolve("$name.png").outputStream()
            .use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val quietRoom = object : ShadowAudioRecord.AudioRecordSource {
        override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, isBlocking: Boolean): Int {
            Thread.sleep(20)
            return sizeInBytes
        }
    }

    private fun launch(): MainActivity {
        ShadowAudioRecord.setSourceProvider { quietRoom }
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        return Robolectric.buildActivity(MainActivity::class.java).setup().get()
    }

    @Test fun talkPauseContinueAndStop() {
        val a = launch()
        val text = a.findViewById<EditText>(R.id.text)
        val talk = a.findViewById<View>(R.id.dictate)
        save(a, "1-idle")

        talk.performClick()
        idle()
        val r = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        r.triggerOnPartialResults(words("it looks"))
        assertEquals("it looks", text.text.toString())
        r.triggerOnResults(words("It looks like this."))
        assertEquals("It looks like this.", text.text.toString())
        idle()
        r.triggerOnPartialResults(words("Can you"))
        assertEquals("It looks like this. Can you", text.text.toString())
        val wave = a.findViewById<WaveView>(R.id.wave)
        wave.running = false
        repeat(12) { wave.push(0f) }
        repeat(14) { wave.push(0.6f + 0.35f * (it * 7 % 5) / 5) }
        repeat(9) { wave.push(0f) }
        save(a, "2-talking")

        talk.performClick()
        r.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH) // Words already shown must survive.
        idle()
        assertEquals("It looks like this. Can you", text.text.toString())
        save(a, "3-stopped")
    }

    @Test fun pausesDoNotRestartTheRecognizer() {
        val a = launch()
        val sound = a.getSystemService(AudioManager::class.java)
        val text = a.findViewById<EditText>(R.id.text)
        a.findViewById<View>(R.id.dictate).performClick()
        idle()
        val r = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        val request = r.lastRecognizerIntent
        assertTrue(request.hasExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE))
        r.triggerOnPartialResults(words("One"))
        a.dictation.onSegmentResults(words("One."))
        r.triggerOnPartialResults(words("Two"))
        a.dictation.onSegmentResults(words("Two."))
        idle()
        assertEquals("One. Two.", text.text.toString())
        assertSame(request, r.lastRecognizerIntent)
        assertFalse(sound.isStreamMute(AudioManager.STREAM_MUSIC))
        a.findViewById<View>(R.id.dictate).performClick()
        a.dictation.onEndOfSegmentedSession()
        idle()
        assertTrue(a.findViewById<View>(R.id.wave).visibility != View.VISIBLE)
    }

    @Test fun fallbackMutesChimesThenRestoresSound() {
        val a = launch()
        val sound = a.getSystemService(AudioManager::class.java)
        a.findViewById<View>(R.id.dictate).performClick()
        idle()
        val r = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        r.triggerOnError(SpeechRecognizer.ERROR_CLIENT)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertFalse(r.lastRecognizerIntent.hasExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE))
        assertTrue(sound.isStreamMute(AudioManager.STREAM_MUSIC))
        a.findViewById<View>(R.id.discard).performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertFalse(sound.isStreamMute(AudioManager.STREAM_MUSIC))
    }

    @Test fun cancelRestoresTheText() {
        val a = launch()
        val text = a.findViewById<EditText>(R.id.text)
        text.setText("Keep me.")
        text.setSelection(text.length())
        a.findViewById<View>(R.id.dictate).performClick()
        idle()
        shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnPartialResults(words("Drop me"))
        assertEquals("Keep me. Drop me", text.text.toString())
        a.findViewById<View>(R.id.discard).performClick()
        assertEquals("Keep me.", text.text.toString())
        assertFalse(a.findViewById<WaveView>(R.id.wave).running)
        assertTrue(a.findViewById<View>(R.id.wave).visibility != View.VISIBLE)
    }
}
