package org.aerovision.hub

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Explicit opt-in; advertising never waits for Wi-Fi, Firebase or sensor readiness. */
class PhoneSetupService : Service() {
    private var gatt: ProvisioningGatt? = null
    private var running = false
    private val bluetooth = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            if (!running) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> runCatching { startGatt() }.onFailure { status = "Bluetooth setup failed; stop and retry" }
                BluetoothAdapter.STATE_OFF -> { gatt?.close(); gatt = null; status = "Bluetooth is off; setup will resume when it is enabled" }
            }
        }
    }
    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(bluetooth, filter, Context.RECEIVER_EXPORTED)
        else registerReceiver(bluetooth, filter)
    }
    private fun startGatt() {
        if (gatt != null) return
        if (getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled != true) {
            status = "Bluetooth is off; setup will resume when it is enabled"; return
        }
        val owner = ProvisioningGatt(this, BuildConfig.PAIRED_WIFI_SETUP) { status = it }
        gatt = owner
        try { owner.start() } catch (error: Exception) { owner.close(); gatt = null; throw error }
    }
    override fun onBind(intent: Intent): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null && !getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("enabled", false)) {
            stopSelf(); return START_NOT_STICKY
        }
        if (intent?.action == STOP) {
            running = false
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("enabled", false).apply()
            stopSelf(); return START_NOT_STICKY
        }
        try {
            check(bluetoothPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) { "Bluetooth permissions required" }
            val notifications = getSystemService(NotificationManager::class.java)
            notifications.createNotificationChannel(NotificationChannel("phone-setup", "Phone setup", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(this, 0, Intent(this, PhoneSetupActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(this, 0, Intent(this, PhoneSetupService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(this, "phone-setup").setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("AeroVision · phone setup").setContentText("Bluetooth setup is available; Wi-Fi is optional.")
                .setContentIntent(open).addAction(Notification.Action.Builder(null, "Stop setup", stop).build()).setOngoing(true).build()
            startForeground(21, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            running = true
            (application as HubApplication).equipment.monitor()
            startGatt()
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("enabled", true).apply()
            return START_STICKY // Only provisioning restarts; recording state is never resumed here.
        } catch (_: Exception) {
            running = false
            status = "Phone setup unavailable. Check Bluetooth/permissions, then stop and retry."
            stopSelf()
            return START_NOT_STICKY
        }
    }
    override fun onDestroy() {
        running = false
        gatt?.close(); gatt = null
        (application as HubApplication).controller.monitorEquipment(false)
        runCatching { unregisterReceiver(bluetooth) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (!status.startsWith("Phone setup unavailable")) status = "Phone setup stopped"
        super.onDestroy()
    }
    companion object {
        private const val PREFS = "phone-setup"
        private const val STOP = "org.aerovision.hub.STOP_PHONE_SETUP"
        var status = "Phone setup stopped"
            private set
        fun bluetoothPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
            else emptyArray()
        fun permissions(): Array<String> = (bluetoothPermissions().toList() +
            LiveSensorService.requiredBluetoothPermissions().toList() +
            listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) +
            if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.NEARBY_WIFI_DEVICES) else emptyList())
            .distinct().toTypedArray()
        fun start(context: Context) {
            try { context.startForegroundService(Intent(context, PhoneSetupService::class.java)) }
            catch (_: Exception) { status = "Android could not start phone setup. Reopen the app, check permissions and try again." }
        }
        fun stop(context: Context) = context.startService(Intent(context, PhoneSetupService::class.java).setAction(STOP))
        fun resumeIfEnabled(context: Context) {
            if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", false) &&
                bluetoothPermissions().all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED })
                runCatching { start(context) }
        }
    }
}
