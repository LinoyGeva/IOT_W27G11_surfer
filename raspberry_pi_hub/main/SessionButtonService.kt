package org.aerovision.hub

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*
import android.util.Log

/** Foreground lifetime and CPU wake lease for the wired controller, independent of glasses/UI. */
class SessionButtonService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val controls get() = (application as HubApplication).physicalControls
    private val pixels get() = (application as HubApplication).statusPixels
    private var wake: PowerManager.WakeLock? = null
    private val renew = object : Runnable {
        override fun run() {
            wake?.acquire(600_000L)
            handler.postDelayed(this, 540_000L)
        }
    }
    override fun onBind(intent: Intent): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!BuildConfig.PHYSICAL_BUTTON_ENABLED && !BuildConfig.PHYSICAL_PIXELS_ENABLED) { stopSelf(); return START_NOT_STICKY }
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("session-button", "Controller session button", NotificationManager.IMPORTANCE_LOW))
            startForeground(22, notification(if (controls.attached) controls.availability else "Starting controller button"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            controls.onAvailability = { updateAvailability() }
            pixels.onAvailability = { updateAvailability() }
            if (BuildConfig.PHYSICAL_PIXELS_ENABLED && !pixels.attached) pixels.start()
            if (BuildConfig.PHYSICAL_BUTTON_ENABLED && !controls.attached) controls.attach(SysfsSessionButton(), indicators = false)
            if (wake == null) {
                wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                    "AeroVision:SessionButton").apply { setReferenceCounted(false) }
                renew.run()
            }
        } catch (error: Exception) {
            Log.e("AeroVisionButton", "Button service unavailable. Check GPIO provisioning and foreground/wake permissions.", error)
            stopSelf(); return START_NOT_STICKY
        }
        return START_STICKY // Reopens input, never resumes a recording or treats a held input as a press.
    }
    private fun updateAvailability() {
        val message = listOfNotNull(
            controls.availability.takeIf { BuildConfig.PHYSICAL_BUTTON_ENABLED },
            pixels.availability.takeIf { BuildConfig.PHYSICAL_PIXELS_ENABLED },
        ).joinToString(" · ")
        startForeground(22, notification(message), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (!controls.attached && !pixels.attached) releaseWake()
    }
    private fun notification(message: String): Notification {
        val open = PendingIntent.getActivity(this, 22, Intent(this, SessionActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "session-button").setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("AeroVision · controller hardware").setContentText(message)
            .setContentIntent(open).setOngoing(true).build()
    }
    override fun onDestroy() {
        controls.onAvailability = null
        pixels.onAvailability = null
        controls.detach()
        pixels.stop()
        releaseWake()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    private fun releaseWake() {
        handler.removeCallbacksAndMessages(null)
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }
    companion object {
        fun startIfEnabled(context: Context) {
            if (!BuildConfig.PHYSICAL_BUTTON_ENABLED && !BuildConfig.PHYSICAL_PIXELS_ENABLED) return
            try { context.startForegroundService(Intent(context, SessionButtonService::class.java)) }
            catch (error: Exception) { Log.e("AeroVisionButton", "Open AeroVision to start the controller button service.", error) }
        }
    }
}
