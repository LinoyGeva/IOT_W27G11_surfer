package org.aerovision.hub

/** Narrow JNI boundary; hardware permissions and pin modes are provisioned outside the app. */
object NativeStatusPixels {
    init { System.loadLibrary("aerovision_status_pixels") }
    external fun report(): String
    external fun open(gpio: Int, cycles: Int, readiness: String): Long
    external fun write(handle: Long, frame: ShortArray)
    external fun close(handle: Long)
}
