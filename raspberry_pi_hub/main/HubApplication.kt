package org.aerovision.hub

import android.app.Application

/** One in-memory session shared by the foreground sensor service and recreated Activities. */
class HubApplication : Application() {
    val controller by lazy {
        SessionController(BuildConfig.SIMULATOR_ENABLED, SpeedUnit.fromConfiguration(BuildConfig.SPEED_UNIT))
    }
}
