package org.aerovision.hub

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** One recording worker shared by the sensor service and recreated Activities. */
class HubApplication : Application() {
    private val recording: RecordingWorker by lazy {
        val main = Handler(Looper.getMainLooper())
        RecordingWorker({ RecordingStore(AndroidRecordingDatabase(this)) },
            owner = { BuildConfig.RECORDING_OWNER_ID },
            dispatch = { main.post(it) },
            onFailure = { controller.recordingFailed(it) },
            monotonicClock = SystemClock::elapsedRealtimeNanos,
            freeBytes = { filesDir.usableSpace })
    }
    val controller: SessionController by lazy {
        SessionController(BuildConfig.SIMULATOR_ENABLED, SpeedUnit.fromConfiguration(BuildConfig.SPEED_UNIT), recording)
    }
}
