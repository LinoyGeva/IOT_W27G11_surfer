@file:Suppress("DEPRECATION") // API 30–32 notification path.

package org.aerovision.hub

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import org.json.JSONObject

/** One phone at a time; all mutable state is confined to main. Permissions checked by service. */
@SuppressLint("MissingPermission")
class ProvisioningGatt(context: Context, private val pairedControls: Boolean, private val status: (String) -> Unit) : AutoCloseable {
    private val context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val manager = this.context.getSystemService(BluetoothManager::class.java)
    private var server: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertising: AdvertiseCallback? = null
    private var peer: BluetoothDevice? = null
    private var leaseAddress: String? = null
    private var engine: PhoneProvisioning? = null
    private var frames = ProvisioningFrames()
    private var pages = ProvisioningPages()
    private var mtu = 23
    private val linkMtus = linkedMapOf<BluetoothDevice, Int>()
    private var subscribed = false
    private var notifying = false
    private var hintPending = false
    private var infoSnapshot = byteArrayOf()
    private val expire = Runnable { releaseLease() }
    private val expireFrame = Runnable { frames.reset() }

    fun start() {
        check(server == null)
        check(manager?.adapter?.isEnabled == true) { "Enable Bluetooth" }
        advertiser = checkNotNull(manager.adapter.bluetoothLeAdvertiser) { "BLE advertising unavailable on this image" }
        val gatt = checkNotNull(manager.openGattServer(context, callbacks)) { "GATT server unavailable" }
        server = gatt
        val service = BluetoothGattService(ProvisioningWire.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(BluetoothGattCharacteristic(ProvisioningWire.INFO,
            BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ))
        val state = BluetoothGattCharacteristic(ProvisioningWire.STATE,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED_MITM)
        state.addDescriptor(BluetoothGattDescriptor(CCCD,
            BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED_MITM or BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED_MITM))
        service.addCharacteristic(state)
        service.addCharacteristic(BluetoothGattCharacteristic(ProvisioningWire.COMMAND,
            BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED_MITM))
        check(gatt.addService(service)) { "Service registration rejected" }
        status("Registering phone setup")
    }

    private fun advertise() {
        // Connection callbacks can repeat. Keep the pending/active advertiser owned
        // until it is explicitly stopped instead of losing its callback handle.
        if (server == null || peer != null || advertising != null) return
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settings: AdvertiseSettings) {
                handler.post { if (advertising === this && server != null) status("Phone setup available over Bluetooth") }
            }
            override fun onStartFailure(errorCode: Int) {
                handler.post {
                    if (advertising === this && server != null) {
                        advertising = null
                        runCatching { advertiser?.stopAdvertising(this) }
                        status("Advertising failed ($errorCode); stop and retry")
                    }
                }
            }
        }
        advertising = callback
        val name = manager?.adapter?.name
        val response = if (name != null && name.toByteArray(Charsets.UTF_8).size <= 26)
            AdvertiseData.Builder().setIncludeDeviceName(true).build() else null
        advertiser!!.startAdvertising(AdvertiseSettings.Builder().setConnectable(true)
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).build(),
            AdvertiseData.Builder().addServiceUuid(ParcelUuid(ProvisioningWire.SERVICE)).build(), response, callback)
    }

    private fun stopAdvertising() {
        val callback = advertising; advertising = null
        callback?.let { runCatching { advertiser?.stopAdvertising(it) } }
    }

    private fun authorized(device: BluetoothDevice) = pairedControls && device == peer &&
        device.bondState == BluetoothDevice.BOND_BONDED

    private fun info(): ByteArray {
        val capability = runCatching { AndroidProvisioningWifi(context).capabilities() }.getOrNull()
        return JSONObject().put("version", 1).put("wire_version", 1).put("platform", "android")
            .put("controls", if (pairedControls) "ANDROID_AUTHENTICATED_PAIRING" else "READ_ONLY")
            .put("diagnostics_supported", true)
            .put("equipment_supported", true)
            .put("saved_wifi_supported", true)
            .put("account_supported", BuildConfig.HUB_SIGNING_PUBLIC_KEY.isNotEmpty())
            .put("scan_available", capability?.scan == true).put("configure_available", capability?.configure == true)
            .put("wifi_reason", capability?.reason?.name ?: if (capability == null) "UNAVAILABLE" else JSONObject.NULL)
            .put("backend_status", "NOT_CHECKED").toString().toByteArray(Charsets.UTF_8)
    }

    private fun lease(device: BluetoothDevice): PhoneProvisioning {
        check(authorized(device))
        handler.removeCallbacks(expire)
        if (engine == null) {
            leaseAddress = device.address
            engine = PhoneProvisioning(AndroidProvisioningWifi(context), AndroidEquipment(context as HubApplication),
                if (BuildConfig.HUB_SIGNING_PUBLIC_KEY.isNotEmpty()) AndroidPhoneAccount(context) else null,
                health = { setupHealth(context as HubApplication) }, now = SystemClock::elapsedRealtime,
                utc = { (context as HubApplication).clock.takeIf { it.ready }?.now() }).also { current ->
                current.onChange = { notifyHint() }
            }
        }
        check(leaseAddress == device.address)
        return engine!!
    }

    private fun snapshot(): ByteArray = checkNotNull(engine).snapshot()

    private fun notifyHint() {
        val device = peer ?: return
        if (!subscribed || !authorized(device)) return
        if (notifying) { hintPending = true; return }
        val characteristic = server?.getService(ProvisioningWire.SERVICE)?.getCharacteristic(ProvisioningWire.STATE) ?: return
        val accepted = if (Build.VERSION.SDK_INT >= 33)
            server!!.notifyCharacteristicChanged(device, characteristic, false, byteArrayOf(1)) == BluetoothStatusCodes.SUCCESS
        else { characteristic.value = byteArrayOf(1); server!!.notifyCharacteristicChanged(device, characteristic, false) }
        notifying = accepted
    }

    private fun reply(device: BluetoothDevice, requestId: Int, code: Int, offset: Int = 0, value: ByteArray? = null) {
        server?.sendResponse(device, requestId, code, offset, value)
    }

    private fun dispatch(device: BluetoothDevice, requestId: Int? = null, block: () -> Unit) {
        handler.post {
            if (server == null) return@post
            // Android also reports the hub's outgoing sensor/glasses links here.
            // Only access to our service identifies a setup client, never an ACL event.
            if (requestId != null && peer == null && (leaseAddress == null || leaseAddress == device.address)) {
                peer = device; mtu = linkMtus[device] ?: 23
                subscribed = false; notifying = false; hintPending = false
                frames.reset(); pages = ProvisioningPages()
                handler.removeCallbacks(expire); handler.removeCallbacks(expireFrame)
                stopAdvertising()
                status("Phone connected · ${if (pairedControls) "protected controls require Android pairing" else "discovery only"}")
            }
            if (device == peer) block()
            else if (requestId != null) reply(device, requestId, BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION)
        }
    }

    private val callbacks = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(code: Int, service: BluetoothGattService) {
            handler.post {
                if (server == null || service.uuid != ProvisioningWire.SERVICE) return@post
                if (code == BluetoothGatt.GATT_SUCCESS) runCatching { advertise() }.onFailure { status("BLE advertising unavailable; stop and retry") }
                else status("GATT registration failed ($code); stop and retry")
            }
        }
        override fun onConnectionStateChange(device: BluetoothDevice, code: Int, state: Int) {
            handler.post {
                if (server == null || state != BluetoothProfile.STATE_DISCONNECTED) return@post
                linkMtus.remove(device)
                if (device == peer) {
                    peer = null; subscribed = false; notifying = false; hintPending = false
                    frames.reset(); pages = ProvisioningPages(); handler.removeCallbacks(expireFrame)
                    // Preserve accepted Wi-Fi work/retries through a short browser/radio disconnect.
                    handler.postDelayed(expire, LEASE_GRACE_MS)
                    status("Phone disconnected · setup remains available")
                    runCatching { advertise() }.onFailure { status("Advertising restart failed; stop and retry") }
                }
            }
        }
        override fun onMtuChanged(device: BluetoothDevice, value: Int) {
            handler.post {
                if (server == null) return@post
                if (device !in linkMtus && linkMtus.size >= 8) linkMtus.keys.firstOrNull { it != peer }?.let(linkMtus::remove)
                linkMtus[device] = value.coerceIn(23, 517)
                if (device == peer) mtu = linkMtus.getValue(device)
            }
        }
        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) = dispatch(device, requestId) {
            try {
                val value = when (characteristic.uuid) {
                    ProvisioningWire.INFO -> {
                        if (offset == 0) infoSnapshot = info()
                        val bytes = infoSnapshot; require(offset in 0..bytes.size)
                        bytes.copyOfRange(offset, minOf(bytes.size, offset + mtu - 1))
                    }
                    ProvisioningWire.STATE -> {
                        if (!authorized(device)) { reply(device, requestId, BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION); return@dispatch }
                        lease(device); pages.read(offset, mtu)
                    }
                    else -> { reply(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED); return@dispatch }
                }
                reply(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            } catch (_: Exception) { reply(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET) }
        }
        override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            prepared: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            val bytes = value.copyOf()
            dispatch(device, requestId) {
                var code = BluetoothGatt.GATT_SUCCESS
                if (!authorized(device)) code = BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION
                else if (prepared || offset != 0 || characteristic.uuid != ProvisioningWire.COMMAND) code = BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                else try {
                    val current = lease(device)
                    val action = frames.accept(bytes, SystemClock.elapsedRealtime())
                    handler.removeCallbacks(expireFrame)
                    if (frames.pending) handler.postDelayed(expireFrame, ProvisioningWire.FRAME_TIMEOUT_MS)
                    when (action) {
                        is ProvisioningAction.Command -> { current.submit(action.bytes, authorized = true); notifyHint() }
                        is ProvisioningAction.Diagnostics -> pages.capture(current.diagnosticPage(action.after))
                        ProvisioningAction.Snapshot -> pages.capture(snapshot())
                        is ProvisioningAction.Seek -> pages.seek(action.offset)
                        null -> Unit
                    }
                } catch (_: Exception) { code = BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH }
                if (responseNeeded) reply(device, requestId, code)
            }
        }
        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) = dispatch(device, requestId) {
            if (!authorized(device)) reply(device, requestId, BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION)
            else if (offset != 0 || descriptor.uuid != CCCD) reply(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET)
            else reply(device, requestId, BluetoothGatt.GATT_SUCCESS, 0,
                if (subscribed) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
        }
        override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            prepared: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            val bytes = value.copyOf()
            dispatch(device, requestId) {
                val code = when {
                    !authorized(device) -> BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION
                    prepared || offset != 0 || descriptor.uuid != CCCD -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                    bytes.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) -> { subscribed = true; BluetoothGatt.GATT_SUCCESS }
                    bytes.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) -> { subscribed = false; BluetoothGatt.GATT_SUCCESS }
                    else -> BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH
                }
                if (responseNeeded) reply(device, requestId, code)
            }
        }
        override fun onNotificationSent(device: BluetoothDevice, status: Int) = dispatch(device) {
            notifying = false
            if (hintPending) { hintPending = false; notifyHint() }
        }
    }

    private fun releaseLease() {
        engine?.onChange = {}; engine?.close(); engine = null; leaseAddress = null
        frames.reset(); pages = ProvisioningPages()
    }
    override fun close() {
        handler.removeCallbacksAndMessages(null)
        val old = server; server = null
        stopAdvertising(); advertiser = null
        peer?.let { device -> runCatching { old?.cancelConnection(device) } }; peer = null
        runCatching { old?.close() }; releaseLease()
        linkMtus.clear()
    }
    companion object {
        val CCCD: java.util.UUID = java.util.UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val LEASE_GRACE_MS = 120_000L
    }
}
