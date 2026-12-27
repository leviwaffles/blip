package com.blip.radar

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.blip.model.Device
import com.blip.model.DeviceSource
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/** Animated radar state. It is advanced once per frame and never triggers recomposition itself. */
@Stable
class RadarScene {
    class Entry(val id: String, var device: Device, startFraction: Float, val bornNs: Long) {
        var fraction = startFraction
        var goneNs = 0L
        var angle = 0f
        var x = 0f
        var y = 0f
        var alpha = 0f
        var scale = 0f
        /** 0 on the display angle, 1 on the real bearing. Eased, so pinning a bearing glides. */
        var lastBearing: Float? = device.direction?.degrees
        var directionBlend = if (device.direction != null) 1f else 0f
        val hasRealDirection: Boolean get() = device.direction != null
    }

    val entries = LinkedHashMap<String, Entry>()
    var labels: Map<String, LabelSpot> = emptyMap()
    var lastLabelNs = 0L

    /** The range the rings are easing toward, in meters. */
    var targetRange by mutableFloatStateOf(30f)
        private set
    var isAuto by mutableStateOf(true)
        private set

    var displayRange = 30f
        private set
    var scale = RingScale.LOG

    private var lastFrameNs = 0L
    private var firstSyncNs = 0L
    private var autoRange = 30f
    private val removals = ArrayList<String>()

    /** Updates the scene from a new device list. Returns how many devices are brand new. */
    fun sync(devices: List<Device>): Int {
        // Frame time and nanoTime share a clock, so a sync before the first frame still fades in.
        val now = if (lastFrameNs != 0L) lastFrameNs else System.nanoTime()
        if (firstSyncNs == 0L) firstSyncNs = now
        var added = 0
        val present = HashSet<String>(devices.size * 2)
        for (device in devices) {
            present += device.id
            val entry = entries[device.id]
            if (entry == null) {
                entries[device.id] = Entry(
                    id = device.id,
                    device = device,
                    startFraction = RadarMath.targetFraction(device, displayRange, scale),
                    bornNs = now,
                )
                added++
            } else {
                entry.device = device
                entry.goneNs = 0L
            }
        }
        for (entry in entries.values) {
            if (entry.id !in present && entry.goneNs == 0L) entry.goneNs = now
        }
        // Cell distances are kilometers away and sit in their own band, so they don't set the scale.
        autoRange = RadarMath.autoRange(
            devices.filter { it.source in NEARBY_SOURCES }.mapNotNull { it.distance?.meters },
            autoRange,
        )
        if (isAuto) targetRange = autoRange
        return added
    }

    /** Devices found in the first moments are the initial scan, not news worth a haptic. */
    fun isPastInitialScan(): Boolean = System.nanoTime() - firstSyncNs > INITIAL_SCAN_NS

    fun pinch(zoom: Float) {
        if (zoom <= 0f) return
        isAuto = false
        targetRange = (targetRange / zoom).coerceIn(RadarMath.MIN_RANGE, RadarMath.MAX_RANGE)
    }

    fun resetZoom() {
        isAuto = true
        targetRange = autoRange
    }

    /**
     * [rotationDegrees] is subtracted from real bearings: the heading when the radar follows the
     * compass, 0 when north is up. Display angles never rotate, because they aren't real directions.
     */
    fun advance(nowNs: Long, centerX: Float, centerY: Float, radius: Float, rotationDegrees: Float = 0f) {
        // Time must never run backward here: a negative step would turn the easing into NaN.
        val dt = if (lastFrameNs == 0L) 0f else ((nowNs - lastFrameNs) / 1e9f).coerceIn(0f, 0.1f)
        lastFrameNs = maxOf(lastFrameNs, nowNs)

        // Ease in log space so zooming feels even at every scale.
        val rangeEase = 1f - exp(-dt / RANGE_TAU)
        displayRange = exp(ln(displayRange) + (ln(targetRange) - ln(displayRange)) * rangeEase)

        val glide = 1f - exp(-dt / GLIDE_TAU)
        removals.clear()
        for (entry in entries.values) {
            val target = RadarMath.targetFraction(entry.device, displayRange, scale)
            entry.fraction += (target - entry.fraction) * glide
            val direction = entry.device.direction
            val stable = RadarMath.stableAngle(entry.id)
            val targetBlend = if (direction != null) 1f else 0f
            entry.directionBlend += (targetBlend - entry.directionBlend) * glide
            if (direction != null) entry.lastBearing = direction.degrees
            val bearing = entry.lastBearing
            entry.angle = if (bearing == null) {
                stable
            } else {
                val real = Math.toRadians((bearing - rotationDegrees).toDouble()).toFloat()
                RadarMath.blendAngle(stable, real, entry.directionBlend)
            }
            val r = entry.fraction * radius
            entry.x = centerX + r * sin(entry.angle)
            entry.y = centerY - r * cos(entry.angle)

            val age = (nowNs - entry.bornNs) / 1e9f
            val appear = (age / APPEAR_SECONDS).coerceIn(0f, 1f)
            // A small overshoot as a new blip settles.
            val eased = 1f - (1f - appear) * (1f - appear)
            entry.scale = eased + 0.25f * sin(appear * Math.PI.toFloat()) * (1f - appear)
            entry.alpha = eased
            if (entry.goneNs != 0L) {
                val fade = 1f - ((nowNs - entry.goneNs) / 1e9f / FADE_OUT_SECONDS)
                if (fade <= 0f) removals += entry.id else entry.alpha *= fade
            }
        }
        removals.forEach(entries::remove)
    }

    /** The blip under a tap, or null. */
    fun hit(x: Float, y: Float, reach: Float): String? {
        var best: String? = null
        var bestDistance = reach * reach
        for (entry in entries.values) {
            if (entry.goneNs != 0L) continue
            val dx = entry.x - x
            val dy = entry.y - y
            val squared = dx * dx + dy * dy
            if (squared <= bestDistance) {
                bestDistance = squared
                best = entry.id
            }
        }
        return best
    }

    private companion object {
        const val RANGE_TAU = 0.28f
        const val GLIDE_TAU = 0.55f
        const val APPEAR_SECONDS = 0.5f
        const val FADE_OUT_SECONDS = 3.5f
        const val INITIAL_SCAN_NS = 4_000_000_000L
        val NEARBY_SOURCES = setOf(DeviceSource.BLE, DeviceSource.CLASSIC, DeviceSource.WIFI_AP, DeviceSource.WIFI_DIRECT)
    }
}
