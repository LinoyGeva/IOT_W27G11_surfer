package org.aerovision.vakarostest

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.*
import java.util.Locale

class AtlasActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var receiver: AtlasTestService? = null
    private var bound = false
    private var pendingAction = "scan"
    private var pendingAddress: String? = null
    private var localError: String? = null
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var values: TextView
    private lateinit var freshness: TextView
    private lateinit var devices: LinearLayout
    private var displayedAddresses = emptyList<String>()
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            receiver = (binder as AtlasTestService.LocalBinder).service
            receiver!!.observer = { renderDevices(); render() }
            renderDevices()
            render()
        }
        override fun onServiceDisconnected(name: ComponentName) {
            receiver = null
            render()
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (16 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
        }
        scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
        // Keep the reference editor from gaining initial focus and scrolling as rows arrive.
        root.isFocusableInTouchMode = true
        root.requestFocus()
        fun label(text: String, size: Float = 18f) = TextView(this).apply {
            this.text = text
            textSize = size
            root.addView(this)
        }
        label("Vakaros · live BLE test", 26f)
        label("SOG/COG screen match confirmed · GPS, heading and angles await validation")
        status = label("Ready. Power on Atlas, close Connect, then scan.")
        val actions = LinearLayout(this)
        root.addView(actions)
        actions.addView(Button(this).apply {
            text = "Scan / retry"
            setOnClickListener { requestCommand("scan") }
        })
        actions.addView(Button(this).apply {
            text = "Stop test"
            setOnClickListener { requestCommand("stop") }
        })
        freshness = label("No live packet yet")
        values = label("", 24f)
        label("SOG is received in m/s and displayed in knots. GPS fix status is unknown.", 16f)
        val reference = EditText(this).apply {
            hint = "Reference: trim +45°, heel 0°, GPS slow…"
            inputType = InputType.TYPE_CLASS_TEXT
            maxLines = 1
        }
        root.addView(reference)
        val marker = label("", 16f)
        root.addView(Button(this).apply {
            text = "Log reference + current values"
            setOnClickListener {
                val note = reference.text.toString().trim().replace('\n', ' ').replace('\r', ' ')
                if (note.isEmpty()) {
                    marker.text = "Enter the physical reference / Atlas reading first."
                } else {
                    render()
                    receiver?.logReference(note)
                    marker.text = "Reference logged. Compare manually; no offset applied."
                }
            }
        })
        label("Detected devices — tap the verified address", 20f)
        devices = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(devices)
        render()
    }

    private fun renderDevices() {
        val service = receiver ?: return
        devices.visibility = if (service.selectedAddress == null) View.VISIBLE else View.GONE
        val rows = service.devices.values.sortedByDescending { it.second }
        val addresses = rows.map { it.first.device.address }
        if (addresses == displayedAddresses) return
        displayedAddresses = addresses
        devices.removeAllViews()
        for ((result, hint) in rows) {
            devices.addView(Button(this).apply {
                isAllCaps = false
                text = "${if (hint) "Atlas hint · " else ""}${result.scanRecord?.deviceName ?: "unnamed"}\n${result.device.address} · ${result.rssi} dBm"
                setOnClickListener {
                    root.requestFocus()
                    requestCommand("connect", result.device.address)
                    scroll.post { scroll.fullScroll(View.FOCUS_UP) }
                }
            })
        }
    }

    private fun requestCommand(action: String, address: String? = null) {
        localError = null
        pendingAction = action
        pendingAddress = address
        val permissions = AtlasTestService.requiredPermissions()
        if (action != "stop" && permissions.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            requestPermissions(permissions, 1)
        } else {
            val command = Intent(this, AtlasTestService::class.java)
                .putExtra("action", action).putExtra("device", address)
            if (action == "stop") startService(command) else startForegroundService(command)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 1) return
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) requestCommand(pendingAction, pendingAddress)
        else {
            localError = "Permission denied. Allow Bluetooth / Nearby devices, then scan."
            render()
        }
    }

    private fun render() {
        val sample = receiver?.sample
        val receivedMs = receiver?.receivedMs
        status.text = localError ?: receiver?.statusText ?: "Ready. Scan or start the test from ADB."
        val now = SystemClock.elapsedRealtime()
        val current = sample.takeIf { AtlasProtocol.fresh(receivedMs, now) }
        freshness.text = when {
            receivedMs == null -> "No live packet yet"
            current == null -> "STALE — last packet ${now - receivedMs!!} ms ago; values unavailable"
            else -> "LIVE · received ${now - receivedMs!!} ms ago"
        }
        fun number(value: Number?, places: Int) = value?.let { String.format(Locale.US, "%.${places}f", it) } ?: "--"
        values.text = if (current == null) {
            "Trim: --\nHeel: --\nGPS candidate: --\nSOG: -- kn (raw -- m/s)\nHeading candidate: --\nCOG: --"
        } else {
            "Trim: ${number(AtlasProtocol.signed(current.trimRaw), 2)}°  (raw ${number(current.trimRaw, 2)}°)\n" +
            "Heel: ${number(AtlasProtocol.signed(current.heelRaw), 2)}°  (raw ${number(current.heelRaw, 2)}°)\n" +
            "GPS candidate: ${number(current.latitude, 6)}, ${number(current.longitude, 6)}\n" +
            "SOG: ${number(current.sogKnots, 2)} kn (raw ${number(current.sogMetersPerSecond, 4)} m/s)\n" +
            "Heading candidate: ${number(current.headingCandidateDegrees, 2)}° (true/magnetic unknown)\n" +
            "COG: ${current.cogDegrees ?: "--"}°"
        }
    }

    override fun onStart() {
        super.onStart()
        bound = bindService(Intent(this, AtlasTestService::class.java), connection, Context.BIND_AUTO_CREATE)
        handler.post(tick)
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        receiver?.observer = null
        if (bound) unbindService(connection)
        bound = false
        receiver = null
        super.onStop()
    }
}
