package org.aerovision.hub

import android.content.Context
import android.bluetooth.BluetoothAdapter

/** Local device assignment for this hub. Discovery hints never select a rider's sensor. */
class SensorSelection(context: Context) {
    private val preferences = context.getSharedPreferences("live-sensors", Context.MODE_PRIVATE)
    fun address(sensor: SensorKind): String? = preferences.getString(sensor.name, null)
    fun name(sensor: SensorKind): String? = preferences.getString("${sensor.name}_NAME", null)
    fun name(sensor: SensorKind, value: String?) {
        check(preferences.edit().apply { if (value == null) remove("${sensor.name}_NAME") else putString("${sensor.name}_NAME", value) }.commit())
    }
    fun clear(sensor: SensorKind) { check(preferences.edit().remove(sensor.name).remove("${sensor.name}_NAME").commit()) }
    fun select(sensor: SensorKind, address: String) {
        require(BluetoothAdapter.checkBluetoothAddress(address))
        check(preferences.edit().putString(sensor.name, address).apply {
            if (this@SensorSelection.address(sensor) != address) remove("${sensor.name}_NAME")
        }.commit())
    }
}

enum class SensorKind(val label: String) { HR("HR band"), ATLAS("Atlas") }
