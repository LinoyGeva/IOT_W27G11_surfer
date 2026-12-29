package org.aerovision.hub

/** Debug-only, opt-in JNI discovery. There is intentionally no init/render entry point. */
object NativePhysicalProbe {
    private var loaded = false
    @Synchronized fun inspect(): String {
        check(BuildConfig.NATIVE_PHYSICAL_PROBE) { "Build with -PnativePhysicalProbe=true" }
        if (!loaded) { System.loadLibrary("aerovision_physical_probe"); loaded = true }
        return report()
    }
    private external fun report(): String
}
