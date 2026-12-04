package xyz.haribuilds.governor

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import java.util.Locale

/**
 * Logs raw pressure from the ICP20100 at ~1 Hz, plus altitude relative to the
 * standard atmosphere. Absolute altitude is meaningless (weather drift); the
 * spike only needs to show that a bridge or dike ramp is visible in the trace.
 */
class BaroLogger(private val sensors: SensorManager, private val log: RunLog) : SensorEventListener {
    private val sensor: Sensor? = sensors.getDefaultSensor(Sensor.TYPE_PRESSURE)
    private var lastLogNs = 0L
    @Volatile var lastHpa: Float = Float.NaN
        private set

    fun start(): Boolean {
        val s = sensor ?: run { log.event("baro", "no pressure sensor"); return false }
        log.event("baro", "using ${s.name} (${s.vendor}), max rate ${s.minDelay} us")
        // 200 ms requested; hardware batches up to 5 s so the SoC can sleep with the screen off.
        return sensors.registerListener(this, s, 200_000, 5_000_000)
    }

    fun stop() = sensors.unregisterListener(this)

    override fun onSensorChanged(e: SensorEvent) {
        val hpa = e.values[0]
        lastHpa = hpa
        // Downsample to ~1 Hz on the sensor's own timestamp (same clock as elapsedRealtimeNanos).
        if (e.timestamp - lastLogNs < 900_000_000L) return
        lastLogNs = e.timestamp
        val alt = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, hpa)
        // Locale.US: the phone's locale may use a decimal comma, which would break the CSV.
        log.row("baro", "sensor_ns,hpa,alt_std_m,accuracy", e.timestamp, hpa, "%.2f".format(Locale.US, alt), e.accuracy)
    }

    override fun onAccuracyChanged(s: Sensor, accuracy: Int) {
        log.event("baro", "accuracy $accuracy")
    }
}
