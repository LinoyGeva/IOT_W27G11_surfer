package org.aerovision.hub

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.everysight.evskit.android.Evs
import com.everysight.evskit.android.internal.ui.preview.PreviewView
import org.aerovision.hub.maverick.*

/** Debug-only, in-memory comparison; no settings or sessions are saved. */
class HudAppearanceRuntime : ViewModel() {
    var index = 0
    var referenceBrightness = 128
    var originalBrightness: Int? = null
    var glassesBattery = GlassesBattery()
    var permissionRequested = false
    val presets get() = HudAppearancePresets.create(referenceBrightness)
}

class HudAppearanceActivity : ComponentActivity() {
    companion object {
        internal const val EXTRA_AUTO_CONNECT_GLASSES = "org.aerovision.hub.APPEARANCE_AUTO_CONNECT"
    }
    internal lateinit var runtime: HudAppearanceRuntime
        private set
    internal val fixedFrame get() = HudScene.frame(SessionUiState(
        // Explicit synthetic render fixture; this activity never captures or uploads data.
        active = true, recordingId = "synthetic-appearance-preview", page = MetricsPage.SPEED_HEEL_TRIM,
        speedUnit = SpeedUnit.fromConfiguration(BuildConfig.SPEED_UNIT),
        metrics = UiMetrics(142.0, 247.0, 10.0, -12.3, 3.5),
        glassesBattery = runtime.glassesBattery,
    ))
    internal var display: MaverickDisplay? = null
        private set
    private lateinit var offline: HudPreviewView
    private lateinit var nativePreview: PreviewView
    private lateinit var presetName: TextView
    private lateinit var brightness: TextView
    private lateinit var status: TextView
    private lateinit var cycleButton: Button
    private val handler = Handler(Looper.getMainLooper())
    private var resumed = false
    private var cycling = false
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.isNotEmpty() && grants.values.all { it }) display?.connect()
        else status.text = "Bluetooth permission required"
    }
    private val cycle = object : Runnable {
        override fun run() {
            if (!cycling || !resumed || display?.ready != true) { stopCycle(); return }
            runtime.index++
            applyPreset()
            if (runtime.index == runtime.presets.lastIndex) stopCycle()
            else handler.postDelayed(this, HudAppearancePresets.CYCLE_INTERVAL_MILLIS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runtime = ViewModelProvider(this)[HudAppearanceRuntime::class.java]
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        display = MaverickDisplay(this, ::handleSideInput,
            appearance = null,
            onBatteryChanged = { if (resumed) {
                runtime.glassesBattery = it
                // Battery updates must not change brightness before its original value is read.
                offline.frame = fixedFrame
                nativePreview.contentDescription = fixedFrame.description
                display?.submit(fixedFrame)
            } },
        ) { message ->
            if (resumed) {
                val connected = display?.ready == true
                status.text = message
                nativePreview.visibility = if (connected) View.VISIBLE else View.GONE
                offline.visibility = if (connected) View.GONE else View.VISIBLE
                if (connected) {
                    val observed = Evs.instance().display().getBrightness().toInt()
                    if (runtime.originalBrightness == null && observed in 1..255) {
                        runtime.originalBrightness = observed
                        runtime.referenceBrightness = observed
                    }
                    applyPreset()
                } else stopCycle()
                cycleButton.isEnabled = connected
            }
        }
        display!!.start()
        applyPreset()
        if (intent.getBooleanExtra(EXTRA_AUTO_CONNECT_GLASSES, true)) connectGlasses()
    }

    override fun onPause() {
        resumed = false
        stopCycle()
        try {
            if (display?.ready == true) runtime.originalBrightness?.let {
                Evs.instance().display().setBrightness(it.toShort())
            }
        } finally {
            display?.close()
            display = null
        }
        super.onPause()
    }

    private fun handleSideInput(input: SideInput) = runOnUiThread {
        when (input) {
            SideInput.FORWARD -> selectPreset(1)
            SideInput.BACKWARD -> selectPreset(-1)
            else -> Unit
        }
    }

    internal fun selectPreset(delta: Int) {
        stopCycle()
        runtime.index = Math.floorMod(runtime.index + delta, runtime.presets.size)
        applyPreset()
    }

    private fun applyPreset() {
        val preset = runtime.presets[runtime.index]
        presetName.text = "${runtime.index + 1}/${runtime.presets.size} · ${preset.name}"
        brightness.text = "Glasses brightness: ${preset.brightness} / 255"
        offline.contentColor = preset.argb
        offline.frame = fixedFrame
        nativePreview.contentDescription = fixedFrame.description
        display?.screen?.setContentColor(preset.argb)
        display?.submit(fixedFrame)
        if (display?.ready == true) Evs.instance().display().setBrightness(preset.brightness.toShort())
    }

    private fun toggleCycle() {
        if (cycling) { stopCycle(); return }
        if (display?.ready != true) return
        if (runtime.index == runtime.presets.lastIndex) { runtime.index = 0; applyPreset() }
        cycling = true
        cycleButton.text = "Pause cycle"
        handler.postDelayed(cycle, HudAppearancePresets.CYCLE_INTERVAL_MILLIS)
    }

    private fun stopCycle() {
        cycling = false
        handler.removeCallbacks(cycle)
        if (::cycleButton.isInitialized) cycleButton.text = "Start 12s cycle"
    }

    private fun connectGlasses() {
        val needed = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) display?.connect()
        else if (!runtime.permissionRequested) {
            runtime.permissionRequested = true
            permissions.launch(needed)
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(16))
            setBackgroundColor(Color.rgb(11, 20, 23))
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                view.setPadding(dp(24) + bars.left, dp(16) + bars.top, dp(24) + bars.right, dp(16) + bars.bottom)
                insets
            }
        }
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(root) })
        root.addView(label("HUD appearance test", 26f).apply { setTypeface(typeface, Typeface.BOLD) })
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val body = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setPadding(0, dp(16), 0, 0)
        }
        root.addView(body)
        val previewColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(if (landscape) dp(24) else 0, if (landscape) 0 else dp(16), 0, 0)
        }
        body.addView(previewColumn, if (landscape) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2))
        body.addView(controls, if (landscape) LinearLayout.LayoutParams(dp(340), -2) else LinearLayout.LayoutParams(-1, -2))
        val host = object : FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = View.MeasureSpec.getSize(widthMeasureSpec)
                val height = minOf(width * 400 / 640, maxOf(dp(160), resources.displayMetrics.heightPixels - dp(300)))
                super.onMeasure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            }
        }
        offline = HudPreviewView(this)
        nativePreview = PreviewView(this).apply {
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        host.addView(offline, FrameLayout.LayoutParams(-1, -1))
        host.addView(nativePreview, FrameLayout.LayoutParams(-1, -1))
        previewColumn.addView(host, LinearLayout.LayoutParams(-1, -2))
        status = label("Disconnected", 14f)
        previewColumn.addView(status)
        previewColumn.addView(button("Connect glasses") {
            runtime.permissionRequested = false
            connectGlasses()
        })
        presetName = label("", 22f).apply { setTypeface(typeface, Typeface.BOLD) }
        brightness = label("", 16f)
        controls.addView(presetName)
        controls.addView(brightness)
        controls.addView(label("Fixed mock values · bold numbers", 13f))
        controls.addView(button("Previous preset") { selectPreset(-1) })
        controls.addView(button("Next preset") { selectPreset(1) })
        cycleButton = button("Start 12s cycle") { toggleCycle() }.apply { isEnabled = false }
        controls.addView(cycleButton)
        controls.addView(button("Close comparison") { finish() })
        controls.addView(label("Swipe forward/back to compare. The cycle changes appearance only.\nJudge brightness on the glasses; the PU preview shows color.", 13f))
    }

    private fun label(value: String, size: Float) = TextView(this).apply {
        text = value; textSize = size; setTextColor(Color.rgb(230, 241, 243)); setPadding(0, dp(3), 0, dp(6))
    }
    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value; isAllCaps = false; minHeight = dp(48); setOnClickListener { action() }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
