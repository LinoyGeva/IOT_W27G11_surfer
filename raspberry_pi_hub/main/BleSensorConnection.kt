@file:Suppress("DEPRECATION") // API 30–32 GATT write/notification paths.

package org.aerovision.hub

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID

/** Owns exactly one GATT and retry loop for one explicitly selected address. Main thread only. */
@SuppressLint("MissingPermission") // LiveSensorService checks permissions before starting.
class BleSensorConnection(
    private val context: Context,
    private val profile: BleProfile,
    private val status: (String) -> Unit,
    private val clear: () -> Unit,
    private val packet: (UUID, ByteArray, Long) -> Boolean,
) {
    var connectionState = ConnectionState.DISCONNECTED; private set
    private val handler = Handler(Looper.getMainLooper())
    private var target: String? = null
    private var scanner: BluetoothLeScanner? = null
    private var scan: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var setup = BleSetup(profile)
    private var retryDelay = INITIAL_RETRY_MS
    private val timeout = Runnable { fail("No progress / valid data for 15s") }
    private val retry = Runnable { findTarget() }

    fun start(address: String) {
        if (target == address) return
        stop()
        target = address
        retryDelay = INITIAL_RETRY_MS
        findTarget()
    }

    fun stop() {
        target = null
        connectionState = ConnectionState.DISCONNECTED
        handler.removeCallbacksAndMessages(null)
        disposeConnection()
    }

    private fun guard(action: () -> Unit) {
        try { action() } catch (error: Exception) {
            fail("${error.javaClass.simpleName}: ${error.message}")
        }
    }

    private fun deadline() {
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, PROGRESS_TIMEOUT_MS)
    }

    private fun findTarget() = guard {
        val address = target ?: return@guard
        connectionState = ConnectionState.ATTEMPTING
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        check(adapter?.isEnabled == true) { "Enable Bluetooth" }
        val activeScanner = checkNotNull(adapter.bluetoothLeScanner) { "BLE scanner unavailable" }
        scanner = activeScanner
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post {
                    if (scan !== this || target != result.device.address) return@post
                    guard {
                        stopScan()
                        setup = BleSetup(profile)
                        status("Connecting")
                        deadline()
                        gatt = checkNotNull(result.device.connectGatt(context, false, events, BluetoothDevice.TRANSPORT_LE))
                    }
                }
            }
            override fun onScanFailed(errorCode: Int) {
                handler.post { if (scan === this) fail("Scan failed ($errorCode)") }
            }
        }
        scan = callback
        status("Finding $address")
        deadline()
        // Address-filtered scanning also works with the Pi display asleep.
        activeScanner.startScan(listOf(ScanFilter.Builder().setDeviceAddress(address).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
    }

    private fun stopScan() {
        val old = scan
        scan = null
        if (old != null) runCatching { scanner?.stopScan(old) }
        scanner = null
    }

    private fun disposeConnection() {
        stopScan()
        handler.removeCallbacks(timeout)
        val old = gatt
        gatt = null // Invalidate callbacks before invoking platform cleanup.
        if (old != null) {
            runCatching { old.disconnect() }
            runCatching { old.close() }
        }
        clear()
    }

    private fun fail(message: String) {
        disposeConnection()
        if (target == null) return
        connectionState = ConnectionState.ATTEMPTING
        status("$message; retry in ${retryDelay / 1000}s")
        handler.removeCallbacks(retry)
        handler.postDelayed(retry, retryDelay)
        retryDelay = (retryDelay * 2).coerceAtMost(MAX_RETRY_MS)
    }

    private fun active(connection: BluetoothGatt, action: () -> Unit) {
        handler.post { if (gatt === connection && target != null) guard(action) }
    }

    private fun subscribeNext(connection: BluetoothGatt) {
        val service = checkNotNull(connection.getService(profile.service))
        val next = setup.nextSubscription
        if (next == null) {
            setup.beginStreaming()
            profile.command?.let { uuid ->
                val command = checkNotNull(service.getCharacteristic(uuid))
                val accepted = if (Build.VERSION.SDK_INT >= 33) {
                    connection.writeCharacteristic(command, profile.activation,
                        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
                } else {
                    command.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    command.value = profile.activation
                    connection.writeCharacteristic(command)
                }
                check(accepted) { "Activation write rejected" }
            }
            status(if (profile.command == null) "Waiting for live data" else "Activation sent; waiting for live data")
            deadline()
            return
        }
        val characteristic = checkNotNull(service.getCharacteristic(next))
        check(connection.setCharacteristicNotification(characteristic, true)) { "Notification routing rejected" }
        val descriptor = checkNotNull(characteristic.getDescriptor(CCCD)) { "Missing CCCD" }
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            connection.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            connection.writeDescriptor(descriptor)
        }
        check(accepted) { "Subscription write rejected" }
        status("Subscribing $next")
        deadline()
    }

    private val events = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(connection: BluetoothGatt, result: Int, newState: Int) = active(connection) {
            check(result == BluetoothGatt.GATT_SUCCESS) { "GATT status $result" }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectionState = ConnectionState.CONNECTED
                    status("Discovering services")
                    check(connection.discoverServices()) { "Service discovery rejected" }
                    deadline()
                }
                BluetoothProfile.STATE_DISCONNECTED -> fail("Disconnected")
            }
        }

        override fun onServicesDiscovered(connection: BluetoothGatt, result: Int) = active(connection) {
            check(result == BluetoothGatt.GATT_SUCCESS) { "Service discovery status $result" }
            val service = checkNotNull(connection.getService(profile.service)) { "Required service missing" }
            profile.notifications.forEach { uuid ->
                val characteristic = checkNotNull(service.getCharacteristic(uuid)) { "Missing $uuid" }
                check(characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) { "Notify unsupported" }
            }
            profile.command?.let { uuid ->
                val command = checkNotNull(service.getCharacteristic(uuid)) { "Activation characteristic missing" }
                check(command.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) { "Activation unsupported" }
            }
            subscribeNext(connection)
        }

        override fun onDescriptorWrite(connection: BluetoothGatt, descriptor: BluetoothGattDescriptor, result: Int) = active(connection) {
            check(result == BluetoothGatt.GATT_SUCCESS && descriptor.uuid == CCCD) { "Subscription status $result" }
            setup.subscribed(descriptor.characteristic.uuid)
            subscribeNext(connection)
        }

        override fun onCharacteristicWrite(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, result: Int) = active(connection) {
            check(characteristic.uuid == profile.command && result == BluetoothGatt.GATT_SUCCESS) { "Activation status $result" }
        }

        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            receive(connection, characteristic.uuid, value.copyOf(), SystemClock.elapsedRealtime())
        }

        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            receive(connection, characteristic.uuid, characteristic.value?.copyOf() ?: byteArrayOf(), SystemClock.elapsedRealtime())
        }
    }

    private fun receive(connection: BluetoothGatt, channel: UUID, bytes: ByteArray, receivedMs: Long) = active(connection) {
        if (setup.streaming && packet(channel, bytes, receivedMs)) {
            retryDelay = INITIAL_RETRY_MS
            status("Live")
            deadline() // Only decoded measurements can keep this connection healthy.
        }
    }

    companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val PROGRESS_TIMEOUT_MS = 15_000L
        const val INITIAL_RETRY_MS = 3_000L
        const val MAX_RETRY_MS = 30_000L
    }
}
