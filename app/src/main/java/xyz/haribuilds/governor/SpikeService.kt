package xyz.haribuilds.governor

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.util.Locale

/**
 * Day 0 foreground service: proves the app survives with the screen off while
 * logging the barometer, the strap link and a 10 s heartbeat (battery, thermal,
 * doze state). Gaps in heartbeat.csv are the screen-off survival test.
 *
 * Drive it from the app or headless:
 *   adb shell am start-foreground-service -n xyz.haribuilds.governor/.SpikeService -a xyz.haribuilds.governor.START [--es mac AA:BB:CC:DD:EE:FF]
 *   adb shell am start-foreground-service -n xyz.haribuilds.governor/.SpikeService -a xyz.haribuilds.governor.STOP
 */
class SpikeService : Service() {
    private var log: RunLog? = null
    private var baro: BaroLogger? = null
    private var strap: StrapLink? = null
    private var gps: GpsLogger? = null
    private var wake: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())
    private var beats = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must call startForeground promptly on every start, including the STOP path.
        // The location type is only allowed once the location permission is granted.
        val hasLocation = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
            (if (hasLocation) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        startForeground(NOTE_ID, notification("Starting"), types)
        when (intent?.action) {
            ACTION_STOP -> { shutdown(); stopSelf(); return START_NOT_STICKY }
            else -> if (log == null) {
                // --es speed 3.0 pins the strap's speed input (m/s) instead of GPS, e.g. for a treadmill.
                val fixedSpeed = intent?.getStringExtra("speed")?.toDoubleOrNull()
                begin(intent?.getStringExtra("mac"), restarted = intent == null, hasLocation, fixedSpeed)
            }
        }
        // Sticky: if the process is killed the system restarts the service (with a null intent).
        return START_STICKY
    }

    private fun begin(mac: String?, restarted: Boolean, hasLocation: Boolean, fixedSpeed: Double?) {
        val l = RunLog(this).also { log = it }
        // restarted=true means the system killed and revived the process: a survival failure worth seeing.
        l.event("svc", "session ${l.dir.name} start (restarted by system=$restarted)")
        Status.running = true

        wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "governor:spike").apply { acquire(4 * 60 * 60 * 1000L) }

        baro = BaroLogger(getSystemService(SENSOR_SERVICE) as SensorManager, l).also { it.start() }
        val s = StrapLink(this, l, mac).also { strap = it; it.start() }
        if (fixedSpeed != null) {
            s.setSpeed(fixedSpeed); l.event("svc", "strap speed input fixed at $fixedSpeed m/s")
        } else if (hasLocation) {
            gps = GpsLogger(getSystemService(LOCATION_SERVICE) as LocationManager, l) { s.setSpeed(it) }.also { it.start() }
        } else {
            l.event("svc", "no location permission: strap speed input stays 0")
        }
        main.post(heartbeat)
    }

    private val heartbeat = object : Runnable {
        override fun run() {
            val l = log ?: return
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val ua = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            l.row(
                "heartbeat", "battery_pct,current_ua,thermal,interactive,device_idle,bpm,baro_hpa,strap,handshake,balance_left,gps_age_ms,dfa_a1",
                pct, ua, pm.currentThermalStatus, pm.isInteractive, pm.isDeviceIdleMode,
                strap?.lastBpm, baro?.lastHpa, strap?.state, strap?.handshake, strap?.lastBalance,
                gps?.ageMs(SystemClock.elapsedRealtimeNanos()),
                strap?.lastDfa?.takeIf { it.reliable }?.alpha1?.let { "%.2f".format(Locale.US, it) },
            )
            l.flush()
            if (++beats % 3 == 0) {
                val bal = strap?.lastBalance?.let { "L %.1f%%".format(Locale.US, it) } ?: "no RD"
                val a1 = strap?.lastDfa?.takeIf { it.reliable }?.alpha1?.let { "α1 %.2f".format(Locale.US, it) } ?: "α1 -"
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(
                    NOTE_ID, notification("HR ${strap?.lastBpm ?: "-"} · $a1 · $bal ·${"%.1f".format(Locale.US, baro?.lastHpa ?: Float.NaN)} hPa · ${strap?.state}"),
                )
            }
            main.postDelayed(this, 10_000)
        }
    }

    private fun shutdown() {
        main.removeCallbacks(heartbeat)
        strap?.stop(); baro?.stop(); gps?.stop()
        log?.event("svc", "stop")
        log?.close()
        wake?.takeIf { it.isHeld }?.release()
        log = null; strap = null; baro = null; gps = null
        Status.running = false
    }

    override fun onDestroy() { shutdown(); super.onDestroy() }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Run session", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Governor Day 0")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_START = "xyz.haribuilds.governor.START"
        const val ACTION_STOP = "xyz.haribuilds.governor.STOP"
        private const val CHANNEL = "session"
        private const val NOTE_ID = 1
    }
}
