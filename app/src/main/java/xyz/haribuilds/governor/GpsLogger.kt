package xyz.haribuilds.governor

import android.annotation.SuppressLint
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import java.util.Locale

/**
 * 1 Hz GPS fixes for ground speed. Feeds the strap's type 23 input; fusion with
 * the barometer for gradient comes later (build day 3).
 */
@SuppressLint("MissingPermission") // granted before the service starts
class GpsLogger(private val lm: LocationManager, private val log: RunLog, private val onSpeed: (Double) -> Unit) : LocationListener {
    @Volatile private var lastFixElapsedNs = 0L

    fun start() {
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) { log.event("gps", "GPS provider off"); return }
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
        log.event("gps", "requested 1 Hz GPS")
    }

    fun stop() = lm.removeUpdates(this)

    fun ageMs(nowNs: Long): Long? = if (lastFixElapsedNs == 0L) null else (nowNs - lastFixElapsedNs) / 1_000_000

    override fun onLocationChanged(l: Location) {
        lastFixElapsedNs = l.elapsedRealtimeNanos
        if (l.hasSpeed()) onSpeed(l.speed.toDouble())
        log.row(
            "gps", "fix_ns,lat,lon,acc_m,alt_m,speed_mps,speed_acc,bearing",
            l.elapsedRealtimeNanos, "%.6f".format(Locale.US, l.latitude), "%.6f".format(Locale.US, l.longitude),
            l.accuracy, if (l.hasAltitude()) l.altitude else null, if (l.hasSpeed()) l.speed else null,
            if (l.hasSpeedAccuracy()) l.speedAccuracyMetersPerSecond else null, if (l.hasBearing()) l.bearing else null,
        )
    }
}
