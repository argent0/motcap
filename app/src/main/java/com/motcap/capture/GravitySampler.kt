package com.motcap.capture

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Reads gravity for the live level guide and records it during captures.
 *
 * Uses TYPE_GRAVITY when present, else the accelerometer through a low-pass filter.
 * Sensor timestamps share the [android.os.SystemClock.elapsedRealtimeNanos] time base, so
 * samples line up with the recording start taken from that clock.
 */
class GravitySampler(context: Context) : SensorEventListener {
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gravitySensor = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val sensor = gravitySensor ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    /** Value written to the sidecar's `gravity.sensor`. */
    val sensorName: String = when {
        gravitySensor != null -> "gravity"
        sensor != null -> "accelerometer"
        else -> "none"
    }

    private val _orientation = MutableStateFlow<FrameOrientation?>(null)
    /** Live frame orientation, updated about 15 times a second. */
    val orientation: StateFlow<FrameOrientation?> = _orientation.asStateFlow()

    private val lock = Any()
    private var filtered: FloatArray? = null
    private var latest: GravityReading? = null
    private var lastUiNanos = 0L
    private var lastStoredNanos = 0L
    private var recordStartNanos: Long? = null
    private val recorded = ArrayList<GravitySample>()

    fun start() {
        sensor?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() {
        sensors.unregisterListener(this)
    }

    /** Begin keeping samples, timed from [startNanos] (elapsedRealtimeNanos). */
    fun beginRecording(startNanos: Long) = synchronized(lock) {
        recorded.clear()
        recordStartNanos = startNanos
        lastStoredNanos = 0L
        latest?.let { recorded += GravitySample(0.0, it.x, it.y, it.z) }
    }

    /** Stop keeping samples and return them. */
    fun endRecording(): List<GravitySample> = synchronized(lock) {
        recordStartNanos = null
        ArrayList(recorded)
    }

    /** The current reading as a single sample at t = 0 (for photos). */
    fun snapshot(): List<GravitySample> = synchronized(lock) {
        latest?.let { listOf(GravitySample(0.0, it.x, it.y, it.z)) } ?: emptyList()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val v = event.values
        val reading = if (gravitySensor != null) {
            GravityReading(v[0], v[1], v[2])
        } else {
            val f = filtered ?: v.copyOf(3).also { filtered = it }
            for (i in 0..2) f[i] += LOW_PASS_ALPHA * (v[i] - f[i])
            GravityReading(f[0], f[1], f[2])
        }
        if (reading.norm < 1e-3) return
        synchronized(lock) {
            latest = reading
            val start = recordStartNanos
            if (start != null && event.timestamp - lastStoredNanos >= STORE_PERIOD_NANOS) {
                lastStoredNanos = event.timestamp
                recorded += GravitySample((event.timestamp - start) / 1e9, reading.x, reading.y, reading.z)
            }
        }
        if (event.timestamp - lastUiNanos >= UI_PERIOD_NANOS) {
            lastUiNanos = event.timestamp
            _orientation.value = Gravity.orientation(reading)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        const val LOW_PASS_ALPHA = 0.1f
        const val STORE_PERIOD_NANOS = 100_000_000L // 10 Hz in the sidecar
        const val UI_PERIOD_NANOS = 66_000_000L
    }
}
