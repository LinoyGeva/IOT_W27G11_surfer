package org.aerovision.ledtest

object NativePixels {
    init { System.loadLibrary("aerovision_led_test") }
    external fun report(): String
    external fun open(gpio: Int, cycles: Int): Long
    external fun write(handle: Long, samples: ShortArray)
    external fun close(handle: Long)
}
