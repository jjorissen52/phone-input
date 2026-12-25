package com.jjorissen.phoneinput

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Looper
import android.speech.SpeechRecognizer
import android.view.View
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.io.File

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

    private fun launch(): MainActivity {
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
