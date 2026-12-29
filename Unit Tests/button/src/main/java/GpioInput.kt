package org.aerovision.buttontest

import java.io.File
import java.io.RandomAccessFile

class GpioInput(private val root: File = File("/sys/class/gpio"),
                private val markers: File = File("/data/misc/aerovision-button-test")) : AutoCloseable {
    private var value: RandomAccessFile? = null
    fun open(bcm: Int) {
        require(bcm in 0..27); check(value == null)
        val chip = root.listFiles()?.singleOrNull { it.name.startsWith("gpiochip") &&
            File(it, "label").readText().trim() == "pinctrl-bcm2711" } ?: error("Pi4 GPIO chip not found")
        val global = File(chip, "base").readText().trim().toInt() + bcm
        check(File(markers, "$bcm.ready").readText().trim() == "pinctrl-bcm2711:$bcm:$global:pull-up") {
            "Run the standalone button provisioning script for this fixture"
        }
        check(File(root, "gpio$global/direction").readText().trim() == "in") { "Expected an input" }
        value = RandomAccessFile(File(root, "gpio$global/value"), "r")
    }
    fun high(): Boolean {
        val source = checkNotNull(value); source.seek(0)
        return when (source.read()) { 48 -> false; 49 -> true; else -> error("Invalid GPIO value") }
    }
    override fun close() { value?.close(); value = null }
}
