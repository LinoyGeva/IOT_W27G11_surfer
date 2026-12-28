package org.aerovision.hub

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.io.File

/** Button input unit tests: synthetic filesystem, not physical GPIO evidence. */
class SysfsSessionButtonTest {
    @Test fun resolvesKernelBaseAndReadsOnlyTheConfiguredInput() {
        val root = Files.createTempDirectory("synthetic-gpio").toFile()
        try {
            val chip = File(root, "gpiochip512").apply { mkdir() }
            File(chip, "label").writeText("pinctrl-bcm2711\n"); File(chip, "base").writeText("512\n")
            val pin = File(root, "gpio529").apply { mkdir() }
            File(pin, "direction").writeText("in\n"); val value = File(pin, "value").apply { writeText("1\n") }
            val ready = File(root, "ready").apply { mkdir() }
            val stamp = File(ready, "17.ready").apply { writeText("pinctrl-bcm2711:17:529:pull-up\n") }
            val io = SysfsSessionButton(root, ready)
            io.open(PhysicalControlsConfig()); assertTrue(io.buttonHigh())
            value.writeText("0\n"); assertFalse(io.buttonHigh())
            value.writeText("x\n"); assertThrows(IllegalStateException::class.java) { io.buttonHigh() }
            io.pixels(List(5) { PixelColor.GREEN }); assertFalse(File(root, "gpio530").exists())
            io.close(); assertThrows(IllegalStateException::class.java) { io.buttonHigh() }
            stamp.writeText("unverified"); assertThrows(IllegalStateException::class.java) { io.open(PhysicalControlsConfig()) }
            stamp.writeText("pinctrl-bcm2711:17:529:pull-up\n")
            File(pin, "direction").writeText("out\n")
            assertThrows(IllegalStateException::class.java) { io.open(PhysicalControlsConfig()) }
        } finally { root.deleteRecursively() }
    }
}
