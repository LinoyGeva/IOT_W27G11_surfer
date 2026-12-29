package org.aerovision.hub

import android.app.Application
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import com.everysight.evskit.android.internal.ui.preview.PreviewView
import org.aerovision.hub.maverick.*

/** Optional Pi controls and preview. Recording and device links belong to the Application. */
class SessionRuntime(application: Application) : AndroidViewModel(application) {
    val controller = (application as HubApplication).controller
    val simulator = SessionSimulator()
    var scenario = SimulationScenario.SAILING
    var permissionsRequested = false
}

class SessionActivity : ComponentActivity() {
    companion object {
        // Software UI tests isolate Bluetooth I/O; regular launches always auto-connect.
        internal const val EXTRA_AUTO_CONNECT_GLASSES = "org.aerovision.hub.AUTO_CONNECT_GLASSES"
        internal const val EXTRA_AUTO_CONNECT_SENSORS = "org.aerovision.hub.AUTO_CONNECT_SENSORS"
        internal const val EXTRA_AUTO_GENERATE_MOCK = "org.aerovision.hub.AUTO_GENERATE_MOCK"
    }
    lateinit var runtime: SessionRuntime
        private set
    val controller get() = runtime.controller
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var glasses: MaverickDisplay
    private lateinit var offlinePreview: HudPreviewView
    private lateinit var livePreview: PreviewView
    private lateinit var status: TextView
    private lateinit var summary: TextView
    private lateinit var start: Button
    private lateinit var next: Button
    private lateinit var end: Button
    private lateinit var mockControls: LinearLayout
    private lateinit var simulatorSwitch: Switch
    private lateinit var sensorStatus: TextView
    private lateinit var syncStatus: TextView
    private lateinit var clockStatus: TextView
    private lateinit var signIn: Button
    private lateinit var signOut: Button
    private lateinit var endSession: Button
    private var signInDialog: SurferSignInDialog? = null
    private val hub get() = application as HubApplication
    private lateinit var selection: SensorSelection
    private lateinit var sensorPicker: SensorPicker
    private var sensorServiceRequested = false
    private var permissionAction: (() -> Unit)? = null
    internal var endDialog: AlertDialog? = null
        private set
    private var foreground = false
    private var destroyed = false
    private var glassesPicker: AlertDialog? = null
    private val glassesStatus: (String) -> Unit = { message ->
        if (!destroyed) {
            status.text = message
            livePreview.visibility = if (glasses.ready) View.VISIBLE else View.GONE
            offlinePreview.visibility = if (glasses.ready) View.GONE else View.VISIBLE
        }
    }
    private val sessionBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { controller.requestEnd(now()) }
    }
    private val bluetoothPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val action = permissionAction
        permissionAction = null
        if (grants.isNotEmpty() && grants.values.all { it }) action?.invoke()
        else {
            status.text = "Bluetooth permission required"
            sensorStatus.text = "Bluetooth permission required · retry Connect sensors"
        }
    }

    private val mockTick = object : Runnable {
        override fun run() {
            val state = controller.state
            if (foreground && state.active && state.simulatorEnabled && intent.getBooleanExtra(EXTRA_AUTO_GENERATE_MOCK, true)) {
                controller.acceptMock(runtime.simulator.sample(now() - (state.startedAtMillis ?: now()), runtime.scenario),
                    SystemClock.elapsedRealtimeNanos())
                scheduleMock()
            }
        }
    }
    private val expireConfirmation = Runnable { controller.expireEndConfirmation(now()) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runtime = ViewModelProvider(this)[SessionRuntime::class.java]
        selection = SensorSelection(this)
        sensorPicker = SensorPicker(this)
        onBackPressedDispatcher.addCallback(this, sessionBack)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        hub.synchronization?.onChange = ::renderSync
        glasses = hub.equipment.glasses
        hub.equipment.listen(glassesStatus)
        glasses.onChoose = { devices ->
            glassesPicker?.dismiss()
            glassesPicker = AlertDialog.Builder(this).setTitle("Glasses")
                .setItems(devices.map {
                    try { it.name ?: "Maverick" } catch (_: SecurityException) { "Maverick" }
                }.toTypedArray()) { _, index ->
                    if (!controller.state.configurationBusy) glasses.connectDevice(devices[index])
                }.show()
        }
        controller.onChange = ::render
        hub.equipment.start()
        render(controller.state)
    }

    private fun buildUi() {
        val background = Color.rgb(11, 20, 23)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(12))
            setBackgroundColor(background)
            // Native layouts account for Android 15+ edge-to-edge system bars.
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                view.setPadding(dp(24) + bars.left, dp(16) + bars.top, dp(24) + bars.right, dp(12) + bars.bottom)
                insets
            }
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(root) }
        setContentView(scroll)
        root.addView(label("AeroVision", 28f).apply { setTypeface(typeface, Typeface.BOLD) })

        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val body = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setPadding(0, dp(18), 0, 0)
        }
        root.addView(body)
        val displayPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(if (landscape) dp(24) else 0, if (landscape) 0 else dp(16), 0, 0)
        }
        if (landscape) {
            body.addView(displayPanel, LinearLayout.LayoutParams(0, -2, 1f))
            body.addView(controls, LinearLayout.LayoutParams(dp(330), -2))
        } else {
            body.addView(displayPanel, LinearLayout.LayoutParams(-1, -2))
            body.addView(controls, LinearLayout.LayoutParams(-1, -2))
        }
        val previewHost = object : FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = View.MeasureSpec.getSize(widthMeasureSpec)
                val availableHeight = maxOf(dp(160), resources.displayMetrics.heightPixels - dp(320))
                super.onMeasure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(minOf(width * 400 / 640, availableHeight), View.MeasureSpec.EXACTLY))
            }
        }
        offlinePreview = HudPreviewView(this)
        livePreview = PreviewView(this).apply {
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        previewHost.addView(offlinePreview, FrameLayout.LayoutParams(-1, -2))
        previewHost.addView(livePreview, FrameLayout.LayoutParams(-1, -1))
        displayPanel.addView(previewHost, LinearLayout.LayoutParams(-1, -2))
        status = label("Disconnected", 13f)
        displayPanel.addView(status)
        displayPanel.addView(button("Connect glasses") { hub.equipment.disableGlasses(false); connectGlasses() })
        displayPanel.addView(button("Phone setup") { startActivity(Intent(this, PhoneSetupActivity::class.java)) })
        sensorStatus = label("Select sensors for live data", 13f)
        displayPanel.addView(sensorStatus)
        displayPanel.addView(button("Select HR band") { selectSensor(SensorKind.HR) })
        displayPanel.addView(button("Select Atlas") { selectSensor(SensorKind.ATLAS) })
        displayPanel.addView(button("Connect sensors") {
            sensorServiceRequested = false
            withBluetoothPermission { ensureSensors() }
        })
        syncStatus = label("Local recording", 13f).apply {
            minLines = 4; maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        displayPanel.addView(syncStatus)
        clockStatus = label(hub.clock.status, 13f).apply { minLines = 2; maxLines = 2 }
        displayPanel.addView(clockStatus)
        signIn = button("Sign in surfer") { showSignIn() }
        signOut = button("Sign out surfer") {
            if (!controller.state.active && !controller.state.recordingBusy && !controller.state.accountBusy && !controller.state.configurationBusy) {
                controller.setAccountBusy(true)
                controller.stop { saved ->
                    if (saved) hub.synchronization?.signOut { controller.setAccountBusy(false); renderSync() }
                    else controller.setAccountBusy(false)
                }
            }
        }
        endSession = button("End session") { controller.requestEnd(now()) }
        displayPanel.addView(signIn)
        displayPanel.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(signOut, LinearLayout.LayoutParams(0, -2, 1f))
            addView(endSession, LinearLayout.LayoutParams(0, -2, 1f))
        })
        displayPanel.addView(button("Retry held uploads") { hub.synchronization?.retryHeld() }.apply {
            visibility = if (hub.synchronization == null) View.GONE else View.VISIBLE
        })

        summary = label("Ready", 21f).apply { setTypeface(typeface, Typeface.BOLD) }
        controls.addView(summary)
        start = button("Start Session") { controller.start(now()) }
        next = button("Next page") { controller.nextPage() }
        end = button("Pause recording") { controller.pause() }
        controls.addView(start)
        controls.addView(next)
        controls.addView(end)
        simulatorSwitch = Switch(this).apply {
            text = "Mock data"
            textSize = 16f
            minHeight = dp(48)
            contentDescription = "Mock data on both displays"
            isChecked = controller.state.simulatorEnabled
            setOnCheckedChangeListener { _, enabled -> controller.setSimulatorEnabled(enabled) }
        }
        controls.addView(simulatorSwitch)
        mockControls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scenarios = Spinner(this).apply {
            contentDescription = "Mock value scenario"
            minimumHeight = dp(48)
            adapter = ArrayAdapter(this@SessionActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Sailing values", "Wide values", "Missing values"))
            setSelection(runtime.scenario.ordinal)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    runtime.scenario = SimulationScenario.entries[position]
                    refreshMock()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        mockControls.addView(scenarios)
        controls.addView(mockControls)
    }

    private fun render(state: SessionUiState) {
        sessionBack.isEnabled = state.hasSession
        val frame = HudScene.frame(state)
        offlinePreview.frame = frame
        livePreview.contentDescription = frame.description
        summary.text = when {
            state.recordingError != null -> state.recordingError
            state.recordingBusy -> "Saving recording…"
            state.configurationBusy -> "Finish or cancel equipment setup on your phone"
            state.active -> "Recording locally · ${state.page.title}\n${if (state.timeUnverified) "Time unverified · using Pi clock" else state.page.requirement}"
            state.hasSession -> "Session paused · ${if (state.timeUnverified) "time unverified · " else ""}resume to continue, or End session to finish"
            else -> "Ready to record · local data retained for synchronization"
        }
        start.visibility = if (state.active) View.GONE else View.VISIBLE
        start.text = if (state.hasSession) "Resume recording" else "Start Session"
        next.visibility = if (state.active) View.VISIBLE else View.GONE
        end.visibility = if (state.active) View.VISIBLE else View.GONE
        start.isEnabled = !state.recordingBusy && !state.accountBusy && !state.configurationBusy
        next.isEnabled = !state.recordingBusy && state.endRequestedAtMillis == null
        end.isEnabled = !state.recordingBusy
        mockControls.visibility = if (state.simulatorEnabled) View.VISIBLE else View.GONE
        simulatorSwitch.isChecked = state.simulatorEnabled
        simulatorSwitch.isEnabled = !state.hasSession && !state.recordingBusy && !state.accountBusy && !state.configurationBusy
        val assignments = "HR band: ${selection.address(SensorKind.HR) ?: "not selected"}\nAtlas: ${selection.address(SensorKind.ATLAS) ?: "not selected"}"
        sensorStatus.text = "$assignments\n${when {
            state.simulatorEnabled -> "Mock data · live sensors stopped"
            else -> state.liveStatus
        }}\n${state.wifi.description}"
        ensureSensors()
        handler.removeCallbacks(expireConfirmation)
        if (state.endRequestedAtMillis != null) {
            handler.postDelayed(expireConfirmation,
                (SessionController.END_CONFIRMATION_MILLIS - (now() - state.endRequestedAtMillis)).coerceAtLeast(0))
            showEndDialog()
        } else {
            endDialog?.setOnDismissListener(null)
            endDialog?.dismiss()
            endDialog = null
        }
        scheduleMock()
        renderSync()
    }

    private fun renderSync() {
        if (destroyed) return
        val sync = hub.synchronization
        val account = hub.controllerAuth?.current
        clockStatus.text = hub.clock.status
        syncStatus.text = if (sync == null) "Local recording · synchronization is not configured" else
            "${account?.email ?: "No surfer signed in"}\n${sync.status.message}\n${sync.status.pending} pending local records"
        signIn.visibility = if (sync == null) View.GONE else View.VISIBLE
        signOut.visibility = if (account == null) View.GONE else View.VISIBLE
        val enabled = !controller.state.active && !controller.state.recordingBusy && !controller.state.accountBusy && !controller.state.configurationBusy
        signIn.isEnabled = enabled
        signOut.isEnabled = enabled
        endSession.isEnabled = controller.state.hasSession && !controller.state.recordingBusy && !controller.state.accountBusy
    }

    private fun showSignIn() {
        if (controller.state.active || controller.state.recordingBusy || controller.state.accountBusy || controller.state.configurationBusy) return
        val sync = hub.synchronization ?: return
        controller.setAccountBusy(true)
        signInDialog = SurferSignInDialog(this, submit = { email, password, complete ->
            sync.signIn(email, password) { result ->
                result.fold(onSuccess = {
                    // A successful explicit login starts a fresh session epoch, even for the same surfer.
                    // The old local recording retains its original owner and queued data.
                    controller.stop {
                        ControllerSyncJob.schedule(applicationContext)
                        if (!destroyed) Toast.makeText(this, "Connected as ${hub.controllerAuth?.current?.email}", Toast.LENGTH_LONG).show()
                        complete(Result.success(Unit))
                    }
                }, onFailure = { complete(Result.failure(it)) })
            }
        }, closed = {
            controller.setAccountBusy(false)
            signInDialog = null
            renderSync()
        }).also { it.dialog.show() }
    }

    private fun showEndDialog() {
        if (endDialog != null || !foreground) return
        endDialog = AlertDialog.Builder(this)
            .setTitle("End session?")
            .setNegativeButton("Cancel") { _, _ -> controller.cancelEnd() }
            .setPositiveButton("End Session") { _, _ -> controller.confirmEnd(now()) }
            .setOnCancelListener { controller.cancelEnd() }
            .create().also { dialog ->
                dialog.setCanceledOnTouchOutside(false)
                dialog.show()
                // Default keyboard/accessibility focus favors the safe action.
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
            }
    }

    private fun scheduleMock() {
        val state = controller.state
        if (foreground && state.active && state.simulatorEnabled && intent.getBooleanExtra(EXTRA_AUTO_GENERATE_MOCK, true)) {
            if (!handler.hasCallbacks(mockTick)) handler.postDelayed(mockTick, 1_000)
        } else handler.removeCallbacks(mockTick)
    }

    private fun refreshMock() {
        if (foreground) {
            handler.removeCallbacks(mockTick)
            mockTick.run()
        }
    }

    private fun connectGlasses() {
        if (hub.equipment.glassesDisabled || controller.state.configurationBusy) return
        withBluetoothPermission {
            glasses.connect()
            ensureSensors()
        }
    }

    private fun withBluetoothPermission(action: () -> Unit) {
        val needed = LiveSensorService.requiredBluetoothPermissions()
        if (needed.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            if (permissionAction != null) return
            runtime.permissionsRequested = true
            permissionAction = action
            bluetoothPermissions.launch(needed)
        } else action()
    }

    private fun selectSensor(kind: SensorKind) = withBluetoothPermission {
        if (controller.state.configurationBusy || controller.state.hasSession || controller.state.recordingBusy) return@withBluetoothPermission
        sensorPicker.open(kind) { address ->
            if (controller.state.configurationBusy || controller.state.hasSession || controller.state.recordingBusy) return@open
            val other = if (kind == SensorKind.HR) SensorKind.ATLAS else SensorKind.HR
            if (address != null && address == selection.address(other)) {
                sensorStatus.text = "Choose a different address for each sensor"
            } else {
                if (address == null) selection.clear(kind) else selection.select(kind, address)
                render(controller.state)
            }
        }
    }

    private fun ensureSensors() {
        val wanted = controller.state.liveSensorsWanted
        if (!wanted) {
            // The service observes this state on its own tick and stops after it
            // has entered foreground. Cancelling a pending foreground start here
            // makes Android crash the app during rapid pause/resume at startup.
            sensorServiceRequested = false
            return
        }
        if (!intent.getBooleanExtra(EXTRA_AUTO_CONNECT_SENSORS, true) || sensorServiceRequested || !foreground) return
        if (LiveSensorService.requiredBluetoothPermissions().any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            if (!runtime.permissionsRequested) withBluetoothPermission { ensureSensors() }
            return
        }
        try {
            startForegroundService(Intent(this, LiveSensorService::class.java))
            sensorServiceRequested = true
        } catch (error: Exception) {
            sensorStatus.text = "Sensors unavailable: ${error.message} · retry Connect sensors"
        }
    }

    override fun onResume() {
        super.onResume()
        SessionButtonService.startIfEnabled(this)
        foreground = true
        if (intent.getBooleanExtra(EXTRA_AUTO_CONNECT_SENSORS, true) && intent.getBooleanExtra(EXTRA_AUTO_CONNECT_GLASSES, true))
            PhoneSetupService.resumeIfEnabled(this)
        sensorServiceRequested = false
        controller.monitorSensors(intent.getBooleanExtra(EXTRA_AUTO_CONNECT_SENSORS, true))
        controller.expireEndConfirmation(now())
        refreshMock()
        render(controller.state)
        if (intent.getBooleanExtra(EXTRA_AUTO_CONNECT_GLASSES, true)) {
            val needed = LiveSensorService.requiredBluetoothPermissions()
            if (needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } || !runtime.permissionsRequested) connectGlasses()
        }
    }

    override fun onPause() {
        foreground = false
        controller.monitorSensors(false)
        handler.removeCallbacks(mockTick)
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        controller.onChange = {}
        hub.synchronization?.onChange = {}
        handler.removeCallbacksAndMessages(null)
        endDialog?.dismiss()
        signInDialog?.dialog?.dismiss()
        sensorPicker.close()
        hub.equipment.unlisten(glassesStatus)
        glasses.onChoose = null
        glassesPicker?.dismiss()
        super.onDestroy()
    }

    private fun label(value: String, size: Float, color: Int = Color.rgb(230, 241, 243)) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); setPadding(0, dp(3), 0, dp(5))
    }
    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value
        isAllCaps = false
        minHeight = dp(48)
        setOnClickListener { action() }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun now() = SystemClock.elapsedRealtime()
}
