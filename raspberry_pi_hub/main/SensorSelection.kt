package org.aerovision.hub

import android.content.Context
import android.bluetooth.BluetoothAdapter

/** Local device assignment for this hub. Discovery hints never select a rider's sensor. */
class SensorSelection(context: Context) {
    private val preferences = context.getSharedPreferences("live-sensors", Context.MODE_PRIVATE)
    fun address(sensor: SensorKind): String? = preferences.getString(sensor.name, null)
    fun clear(sensor: SensorKind) { preferences.edit().remove(sensor.name).apply() }
    fun select(sensor: SensorKind, address: String) {
        require(BluetoothAdapter.checkBluetoothAddress(address))
        preferences.edit().putString(sensor.name, address).apply()
    }
}

enum class SensorKind(val label: String) { HR("HR band"), ATLAS("Atlas") }
