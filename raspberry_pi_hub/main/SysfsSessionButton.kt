package org.aerovision.hub

import java.io.File
import java.io.RandomAccessFile

/** Read-only per-pin sysfs access provisioned by the emteria boot script.
 * No root, export, direction/bias writes, GPIO chip access or LED operations in the app.
 */
class SysfsSessionButton(
    private val gpio: File = File("/sys/class/gpio"),
    private val readiness: File = File("/data/misc/aerovision-button"),
) : PhysicalIo {
    private var value: RandomAccessFile? = null
    override fun open(config: PhysicalControlsConfig) {
        check(value == null) { "Button input already open" }
        val chip = gpio.listFiles()?.filter { it.name.startsWith("gpiochip") &&
            File(it, "label").readText().trim() == "pinctrl-bcm2711" }?.singleOrNull()
            ?: error("GPIO_CHIP_UNAVAILABLE: expected Pi 4 pinctrl-bcm2711")
        val base = File(chip, "base").readText().trim().toInt()
        val number = base + config.buttonBcm
        val node = File(gpio, "gpio$number")
        check(File(readiness, "${config.buttonBcm}.ready").readText().trim() ==
            "pinctrl-bcm2711:${config.buttonBcm}:$number:pull-up") {
            "GPIO_SETUP_REQUIRED: run provision-session-button.sh for this BCM pin"
        }
        check(File(node, "direction").readText().trim() == "in") {
            "GPIO_NOT_INPUT: rerun the input-only provisioning script"
        }
        value = RandomAccessFile(File(node, "value"), "r")
    }
    override fun buttonHigh(): Boolean {
        val input = checkNotNull(value) { "Button input is closed" }
        input.seek(0)
        return when (input.read()) {
            '1'.code -> true
            '0'.code -> false
            else -> error("GPIO_INVALID_LEVEL: expected HIGH or LOW; check GPIO setup")
        }
    }
    override fun pixels(colors: List<PixelColor>) = Unit // Button-only driver; never opens GPIO18.
    override fun close() { value?.close(); value = null }
}
