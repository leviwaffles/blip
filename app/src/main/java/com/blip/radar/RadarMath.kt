package com.blip.radar

import com.blip.model.Device
import com.blip.model.DeviceSource
import kotlin.math.ln
import kotlin.math.max

enum class RingScale(val label: String) { LOG("Log"), LINEAR("Linear") }

/** A label's size and anchor, in pixels. */
data class LabelRequest(val id: String, val x: Float, val y: Float, val width: Float, val height: Float)

data class LabelSpot(val x: Float, val y: Float, val side: Int)

/** A blip's footprint, which labels try to stay off. */
data class LabelObstacle(val id: String, val left: Float, val top: Float, val right: Float, val bottom: Float)

/** Radar geometry. Radii are fractions of the radar's outer edge. */
object RadarMath {
    const val CENTER_GAP = 0.07f
    /** Everything inside the current range is drawn between the center gap and this radius. */
    const val RANGE_EDGE = 0.78f
    const val BEYOND_LOW = 0.80f
    const val BEYOND_HIGH = 0.87f
    const val NETWORK_LOW = 0.90f
    const val NETWORK_HIGH = 0.98f
    const val MIN_RANGE = 1f
    const val MAX_RANGE = 300f

    private val RING_CHOICES = floatArrayOf(0.3f, 1f, 3f, 10f, 30f, 100f, 200f)
    // Auto-fit stops at 30 m. Anything farther sits in the "30 m+" band, and pinching can go wider.
    private val AUTO_RANGES = floatArrayOf(3f, 10f, 30f)
    private const val TWO_PI = (2.0 * Math.PI).toFloat()
    private const val PI_F = Math.PI.toFloat()

    private fun hash(id: String): Int {
        var value = -2128831035
        for (char in id) {
            value = value xor char.code
            value *= 16777619
        }
        return value
    }

    /** 0 to 1, always the same for the same ID. */
    fun stableUnit(id: String, salt: Int = 0): Float {
        var mixed = hash(id) xor (salt * -1640531527)
        mixed = mixed xor (mixed ushr 15)
        mixed *= -2048144789
        mixed = mixed xor (mixed ushr 13)
        return (mixed.toLong() and 0xFFFFFFFFL).toFloat() / 4294967296f
    }

    /** A display angle seeded from the ID. It is not a real direction. */
    fun stableAngle(id: String): Float = stableUnit(id) * TWO_PI

    /** Moves from angle [from] toward [to] (radians) the short way round, by [amount] from 0 to 1. */
    fun blendAngle(from: Float, to: Float, amount: Float): Float {
        if (amount >= 0.999f) return to
        if (amount <= 0.001f) return from
        var delta = (to - from) % TWO_PI
        if (delta > PI_F) delta -= TWO_PI
        if (delta < -PI_F) delta += TWO_PI
        return from + delta * amount
    }

    fun fraction(meters: Float, range: Float, scale: RingScale): Float {
        val amount = when (scale) {
            RingScale.LOG -> ln(1f + meters.coerceAtLeast(0f)) / ln(1f + range)
            RingScale.LINEAR -> meters / range
        }
        return CENTER_GAP + (RANGE_EDGE - CENTER_GAP) * amount.coerceIn(0f, 1f)
    }

    fun targetFraction(device: Device, range: Float, scale: RingScale): Float {
        when (device.source) {
            DeviceSource.NFC -> return CENTER_GAP
            // Satellites are edge markers at their real azimuth.
            DeviceSource.GNSS -> return NETWORK_HIGH
            // IP-only and far-away sources have no meaningful radio distance on this scale.
            DeviceSource.LAN, DeviceSource.CELL ->
                return NETWORK_LOW + (NETWORK_HIGH - NETWORK_LOW) * stableUnit(device.id, 1)
            else -> Unit
        }
        // No distance is not the same as far away, so these share the outer band too.
        val meters = device.distance?.meters
            ?: return NETWORK_LOW + (NETWORK_HIGH - NETWORK_LOW) * stableUnit(device.id, 1)
        if (meters > range) {
            return BEYOND_LOW + (BEYOND_HIGH - BEYOND_LOW) * stableUnit(device.id, 2)
        }
        return fraction(meters, range, scale)
    }

    fun rings(range: Float): List<Float> = RING_CHOICES.filter { it <= range * 1.001f }.takeLast(4)

    /** The smallest standard range holding most devices. Shrinks only when clearly too large. */
    fun autoRange(distances: List<Float>, current: Float): Float {
        if (distances.isEmpty()) return current
        val sorted = distances.sorted()
        val p90 = sorted[((sorted.size - 1) * 0.9f).toInt()]
        val wanted = AUTO_RANGES.firstOrNull { it >= p90 * 1.1f } ?: AUTO_RANGES.last()
        return when {
            wanted >= current -> wanted
            p90 < wanted * 0.75f || p90 < current * 0.3f -> wanted
            else -> current
        }
    }

    /**
     * Places labels greedily, most important first. Each tries its previous side, then the others.
     * A side clear of other blips wins. Failing that, a label may cover a blip but never another
     * label, and it is left out if no side fits inside the bounds.
     */
    fun placeLabels(
        requests: List<LabelRequest>,
        boundsWidth: Float,
        boundsHeight: Float,
        gap: Float,
        previousSide: Map<String, Int>,
        obstacles: List<LabelObstacle> = emptyList(),
    ): Map<String, LabelSpot> {
        val placed = ArrayList<FloatArray>(requests.size)
        val result = LinkedHashMap<String, LabelSpot>()
        for (request in requests) {
            val first = previousSide[request.id] ?: 0
            var fallback: Pair<FloatArray, Int>? = null
            var chosen: Pair<FloatArray, Int>? = null
            for (step in 0 until 4) {
                val side = (first + step) % 4
                val x = when (side) {
                    0 -> request.x + gap
                    1 -> request.x - gap - request.width
                    else -> request.x - request.width / 2f
                }
                val y = when (side) {
                    2 -> request.y - gap - request.height
                    3 -> request.y + gap
                    else -> request.y - request.height / 2f
                }
                val box = floatArrayOf(x, y, x + request.width, y + request.height)
                val inside = box[0] >= 0f && box[1] >= 0f && box[2] <= boundsWidth && box[3] <= boundsHeight
                if (!inside || placed.any { overlaps(it, box) }) continue
                val coversBlip = obstacles.any { obstacle ->
                    obstacle.id != request.id &&
                        overlaps(floatArrayOf(obstacle.left, obstacle.top, obstacle.right, obstacle.bottom), box)
                }
                if (!coversBlip) {
                    chosen = box to side
                    break
                }
                if (fallback == null) fallback = box to side
            }
            val (box, side) = chosen ?: fallback ?: continue
            placed += box
            result[request.id] = LabelSpot(box[0], box[1], side)
        }
        return result
    }

    private fun overlaps(a: FloatArray, b: FloatArray): Boolean =
        max(a[0], b[0]) < minOf(a[2], b[2]) && max(a[1], b[1]) < minOf(a[3], b[3])
}
