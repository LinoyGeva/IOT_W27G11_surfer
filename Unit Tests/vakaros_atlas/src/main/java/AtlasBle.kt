@file:Suppress("DEPRECATION") // API 30–32 compatibility paths.

package org.aerovision.vakarostest

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.time.Instant

@SuppressLint("MissingPermission") // Service checks permissions before scan/connect.
class AtlasBle(
    private val context: Context,
    private val status: (String) -> Unit,
    private val device: (ScanResult, Boolean) -> Unit,
    private val reading: (AtlasSample, Long) -> Unit,
    private val clear: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var setup = AtlasSetup()
    private var count = 0L
    private var address = "none"
    private var phase = "idle"
    private var scanTarget: String? = null
    private var scanCount = 0
    private var atlasHintCount = 0
    private var reconnectAddress: String? = null
    private val retries = AtlasRetries()
    private val reconnect = Runnable {
        val target = reconnectAddress
        if (target != null) guard {
            check(adapter?.isEnabled == true) { "Bluetooth is disabled" }
            openConnection(checkNotNull(adapter).getRemoteDevice(target))
        }
    }
    private val deadline = Runnable { fail("Timeout: $phase") }
    private val scanEnd = Runnable {
        stopScan()
        if (scanTarget != null) fail("Device not detected: $scanTarget")
        else report("SCAN_COMPLETE sources=$scanCount atlas_hints=$atlasHintCount. Select an exact address to connect.")
    }

    fun log(message: String) {
        Log.i("VakarosTest", "utc=${Instant.now()} input_mode=live device=$address $message")
    }

    private fun report(message: String) {
        log(message)
        status(message)
    }

    private fun awaitStep(message: String) {
        phase = message
        report(message)
        handler.removeCallbacks(deadline)
        handler.postDelayed(deadline, 15_000)
    }

    private fun guard(action: () -> Unit) {
        try { action() } catch (e: Exception) {
            Log.e("VakarosTest", "GATT failure phase=$phase", e)
            fail("${e.javaClass.simpleName}: ${e.message}")
        }
    }

    fun scan(targetAddress: String? = null) = guard {
        close()
        scanTarget = targetAddress
        reconnectAddress = targetAddress
        address = targetAddress ?: "none"
        scanCount = 0
        atlasHintCount = 0
        check(adapter?.isEnabled == true) { "Enable Bluetooth on the Pi, then scan again" }
        scanner = checkNotNull(adapter?.bluetoothLeScanner) { "BLE scanner unavailable" }
        val seen = mutableSetOf<String>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post {
                    if (scanCallback !== this) return@post
                    guard {
                        val name = result.scanRecord?.deviceName ?: result.device.name
                        val services = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
                        if (seen.add(result.device.address)) {
                            val hint = AtlasProtocol.atlasHint(name, services)
                            scanCount++
                            if (hint) atlasHintCount++
                            log("DETECTED name=$name address=${result.device.address} rssi=${result.rssi} services=$services atlas_hint=$hint")
                            device(result, hint)
                        }
                    }
                }
            }
            override fun onScanFailed(errorCode: Int) {
                handler.post { if (scanCallback === this) fail("Scan failed: $errorCode") }
            }
        }
        scanCallback = callback
        report("Scanning for 10 seconds… target=${targetAddress ?: "manual selection"}")
        // An address filter lets Android continue this scan with the screen off.
        val filters = targetAddress?.let { listOf(ScanFilter.Builder().setDeviceAddress(it).build()) }
        scanner!!.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        handler.postDelayed(scanEnd, 10_000)
    }

    fun connect(selected: BluetoothDevice) = guard {
        close()
        reconnectAddress = selected.address
        openConnection(selected)
    }

    private fun openConnection(selected: BluetoothDevice) {
        closeTransport()
        address = selected.address
        setup = AtlasSetup()
        count = 0
        awaitStep("Connecting to ${selected.name ?: "unnamed"} ($address)…")
        gatt = checkNotNull(selected.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)) {
            "connectGatt returned null"
        }
    }

    fun disconnect() {
        close()
        report("Disconnected. Scan and select to reconnect.")
    }

    private fun stopScan() {
        handler.removeCallbacks(scanEnd)
        val old = scanCallback
        scanCallback = null
        if (old != null) runCatching { scanner?.stopScan(old) }.onFailure { log("Scan cleanup: $it") }
        scanner = null
    }

    fun close() {
        handler.removeCallbacks(reconnect)
        reconnectAddress = null
        retries.reset()
        closeTransport()
        address = "none"
    }

    private fun closeTransport() {
        stopScan()
        handler.removeCallbacks(deadline)
        val old = gatt
        gatt = null // Ignore callbacks from this connection before disconnecting.
        if (old != null) {
            runCatching { old.disconnect() }.onFailure { log("Disconnect cleanup: $it") }
            runCatching { old.close() }.onFailure { log("GATT cleanup: $it") }
        }
        clear()
    }

    private fun fail(message: String) {
        report("FAILED: $message")
        closeTransport()
        handler.removeCallbacks(reconnect)
        if (reconnectAddress != null) {
            val delay = retries.nextDelayMs()
            if (delay != null) {
                report("RETRY ${retries.attempt}/5 same_device=$reconnectAddress delay_ms=$delay")
                handler.postDelayed(reconnect, delay)
            } else {
                report("RETRIES_EXHAUSTED same_device=$reconnectAddress. Service remains running; scan or repeat start to retry.")
            }
        }
    }

    private fun active(connection: BluetoothGatt, action: () -> Unit) {
        handler.post { if (gatt === connection) guard(action) }
    }

    private fun subscribeNext(connection: BluetoothGatt) {
        val next = setup.nextSubscription
        if (next == null) {
            val command = connection.getService(AtlasProtocol.SERVICE).getCharacteristic(AtlasProtocol.COMMAND)
            setup.activate()
            awaitStep("Subscriptions complete; sending 02 09 01 without response…")
            val accepted = if (Build.VERSION.SDK_INT >= 33) {
                connection.writeCharacteristic(command, AtlasProtocol.activation(), BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
            } else {
                command.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                command.value = AtlasProtocol.activation()
                connection.writeCharacteristic(command)
            }
            check(accepted) { "Activation write rejected" }
            return
        }
        val characteristic = connection.getService(AtlasProtocol.SERVICE).getCharacteristic(next)
        awaitStep("Subscribing to $next…")
        log("GATT local_notify uuid=$next instance_id=${characteristic.instanceId}")
        check(connection.setCharacteristicNotification(characteristic, true)) { "Local notification routing failed" }
        val descriptor = checkNotNull(characteristic.getDescriptor(AtlasProtocol.CCCD)) { "Missing CCCD: $next" }
        log("GATT cccd_write characteristic=$next descriptor=${descriptor.uuid}")
        val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            connection.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        } else {
            descriptor.value = value
            connection.writeDescriptor(descriptor)
        }
        check(accepted) { "CCCD write rejected: $next" }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(connection: BluetoothGatt, result: Int, newState: Int) = active(connection) {
            check(result == BluetoothGatt.GATT_SUCCESS) { "Connection status=$result state=$newState" }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    awaitStep("CONNECTED; discovering Atlas services…")
                    check(connection.discoverServices()) { "Service discovery rejected" }
                }
                BluetoothProfile.STATE_DISCONNECTED -> fail("Device disconnected")
            }
        }

        override fun onServicesDiscovered(connection: BluetoothGatt, result: Int) = active(connection) {
            check(result == BluetoothGatt.GATT_SUCCESS) { "Service discovery status=$result" }
            val service = checkNotNull(connection.getService(AtlasProtocol.SERVICE)) { "Atlas service missing" }
            for ((uuid, capability) in listOf(
                AtlasProtocol.MAIN to BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                AtlasProtocol.AUX to BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                AtlasProtocol.COMMAND to BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            )) {
                val characteristic = checkNotNull(service.getCharacteristic(uuid)) { "Missing $uuid" }
                check(characteristic.properties and capability != 0) { "Unexpected properties: $uuid" }
            }
            subscribeNext(connection)
        }

        override fun onDescriptorWrite(connection: BluetoothGatt, descriptor: BluetoothGattDescriptor, result: Int) = active(connection) {
            check(result == BluetoothGatt.GATT_SUCCESS && descriptor.uuid == AtlasProtocol.CCCD) { "CCCD status=$result" }
            setup.subscribed(descriptor.characteristic.uuid)
            subscribeNext(connection)
        }

        override fun onCharacteristicWrite(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, result: Int) = active(connection) {
            check(characteristic.uuid == AtlasProtocol.COMMAND && result == BluetoothGatt.GATT_SUCCESS) { "Activation status=$result" }
            if (count == 0L) report("Activation sent; waiting for valid live packets…")
            // A write callback is not streaming evidence; the deadline remains until a valid packet.
        }

        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            packet(connection, characteristic.uuid, value.copyOf(), SystemClock.elapsedRealtime())
        }

        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            packet(connection, characteristic.uuid, characteristic.value?.copyOf() ?: byteArrayOf(), SystemClock.elapsedRealtime())
        }
    }

    private fun packet(connection: BluetoothGatt, channel: java.util.UUID, bytes: ByteArray, receivedMs: Long) = active(connection) {
        val hex = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        log("RX mono_ms=$receivedMs channel=$channel raw=$hex")
        if (setup.activationSent) {
            val sample = AtlasProtocol.decode(channel, bytes)
            if (sample != null) {
                handler.removeCallbacks(deadline)
                if (count++ == 0L) {
                    retries.reset()
                    report("STREAMING from $address; compare GPS and angles with Atlas")
                }
                log("VALUE n=$count mono_ms=$receivedMs heel_trim_verified=false heading_verified=false cog_mapping=human_screen_confirmed sog_mapping=human_screen_confirmed $sample sog_knots=${sample.sogKnots} trim_signed=${AtlasProtocol.signed(sample.trimRaw)} heel_signed=${AtlasProtocol.signed(sample.heelRaw)}")
                reading(sample, receivedMs)
            }
        }
    }
}
