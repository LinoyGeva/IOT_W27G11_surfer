package org.aerovision.hub

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/** Initial development provisioning only; normal phone discovery needs no Pi Wi-Fi. */
class PhoneSetupActivity : ComponentActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Wi-Fi permission denial must not prevent Bluetooth-only discovery.
        runCatching { PhoneSetupService.start(this) }
    }
    private val refresh = object : Runnable {
        override fun run() { status.text = PhoneSetupService.status; handler.postDelayed(this, 500) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        fun text(value: String) = TextView(this).apply { text = value; textSize = 18f; setPadding(0, 8, 0, 12) }
        layout.addView(text("Phone setup over Bluetooth"))
        layout.addView(text("Use Chrome on your Android phone and choose Connect a device. The Pi does not need Wi-Fi for discovery."))
        layout.addView(text(if (BuildConfig.PAIRED_WIFI_SETUP)
            "Prototype: protected Wi-Fi controls require authenticated Android Bluetooth pairing. First pairing may require confirmation on this Pi."
            else "Discovery-only build. Wi-Fi controls are disabled until the prototype pairing method is approved."))
        status = text(PhoneSetupService.status); layout.addView(status)
        layout.addView(Button(this).apply { text = "Enable phone setup"; setOnClickListener { permissions.launch(PhoneSetupService.permissions()) } })
        layout.addView(Button(this).apply { text = "Stop phone setup"; setOnClickListener { PhoneSetupService.stop(this@PhoneSetupActivity) } })
        layout.addView(Button(this).apply { text = "Back"; setOnClickListener { finish() } })
        setContentView(layout)
    }
    override fun onResume() { super.onResume(); handler.post(refresh) }
    override fun onPause() { handler.removeCallbacksAndMessages(null); super.onPause() }
}
