package org.aerovision.buttontest

import android.app.Activity
import android.os.*
import android.util.AtomicFile
import android.util.Log
import android.view.WindowManager
import android.widget.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class TestActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var worker: ScheduledExecutorService? = null
    private var input: GpioInput? = null
    private var generation = 0
    private lateinit var status: TextView
    private val bcm get() = intent.getIntExtra("bcm", 23)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24,24,24,24) }
        layout.addView(TextView(this).apply { text = "Physical button test · GPIO$bcm"; textSize = 25f })
        layout.addView(TextView(this).apply { text = "REAL GPIO input · SYNTHETIC demo session/counter.\nNo sensors, accounts, Firebase or training sessions." })
        layout.addView(Button(this).apply { text = "Start GPIO test"; setOnClickListener { start() } })
        layout.addView(Button(this).apply { text = "Stop test"; setOnClickListener { stop(); status.text = "Stopped; held input discarded" } })
        status = TextView(this).apply { text = "Stopped. Prepare GPIO$bcm for this test package first."; textSize = 18f }
        layout.addView(status); setContentView(ScrollView(this).apply { addView(layout) })
        if (intent.getBooleanExtra("auto_start", false)) start()
    }
    private fun start() {
        if (worker != null) return
        val logic = runCatching { ButtonLogic(intent.getLongExtra("debounce_ms", 50), intent.getLongExtra("long_press_ms", 1500)) }
            .getOrElse { status.text = "Invalid timing configuration"; return }
        val demo = DemoSession(); val input = GpioInput(); this.input = input; val epoch = ++generation
        val events = ArrayDeque<String>()
        val task = Executors.newSingleThreadScheduledExecutor(); worker = task
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        var nextSample = SystemClock.elapsedRealtime() + 1000
        var opened = false
        task.scheduleWithFixedDelay({
                try {
                    if (!opened) { input.open(bcm); opened = true }
                    val at = SystemClock.elapsedRealtime(); val high = input.high()
                    if (at >= nextSample) { demo.syntheticSample(); nextSample = at + 1000 }
                    logic.sample(high, at)?.let { press ->
                        val line = "$at ms · $press"; events.addLast(line); while (events.size > 12) events.removeFirst()
                        Log.i("AeroVisionButtonTest", "input=real_gpio demo=synthetic gpio=$bcm $line")
                        if (demo.input(press)) {
                            val saved = runCatching { save(demo) }.isSuccess
                            demo.saved(saved)
                            if (!saved) events.addLast("Demo save failed; ID/counter retained")
                        }
                    }
                    val text = "GPIO$bcm ${if (high) "HIGH · released" else "LOW · pressed"}\nDemo: ${demo.state}\nDemo ID: ${demo.sessionId ?: "none"}\nSynthetic samples: ${demo.samples}\n\n${events.joinToString("\n")}"
                    main.post { if (generation == epoch) status.text = text }
                } catch (error: Exception) { logic.reset(); runCatching { input.close() }; fail(epoch, error) }
            }, 0, 10, TimeUnit.MILLISECONDS)
    }
    private fun save(demo: DemoSession) {
        val file = AtomicFile(File(filesDir, "last-demo-session.json"))
        val stream = file.startWrite()
        try {
            stream.write(JSONObject().put("input_mode", "synthetic_session_from_real_gpio")
                .put("demo_id", demo.sessionId).put("synthetic_samples", demo.samples).toString().toByteArray())
            file.finishWrite(stream)
        } catch (error: Exception) { file.failWrite(stream); throw error }
    }
    private fun fail(epoch: Int, error: Exception) {
        Log.e("AeroVisionButtonTest", "GPIO test failed; check fixture input provisioning", error)
        main.post { if (generation == epoch) { stop(); status.text = "GPIO test unavailable: ${error.message}" } }
    }
    private fun stop() {
        generation++
        val task = worker; val source = input
        worker = null; input = null
        if (task != null) { task.execute { runCatching { source?.close() } }; task.shutdown() }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    override fun onStop() { stop(); super.onStop() }
}
