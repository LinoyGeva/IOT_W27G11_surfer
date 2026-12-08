package org.aerovision.hub

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.os.Handler
import android.os.Looper
import org.aerovision.hub.garmin_hrm.HeartRateProtocol
import org.aerovision.hub.vakaros_atlas.AtlasProtocol

/** Discovery only. An operator selects an exact address even when there is just one hint. */
@SuppressLint("MissingPermission") // Activity grants runtime permissions before open().
class SensorPicker(private val activity: Activity) {
    private val handler = Handler(Looper.getMainLooper())
    private var scanner: BluetoothLeScanner? = null
    private var scan: ScanCallback? = null
    private var dialog: AlertDialog? = null

    fun open(kind: SensorKind, selected: (String?) -> Unit) {
        close()
        val devices = linkedMapOf<String, Pair<String, Boolean>>()
        val labels = mutableListOf<String>()
        val addresses = mutableListOf<String>()
        val adapter = android.widget.ArrayAdapter(activity, android.R.layout.simple_list_item_1, labels)
        val picker = AlertDialog.Builder(activity).setTitle("Select ${kind.label} · scanning…")
            .setAdapter(adapter) { _, index -> selected(addresses[index]) }
            .setNeutralButton("Clear selection") { _, _ -> selected(null) }
            .setNegativeButton("Cancel", null).create()
        dialog = picker
        picker.setOnDismissListener { close() }
        picker.show()
        try {
            val bluetooth = activity.getSystemService(BluetoothManager::class.java)?.adapter
            check(bluetooth?.isEnabled == true) { "Enable Bluetooth, then retry" }
            val activeScanner = checkNotNull(bluetooth.bluetoothLeScanner)
            scanner = activeScanner
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    handler.post {
                        if (scan !== this) return@post
                        val name = result.scanRecord?.deviceName ?: "Unnamed"
                        val services = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
                        val hint = when (kind) {
                            SensorKind.HR -> HeartRateProtocol.SERVICE in services || name.contains("HRM", true) || name.contains("Garmin", true)
                            SensorKind.ATLAS -> AtlasProtocol.atlasHint(name, services)
                        }
                        if (devices.put(result.device.address, "$name · ${result.device.address}${if (hint) " · ${kind.label} hint" else ""}" to hint) == null) {
                            // Preserve row positions while the operator is selecting.
                            addresses += result.device.address
                            labels += devices.getValue(result.device.address).first
                            adapter.notifyDataSetChanged()
                        }
                    }
                }
                override fun onScanFailed(errorCode: Int) {
                    handler.post {
                        if (scan === this) {
                            stopScan()
                            picker.setTitle("Scan failed ($errorCode) · retry selection")
                        }
                    }
                }
            }
            scan = callback
            activeScanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            handler.postDelayed({
                if (scan !== callback) return@postDelayed
                stopScan()
                picker.setTitle(if (devices.isEmpty()) "No devices · power on and retry" else "Select ${kind.label} · verify address")
            }, 8_000)
        } catch (error: Exception) {
            stopScan()
            picker.setTitle(error.message ?: "Bluetooth unavailable")
        }
    }

    private fun stopScan() {
        val old = scan
        scan = null
        if (old != null) runCatching { scanner?.stopScan(old) }
        scanner = null
        handler.removeCallbacksAndMessages(null)
    }

    fun close() {
        stopScan()
        val old = dialog
        dialog = null
        old?.setOnDismissListener(null)
        old?.dismiss()
    }
}
