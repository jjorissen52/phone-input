package com.jjorissen.phoneinput

import android.Manifest.permission.BLUETOOTH_ADVERTISE
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.RECORD_AUDIO
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

@SuppressLint("MissingPermission", "SetTextI18n", "UseSwitchCompatOrMaterialCode")
class MainActivity : Activity() {
    private var keyboard: HidKeyboard? = null
    private lateinit var dictation: Dictation
    private lateinit var kbStatus: TextView
    private lateinit var micStatus: TextView
    private lateinit var partial: TextView
    private lateinit var text: EditText
    private lateinit var dictate: Button
    private lateinit var autoType: Switch
    private lateinit var live: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        kbStatus = findViewById(R.id.kbStatus)
        micStatus = findViewById(R.id.micStatus)
        partial = findViewById(R.id.partial)
        text = findViewById(R.id.text)
        dictate = findViewById(R.id.dictate)
        autoType = findViewById(R.id.autoType)
        live = findViewById(R.id.live)
        kbStatus.text = "Keyboard starting..."

        dictation = Dictation(this, { partial.text = it }, ::onPhrase) { problem ->
            dictate.text = "Start dictation"
            problem?.let(::toast)
        }
        dictate.setOnClickListener { toggleDictation() }
        findViewById<Button>(R.id.send).setOnClickListener { send(it as Button) }
        findViewById<Button>(R.id.clear).setOnClickListener { text.text.clear() }
        addKeys(findViewById(R.id.keys))

        findViewById<Button>(R.id.pair).setOnClickListener {
            if (keyboard == null || !granted(BLUETOOTH_ADVERTISE)) askPermissions()
            else startActivity(
                Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120),
            )
        }
        findViewById<Button>(R.id.connect).setOnClickListener { chooseHost() }
        live.setOnClickListener { toggleLive() }
        findViewById<Switch>(R.id.mute).apply {
            isChecked = MicService.muted
            setOnCheckedChangeListener { _, on -> MicService.muted = on }
        }
        askPermissions()
    }

    override fun onResume() {
        super.onResume()
        MicService.listener = ::showMic
        showMic()
        startKeyboard()
    }

    override fun onPause() {
        MicService.listener = null
        super.onPause()
    }

    override fun onStop() {
        dictation.stop()
        super.onStop()
    }

    override fun onDestroy() {
        dictation.close()
        keyboard?.close()
        super.onDestroy()
    }

    private fun toggleDictation() {
        when {
            dictation.active -> {
                dictate.text = "Finishing..."
                dictation.stop()
            }
            !granted(RECORD_AUDIO) -> askPermissions()
            else -> {
                // Android gives the microphone to one user at a time.
                if (MicService.on) {
                    stopLive()
                    toast("Live microphone turned off for dictation")
                }
                dictate.text = "Stop dictation"
                dictation.start()
            }
        }
    }

    private fun onPhrase(phrase: String) {
        val kb = keyboard
        if (autoType.isChecked && kb?.isConnected == true) kb.type("$phrase ") { ok -> if (!ok) append(phrase) }
        else append(phrase)
    }

    private fun append(phrase: String) {
        val t = text.text
        if (t.isNotEmpty() && !t.last().isWhitespace()) t.append(" ")
        t.append(phrase)
    }

    private fun send(button: Button) {
        val sending = text.text.toString()
        val kb = keyboard
        if (sending.isEmpty()) return
        if (kb?.isConnected != true) {
            toast("Keyboard isn't connected")
            return
        }
        button.isEnabled = false
        kb.type(sending) { ok ->
            button.isEnabled = true
            // Keep anything added while the text was being typed.
            if (ok && text.text.startsWith(sending)) text.text.delete(0, sending.length)
        }
    }

    private fun addKeys(row: LinearLayout) {
        listOf(
            "Esc" to KeyMap.ESC, "Tab" to KeyMap.TAB, "←" to KeyMap.LEFT,
            "→" to KeyMap.RIGHT, "⌫" to KeyMap.BACKSPACE, "⏎" to KeyMap.ENTER,
        ).forEach { (label, usage) ->
            val b = Button(this)
            b.text = label
            b.minWidth = 0
            b.minimumWidth = 0
            b.setPadding(0, b.paddingTop, 0, b.paddingBottom)
            b.setOnClickListener { keyboard?.key(usage) }
            row.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun chooseHost() {
        val kb = keyboard ?: return askPermissions()
        val devices = kb.bondedDevices()
        if (devices.isEmpty()) return toast("Pair a PC first")
        AlertDialog.Builder(this).setTitle("Connect keyboard to")
            .setItems(devices.map { it.name ?: it.address }.toTypedArray()) { _, i -> kb.connect(devices[i]) }
            .show()
    }

    private fun toggleLive() {
        when {
            !live.isChecked -> stopLive()
            !granted(RECORD_AUDIO) || !granted(BLUETOOTH_CONNECT) -> {
                live.isChecked = false
                askPermissions()
            }
            !bluetoothOn() -> {
                live.isChecked = false
                toast("Turn Bluetooth on first")
            }
            else -> {
                dictation.stop()
                startForegroundService(Intent(this, MicService::class.java))
            }
        }
    }

    private fun startKeyboard() {
        if (!granted(BLUETOOTH_CONNECT)) {
            kbStatus.text = "Bluetooth permission needed"
            return
        }
        if (!bluetoothOn()) {
            kbStatus.text = "Bluetooth is off. Turn it on, then reopen this app"
            return
        }
        val kb = keyboard ?: HidKeyboard(applicationContext, adapter()!!, { kbStatus.text = it }, ::toast)
            .also { keyboard = it }
        kb.start()
    }

    private fun showMic() {
        live.isChecked = MicService.on
        micStatus.text = MicService.status
    }

    private fun stopLive() { stopService(Intent(this, MicService::class.java)) }
    private fun adapter(): BluetoothAdapter? = getSystemService(BluetoothManager::class.java).adapter
    private fun bluetoothOn() = adapter()?.isEnabled == true
    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun toast(s: String) { Toast.makeText(this, s, Toast.LENGTH_LONG).show() }

    private fun askPermissions() {
        val wanted = mutableListOf(BLUETOOTH_CONNECT, BLUETOOTH_ADVERTISE, RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted += POST_NOTIFICATIONS
        wanted.filterNot(::granted).takeIf { it.isNotEmpty() }?.let { requestPermissions(it.toTypedArray(), 1) }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (!granted(BLUETOOTH_CONNECT) || !granted(RECORD_AUDIO))
            toast("Allow Nearby devices and Microphone in the app's settings")
    }
}
