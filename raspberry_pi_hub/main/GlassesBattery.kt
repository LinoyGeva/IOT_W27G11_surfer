package org.aerovision.hub

enum class BatteryTone(val argb: Int) {
    GREEN(0xff00ff00.toInt()), ORANGE(0xffffa500.toInt()), RED(0xffff0000.toInt()), UNKNOWN(0xff8a8a8a.toInt()),
}

/** Real SDK device status, deliberately separate from the synthetic metric source. */
data class GlassesBattery(val percentage: Int? = null, val charging: Boolean = false) {
    init { require(percentage == null || percentage in 0..100) }
    val tone: BatteryTone get() = when {
        percentage == null -> BatteryTone.UNKNOWN
        percentage <= 20 -> BatteryTone.RED
        percentage <= 35 -> BatteryTone.ORANGE
        else -> BatteryTone.GREEN
    }
    val chargeRequired get() = percentage != null && percentage <= 10 && !charging
}
