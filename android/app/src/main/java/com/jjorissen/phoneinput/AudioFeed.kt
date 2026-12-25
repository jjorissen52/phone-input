package com.jjorissen.phoneinput

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.io.OutputStream
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.sqrt

/** Records the microphone into a pipe that the speech recognizer reads from. */
@SuppressLint("MissingPermission")
class AudioFeed(private val onLevel: (Float) -> Unit) {
    @Volatile private var running = true
    @Volatile private var output: OutputStream? = null
    private var input: ParcelFileDescriptor? = null
    private val recorder = AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE),
    )

    init {
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IOException("microphone unavailable")
        }
        recorder.startRecording()
        thread(name = "audio-feed") { copy() }
    }

    /** Points the recording at a new pipe and returns the end to read. Recording carries on throughout. */
    fun attach(): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createPipe()
        val oldOutput = output
        output = ParcelFileDescriptor.AutoCloseOutputStream(write)
        runCatching { oldOutput?.close() }
        runCatching { input?.close() }
        input = read // Kept open until later, because the recognizer copies it at its own pace.
        return read
    }

    /** Stops recording. The recognizer still gets everything recorded so far. */
    fun finish() { running = false }

    fun close() {
        running = false
        runCatching { input?.close() }
        runCatching { output?.close() }
    }

    private fun copy() {
        val pcm = ByteArray(RATE / 50 * 2) // 20 ms
        while (running) {
            val n = recorder.read(pcm, 0, pcm.size)
            if (n <= 0) break
            onLevel(loudness(pcm, n))
            // Fails harmlessly if the pipe is being swapped or closed.
            try { output?.write(pcm, 0, n) } catch (_: IOException) {}
        }
        recorder.release()
        runCatching { output?.close() }
    }

    companion object {
        const val RATE = 16000

        /** From 0 for a quiet room to 1 for loud speech. */
        fun loudness(pcm: ByteArray, n: Int): Float {
            var sum = 0.0
            for (i in 0 until n - 1 step 2) {
                val s = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
                sum += s.toDouble() * s
            }
            val rms = sqrt(sum / maxOf(1, n / 2))
            if (rms < 1) return 0f
            return ((20 * log10(rms / 32768) + 55) / 40).toFloat().coerceIn(0f, 1f)
        }
    }
}
