package org.aerovision.ledtest

import org.aerovision.hub.NativeStatusPixels

/** The fixture and hub use exactly the same driver with separate root-owned readiness. */
object NativePixels {
    fun report(): String = NativeStatusPixels.report()
    fun open(gpio: Int, cycles: Int): Long = NativeStatusPixels.open(
        gpio, cycles, "/data/misc/aerovision-led-test/ready")
    fun write(handle: Long, frame: ShortArray) = NativeStatusPixels.write(handle, frame)
    fun close(handle: Long) = NativeStatusPixels.close(handle)
}
