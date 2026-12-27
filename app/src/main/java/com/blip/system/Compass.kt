package com.blip.system

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.view.Surface
import android.view.WindowManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.atan2
import kotlin.math.exp

/**
 * The way the phone is facing, in degrees clockwise from true north.
 * It runs only while something holds it, so the sensor is off the rest of the time.
 */
class Compass(context: Context) : SensorEventListener {
    private val app = context.applicationContext
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = sensors?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        ?: sensors?.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
    private val matrix = FloatArray(9)
    private var holders = 0
    private var declination = 0f
    private var lastEventNs = 0L
    private var smoothed: Float? = null

    val isAvailable: Boolean get() = sensor != null

    /** Read every frame by the radar, so it is a plain field rather than state. */
    @Volatile var heading: Float? = null
        private set

    /**
     * How far the screen faces up, in degrees: 90 lying flat, 0 held upright.
     * The 3D radar uses it to tilt the scene like a window.
     */
    @Volatile var tilt: Float? = null
        private set

    private val accuracyState = MutableStateFlow(SensorManager.SENSOR_STATUS_ACCURACY_HIGH)

    /** Low when the magnetometer needs calibrating. */
    val accuracy: StateFlow<Int> = accuracyState

    @Synchronized
    fun acquire() {
        if (sensor == null) return
        holders++
        if (holders == 1) {
            declination = currentDeclination()
            smoothed = null
            sensors?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    @Synchronized
    fun release() {
        if (holders == 0) return
        holders--
        if (holders == 0) {
            sensors?.unregisterListener(this)
            heading = null
            tilt = null
            smoothed = null
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        val rawTilt = Math.toDegrees(kotlin.math.asin(matrix[8].coerceIn(-1f, 1f).toDouble())).toFloat()
        tilt = tilt?.let { it + (rawTilt - it) * 0.25f } ?: rawTilt
        val raw = HeadingMath.facing(matrix, screenRotation()) ?: return
        val trueHeading = HeadingMath.normalize(raw + declination)
        val dt = if (lastEventNs == 0L) 0f else ((event.timestamp - lastEventNs) / 1e9f).coerceIn(0f, 0.2f)
        lastEventNs = event.timestamp
        val next = HeadingMath.ease(smoothed, trueHeading, 1f - exp(-dt / SMOOTH_SECONDS))
        smoothed = next
        heading = next
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        accuracyState.value = accuracy
    }

    @Suppress("DEPRECATION")
    private fun screenRotation(): Int =
        runCatching { app.getSystemService(WindowManager::class.java).defaultDisplay.rotation }
            .getOrDefault(Surface.ROTATION_0)

    /** Magnetic north differs from true north by up to tens of degrees, depending on where you are. */
    @SuppressLint("MissingPermission")
    private fun currentDeclination(): Float = runCatching {
        val manager = app.getSystemService(LocationManager::class.java)
        val location = manager.getProviders(true)
            .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
            ?: return@runCatching 0f
        GeomagneticField(
            location.latitude.toFloat(),
            location.longitude.toFloat(),
            location.altitude.toFloat(),
            System.currentTimeMillis(),
        ).declination
    }.getOrDefault(0f)

    private companion object {
        const val SMOOTH_SECONDS = 0.08f
    }
}

object HeadingMath {
    /**
     * The compass direction the phone faces. [m] is the 3x3 rotation matrix from device to world
     * (world x = east, y = north, z = up). Held upright, that is where the back of the phone points;
     * held flat, where the top of the screen points. Adding both covers every tilt in between,
     * because their flat projections point the same way. Null when the phone faces straight up or down.
     */
    fun facing(m: FloatArray, rotation: Int = Surface.ROTATION_0): Float? {
        // The device axis that points to the top of the screen, which changes with display rotation.
        val (ux, uy) = when (rotation) {
            Surface.ROTATION_90 -> m[0] to m[3]
            Surface.ROTATION_180 -> -m[1] to -m[4]
            Surface.ROTATION_270 -> -m[0] to -m[3]
            else -> m[1] to m[4]
        }
        val east = ux - m[2]
        val north = uy - m[5]
        if (east * east + north * north < 1e-4f) return null
        return normalize(Math.toDegrees(atan2(east, north).toDouble()).toFloat())
    }

    fun normalize(degrees: Float): Float = ((degrees % 360f) + 360f) % 360f

    /** The signed shortest turn from [from] to [to], from -180 to 180. */
    fun delta(from: Float, to: Float): Float {
        val d = normalize(to - from)
        return if (d > 180f) d - 360f else d
    }

    /** Eases toward a new heading the short way round, so 359 to 1 doesn't spin backwards. */
    fun ease(current: Float?, target: Float, amount: Float): Float =
        if (current == null) target else normalize(current + delta(current, target) * amount.coerceIn(0f, 1f))

    /** An eight-point compass name for a bearing. */
    fun cardinal(degrees: Float): String =
        listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[((normalize(degrees) + 22.5f) / 45f).toInt() % 8]
}
