package com.jjorissen.phoneinput

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper

/** Makes the phone act as a Bluetooth keyboard. Use only once BLUETOOTH_CONNECT is granted. */
@SuppressLint("MissingPermission")
class HidKeyboard(
    private val context: Context,
    private val adapter: BluetoothAdapter,
    private val onStatus: (String) -> Unit,
    private val onProblem: (String) -> Unit,
) {
    @Volatile private var hid: BluetoothHidDevice? = null
    @Volatile private var host: BluetoothDevice? = null
    private var registered = false
    private var requested = false
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("hid-typing").apply { start() }
    private val typing = Handler(thread.looper)

    val isConnected get() = host != null

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(device: BluetoothDevice?, isRegistered: Boolean) {
            registered = isRegistered
            requested = isRegistered
            if (!isRegistered) host = null
            status(if (isRegistered) "Keyboard ready, not connected" else "Keyboard off")
            if (isRegistered) lastHost()?.let { hid?.connect(it) }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    host = device
                    prefs().edit().putString("host", device.address).apply()
                    status("Keyboard connected to ${device.name ?: "PC"}")
                }
                BluetoothProfile.STATE_CONNECTING -> status("Keyboard connecting...")
                BluetoothProfile.STATE_DISCONNECTED -> if (host == null || host == device) {
                    host = null
                    status("Keyboard ready, not connected")
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            if (type == BluetoothHidDevice.REPORT_TYPE_INPUT) hid?.replyReport(device, type, id, ByteArray(8))
            else hid?.reportError(device, BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ)
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            // Caps Lock and similar light updates. Acknowledge and ignore.
            hid?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
        }
    }

    private val listener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            hid = proxy as BluetoothHidDevice
            register()
        }

        override fun onServiceDisconnected(profile: Int) {
            hid = null
            host = null
            registered = false
            requested = false
            status("Keyboard off")
        }
    }

    /** Safe to call repeatedly. Android drops the registration when the app leaves the foreground. */
    fun start() {
        if (hid != null) register()
        else if (!adapter.getProfileProxy(context, listener, BluetoothProfile.HID_DEVICE))
            status("This phone doesn't support acting as a Bluetooth keyboard")
    }

    private fun register() {
        if (registered || requested) return
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "Phone Input", "Phone keyboard", "Phone Input", BluetoothHidDevice.SUBCLASS1_KEYBOARD, DESCRIPTOR,
        )
        requested = hid?.registerApp(sdp, null, null, context.mainExecutor, callback) == true
        if (!requested) status("Couldn't start the keyboard. Turn Bluetooth off and on, then reopen the app")
    }

    fun bondedDevices(): List<BluetoothDevice> = adapter.bondedDevices.orEmpty().toList()

    fun connect(device: BluetoothDevice) {
        if (hid?.connect(device) != true) problem("Couldn't connect. Try pairing again from Windows")
    }

    /** Types [text]; [done] gets true if every key was sent. */
    fun type(text: String, done: (Boolean) -> Unit) {
        val r = KeyMap.translate(text)
        if (r.skipped > 0) problem("${r.skipped} character(s) can't be typed on a US keyboard and were skipped")
        typing.post {
            val ok = r.keys.all { press(it.modifier, it.usage) }
            if (!ok) problem("Keyboard disconnected before everything was typed")
            main.post { done(ok) }
        }
    }

    fun key(usage: Int) {
        typing.post { if (!press(0, usage)) problem("Keyboard isn't connected") }
    }

    private fun press(modifier: Int, usage: Int): Boolean {
        val h = hid ?: return false
        val d = host ?: return false
        val report = ByteArray(8)
        report[0] = modifier.toByte()
        report[2] = usage.toByte()
        val down = h.sendReport(d, REPORT_ID, report)
        Thread.sleep(KEY_DELAY_MS)
        val up = h.sendReport(d, REPORT_ID, ByteArray(8))
        Thread.sleep(KEY_DELAY_MS)
        return down && up
    }

    fun close() {
        thread.quitSafely()
        hid?.let {
            it.unregisterApp()
            adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, it)
        }
        hid = null
    }

    private fun prefs() = context.getSharedPreferences("app", Context.MODE_PRIVATE)
    private fun lastHost() = prefs().getString("host", null)?.let { a -> bondedDevices().find { it.address == a } }
    private fun status(s: String) { main.post { onStatus(s) } }
    private fun problem(s: String) { main.post { onProblem(s) } }

    private companion object {
        const val REPORT_ID = 1
        const val KEY_DELAY_MS = 8L

        // Standard 8-byte keyboard: modifiers, reserved, six keys, plus the light output report.
        val DESCRIPTOR = intArrayOf(
            0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, REPORT_ID,
            0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x08, 0x81, 0x01,
            0x05, 0x08, 0x19, 0x01, 0x29, 0x05, 0x95, 0x05, 0x75, 0x01, 0x91, 0x02,
            0x95, 0x01, 0x75, 0x03, 0x91, 0x01,
            0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x15, 0x00, 0x25, 0x65, 0x95, 0x06, 0x75, 0x08, 0x81, 0x00,
            0xC0,
        ).map { it.toByte() }.toByteArray()
    }
}
