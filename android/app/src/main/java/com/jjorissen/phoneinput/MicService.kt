package com.jjorissen.phoneinput

import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import kotlin.concurrent.thread

/** Streams the microphone to the Windows helper. Set up over Bluetooth, then uses Wi-Fi if it works. */
@SuppressLint("MissingPermission")
class MicService : Service() {
    @Volatile private var running = false
    @Volatile private var server: BluetoothServerSocket? = null
    @Volatile private var control: BluetoothSocket? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        running = true
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phoneinput:mic").apply { acquire() }
        wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "phoneinput:mic").apply { acquire() }
        report("Live microphone starting...", true)
        thread(name = "mic") { serve() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        runCatching { server?.close() }
        runCatching { control?.close() }
        wake?.release()
        wifiLock?.release()
        report("Live microphone off", false)
    }

    private fun serve() {
        val adapter = getSystemService(BluetoothManager::class.java).adapter
        while (running) {
            try {
                val listening = adapter.listenUsingRfcommWithServiceRecord("Phone Input Mic", SERVICE_ID)
                server = listening
                if (running) report("Live microphone on, waiting for the PC helper", true)
                val socket = listening.use { if (running) it.accept() else return }
                control = socket
                socket.use { if (running) session(it) }
            } catch (e: Exception) {
                if (running) {
                    Log.i(TAG, "session ended", e)
                    SystemClock.sleep(1000)
                }
            }
        }
    }

    private fun session(bt: BluetoothSocket) {
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        ServerSocket(0, 2).use { listener ->
            val hello = JSONObject()
                .put("v", 1)
                .put("port", listener.localPort)
                .put("ips", JSONArray(wifiAddresses()))
                .put("key", Base64.encodeToString(key, Base64.NO_WRAP))
                .put("wifiRate", WIFI_RATE)
                .put("btRate", BT_RATE)
            bt.outputStream.write((hello.toString() + "\n").toByteArray())

            // A Wi-Fi client must prove it got the key over Bluetooth. Others are dropped.
            var wifi: Socket? = null
            val acceptor = thread(name = "wifi-accept") {
                runCatching { while (wifi == null) wifi = authenticate(listener.accept(), key) }
            }
            // The helper says "wifi" or "bt" once it has tried to connect.
            when (val choice = readLine(bt.inputStream)) {
                "wifi" -> {
                    acceptor.join(3000)
                    val s = wifi ?: throw IOException("Wi-Fi client never authenticated")
                    s.use {
                        // The helper keeps Bluetooth open, so losing it ends the session.
                        thread(name = "bt-watch") {
                            runCatching { while (bt.inputStream.read() >= 0) Unit }
                            runCatching { s.close() }
                        }
                        report("Streaming over Wi-Fi", true)
                        val sealer = FrameSealer(key)
                        stream(WIFI_RATE, s.getOutputStream()) { pcm -> sealer.seal(pcm) }
                    }
                }
                "bt" -> {
                    listener.close()
                    report("Streaming over Bluetooth", true)
                    stream(BT_RATE, bt.outputStream) { pcm -> pcm } // The Bluetooth link is already encrypted.
                }
                else -> throw IOException("unexpected reply: $choice")
            }
        }
    }

    private fun authenticate(s: Socket, key: ByteArray): Socket? = try {
        s.soTimeout = 2000
        s.tcpNoDelay = true
        s.sendBufferSize = 16 * 1024 // Keep little queued, so a stall doesn't turn into lasting delay.
        val got = ByteArray(Wire.PROOF_SIZE)
        DataInputStream(s.getInputStream()).readFully(got)
        if (MessageDigest.isEqual(got, Wire.proof(key))) s else { s.close(); null }
    } catch (e: IOException) {
        runCatching { s.close() }
        null
    }

    private fun stream(rate: Int, out: OutputStream, encode: (ByteArray) -> ByteArray) {
        val pcm = ByteArray(rate / 50 * 2) // 20 ms of 16-bit mono
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, pcm.size * 5),
        )
        try {
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "microphone unavailable" }
            rec.startRecording()
            while (running) {
                var n = 0
                while (n < pcm.size) {
                    val r = rec.read(pcm, n, pcm.size - n)
                    if (r <= 0) throw IOException("microphone read failed: $r")
                    n += r
                }
                if (muted) pcm.fill(0) // Silence, so the connection stays up.
                out.write(Wire.frame(encode(pcm)))
            }
        } finally {
            rec.release()
        }
    }

    private fun readLine(input: InputStream): String {
        val sb = StringBuilder()
        while (sb.length < 64) {
            val c = input.read()
            if (c < 0) throw EOFException()
            if (c == '\n'.code) return sb.toString()
            sb.append(c.toChar())
        }
        throw IOException("reply too long")
    }

    @Suppress("DEPRECATION")
    private fun wifiAddresses(): List<String> {
        val cm = getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.filter { n ->
            cm.getNetworkCapabilities(n)?.let {
                it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
        }.flatMap { cm.getLinkProperties(it)?.linkAddresses.orEmpty() }
            .map { it.address }.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }.distinct()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("mic", "Live microphone", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MicService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "mic")
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Live microphone is on")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "PhoneInputMic"
        private const val STOP = "stop"
        private const val WIFI_RATE = 48000
        private const val BT_RATE = 16000
        private val SERVICE_ID = UUID.fromString("7a1c4f0e-52d3-4c0b-9d8e-3b6f2a91c5d7")

        private val main = Handler(Looper.getMainLooper())
        @Volatile var muted = false
        var status = "Live microphone off"
            private set
        var on = false
            private set
        var listener: (() -> Unit)? = null

        private fun report(s: String, isOn: Boolean) {
            main.post {
                status = s
                on = isOn
                listener?.invoke()
            }
        }
    }
}
