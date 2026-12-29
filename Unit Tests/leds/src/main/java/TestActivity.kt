package org.aerovision.ledtest

import org.aerovision.hub.SmiWaveform

import android.app.Activity
import android.os.*
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.*
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class TestActivity : Activity() {
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadScheduledExecutor()
    private var ticker:ScheduledFuture<*>?=null
    private var validConfiguration=false
    private var generation=0
    private var handle=0L // Accessed only on the worker.
    @Volatile private var inputs=LedInputs()
    @Volatile private var brightness=32
    @Volatile private var pattern="Roles"
    private var message="PREVIEW ONLY · hardware has not been started"
    private lateinit var status:TextView
    private lateinit var diagnostics:TextView
    private val previews=mutableListOf<TextView>()
    private val gpio get()=intent.getIntExtra("gpio",18)
    private val cycles get()=intent.getIntExtra("cycles",20)
    private val halfPeriod get()=intent.getLongExtra("blink_ms",500)
    private val colorOrder get()=intent.getStringExtra("color_order")?:"GRB"
    private val order by lazy { (intent.getStringExtra("pixel_order")?:"GLASSES,ATLAS,HR,WIFI,SESSION").split(',').map(Role::valueOf) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(24,24,24,24) }
        fun text(value:String,size:Float=17f)=TextView(this).apply { text=value;textSize=size;layout.addView(this) }
        text("Five-pixel LED test · GPIO$gpio",25f)
        text("SYNTHETIC/manual connection and session inputs. No BLE sensors, accounts, cloud or hub integration.")
        text("The five rectangles are a screen preview. Physical output is separate and must be explicitly prepared/started.")
        status=text(message)
        try {
            pattern=intent.getStringExtra("pattern")?:"Roles"
            require(pattern in listOf("Roles","Five colors","Chase"))
            brightness=intent.getIntExtra("brightness",32)
            inputs.rgb(0,brightness,halfPeriod,order)
            SmiWaveform.encode(IntArray(5),gpio,cycles,colorOrder)
        }catch(error:IllegalArgumentException){
            status.text="Invalid test configuration: ${error.message}"
            setContentView(layout);return
        }
        for(role in order) previews+=text(role.name).apply { setPadding(12,12,12,12) }
        selector(layout,"Pattern",listOf("Roles","Five colors","Chase"),pattern){pattern=it}
        for(role in Role.entries.filter{it!=Role.SESSION}) selector(layout,role.name,Link.entries.map{it.name}) { choice ->
            inputs=inputs.copy(links=inputs.links+(role to Link.valueOf(choice)))
        }
        selector(layout,"SESSION",Session.entries.map{it.name}){inputs=inputs.copy(session=Session.valueOf(it))}
        layout.addView(CheckBox(this).apply {
            text="Pending uploads (synthetic buffer)"
            setOnCheckedChangeListener { _, checked -> inputs=inputs.copy(pendingUploads=if(checked)1 else 0) }
        })
        text("Brightness")
        layout.addView(SeekBar(this).apply { max=255;progress=brightness;setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(view:SeekBar?,value:Int,fromUser:Boolean){brightness=value}
            override fun onStartTrackingTouch(view:SeekBar?)=Unit
            override fun onStopTrackingTouch(view:SeekBar?)=Unit
        }) })
        layout.addView(Button(this).apply { text="Read hardware report (no output)";setOnClickListener{
            worker.execute{val report=runCatching{NativePixels.report()}.getOrElse{"Native report unavailable: ${it.message}"};main.post{diagnostics.text=report}}
        } })
        layout.addView(Button(this).apply { text="Start prepared SMI hardware test";setOnClickListener{startHardware()} })
        layout.addView(Button(this).apply { text="Stop physical output";setOnClickListener{worker.execute{
            message=runCatching{stopHardware()}.fold(
                onSuccess={"PREVIEW ONLY · blackout sent; output stopped"},
                onFailure={Log.e("AeroVisionLedTest","Blackout failed",it);"PREVIEW ONLY · blackout failed: ${it.message}"})
        }} })
        diagnostics=text("No hardware report read yet.",14f)
        setContentView(ScrollView(this).apply{addView(layout)})
    }
    override fun onStart(){
        super.onStart()
        if(!::diagnostics.isInitialized)return
        try {
            inputs.rgb(0,brightness,halfPeriod,order)
            SmiWaveform.encode(IntArray(5),gpio,cycles,colorOrder)
        }catch(error:IllegalArgumentException){status.text="Invalid test configuration: ${error.message}";return}
        validConfiguration=true
        message="PREVIEW ONLY · hardware has not been started"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val epoch=++generation
        worker.execute {
            val report=runCatching{NativePixels.report()}.getOrElse{"Native report unavailable: ${it.message}"}
            Log.i("AeroVisionLedTest",report)
            main.post{if(generation==epoch)diagnostics.text=report}
        }
        if(intent.getBooleanExtra("auto_output",false))startHardware()
        ticker=worker.scheduleWithFixedDelay({
            try{
                val now=SystemClock.elapsedRealtime()
                val frame=when(pattern){
                    "Five colors"->intArrayOf(0xff0000,0x00ff00,0x0000ff,0xffffff,0xff8000).map{scale(it,brightness)}.toIntArray()
                    "Chase"->IntArray(5){if(it==(now/halfPeriod%5).toInt())scale(0xff8000,brightness)else 0}
                    else->inputs.rgb(now,brightness,halfPeriod,order)
                }
                if(handle!=0L) deliverSmiFrame(SmiWaveform.encode(frame,gpio,cycles,colorOrder)){NativePixels.write(handle,it)}
                val label=message
                main.post{if(generation==epoch){
                    status.text=label
                    frame.forEachIndexed{i,rgb->previews[i].apply{
                        setBackgroundColor(0xff000000.toInt() or rgb);setTextColor(if(rgb==0xffffff)0xff000000.toInt()else 0xffffffff.toInt())
                        text="${i+1} ${order[i]} · #${rgb.toString(16).padStart(6,'0')}"
                    }}
                }}
            }catch(error:Exception){
                runCatching{stopHardware()};message="PREVIEW ONLY · physical output failed: ${error.message}"
                Log.e("AeroVisionLedTest",message,error)
                main.post{if(generation==epoch)status.text=message}
            }
        },0,100,TimeUnit.MILLISECONDS)
    }
    private fun startHardware(){if(!validConfiguration)return;worker.execute{
        try{
            if(handle==0L)handle=NativePixels.open(gpio,cycles)
            message="REAL SMI OUTPUT · synthetic test inputs · $colorOrder · clock125MHz/$cycles · verify optical/timing results"
            Log.i("AeroVisionLedTest",message)
        }catch(error:Exception){message="PREVIEW ONLY · hardware unavailable: ${error.message}";Log.e("AeroVisionLedTest",message,error)}
        catch(error:LinkageError){message="PREVIEW ONLY · native library unavailable: ${error.message}";Log.e("AeroVisionLedTest",message,error)}
    }}
    private fun stopHardware(){
        val old=handle;handle=0
        if(old!=0L){try{
            deliverSmiFrame(SmiWaveform.encode(IntArray(5),gpio,cycles,colorOrder)){NativePixels.write(old,it)}
        }finally{NativePixels.close(old)}}
    }
    private fun selector(layout:LinearLayout,label:String,choices:List<String>,initial:String=choices.first(),selected:(String)->Unit){
        layout.addView(TextView(this).apply{text=label})
        layout.addView(Spinner(this).apply{
            adapter=ArrayAdapter(this@TestActivity,android.R.layout.simple_spinner_dropdown_item,choices)
            setSelection(choices.indexOf(initial).coerceAtLeast(0))
            onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){selected(choices[position])}
                override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            }
        })
    }
    override fun onStop(){
        generation++
        ticker?.cancel(false);ticker=null
        worker.execute{runCatching{stopHardware()}.onFailure{Log.e("AeroVisionLedTest","Background blackout failed",it)}}
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onStop()
    }
    override fun onDestroy(){worker.shutdown();super.onDestroy()}
}
