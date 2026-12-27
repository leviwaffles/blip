package com.blip.scan

import com.blip.system.HeadingMath
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** One signal reading taken while the phone faced [heading] (degrees from north). */
data class SweepSample(val heading: Float, val rssi: Float)

/**
 * A bearing from a turn-in-a-circle sweep. Your body blocks the signal behind you,
 * so the device is roughly where the signal is strongest. [confidence] never reaches 1.
 */
data class BearingResult(
    val degrees: Float,
    val confidence: Float,
    /** How much stronger the best heading was than the worst, in dB. */
    val contrastDb: Float,
    val samples: Int,
)

object BearingEstimator {
    const val BINS = 24
    private const val BIN_DEGREES = 360f / BINS
    const val MIN_COVERAGE = 0.75f
    const val MIN_SAMPLES = 14
    private const val MAX_CONFIDENCE = 0.85f

    /** Below this, the result is too flat to point anywhere and is not pinned. */
    const val USABLE_CONFIDENCE = 0.2f

    fun bin(heading: Float): Int = (HeadingMath.normalize(heading) / BIN_DEGREES).toInt().coerceIn(0, BINS - 1)

    /** Which of the [BINS] headings have at least one reading. */
    fun covered(samples: List<SweepSample>): BooleanArray {
        val out = BooleanArray(BINS)
        samples.forEach { out[bin(it.heading)] = true }
        return out
    }

    fun coverage(samples: List<SweepSample>): Float = covered(samples).count { it } / BINS.toFloat()

    /** Null when the turn didn't cover enough of the circle or there were too few readings. */
    fun estimate(samples: List<SweepSample>): BearingResult? {
        if (samples.size < MIN_SAMPLES) return null
        val coverage = coverage(samples)
        if (coverage < MIN_COVERAGE) return null

        val sums = FloatArray(BINS)
        val counts = IntArray(BINS)
        samples.forEach {
            val b = bin(it.heading)
            sums[b] += it.rssi
            counts[b]++
        }
        val means = FloatArray(BINS) { if (counts[it] > 0) sums[it] / counts[it] else Float.NaN }
        val filled = fillGaps(means)

        // A gentle circular blur, because single readings are noisy.
        val kernel = floatArrayOf(1f, 2f, 3f, 2f, 1f)
        val smooth = FloatArray(BINS) { i ->
            var total = 0f
            var weight = 0f
            for (k in kernel.indices) {
                val j = (i + k - kernel.size / 2 + BINS) % BINS
                total += filled[j] * kernel[k]
                weight += kernel[k]
            }
            total / weight
        }

        val max = smooth.max()
        val min = smooth.min()
        val contrast = max - min
        val peak = smooth.indices.maxBy { smooth[it] }

        // Weighted circular mean around the peak, using how far each heading rises above the floor.
        var x = 0.0
        var y = 0.0
        for (offset in -3..3) {
            val i = (peak + offset + BINS) % BINS
            val w = (smooth[i] - min).toDouble().coerceAtLeast(0.0)
            val angle = Math.toRadians(((i + 0.5f) * BIN_DEGREES).toDouble())
            x += w * sin(angle)
            y += w * cos(angle)
        }
        val degrees = if (x == 0.0 && y == 0.0) {
            (peak + 0.5f) * BIN_DEGREES
        } else {
            HeadingMath.normalize(Math.toDegrees(atan2(x, y)).toFloat())
        }

        // Confidence rises with contrast, falls when the strong part is broad, and scales with coverage.
        val strength = ((contrast - 2f) / 8f).coerceIn(0f, 1f)
        val broad = smooth.count { it >= max - 3f } / BINS.toFloat()
        val sharpness = (1f - (broad - 1f / BINS) * 1.6f).coerceIn(0f, 1f)
        val support = ((samples.size - MIN_SAMPLES) / 30f + 0.5f).coerceIn(0.5f, 1f)
        val confidence = (strength * sharpness * coverage * support).coerceIn(0f, MAX_CONFIDENCE)
        return BearingResult(degrees, confidence, contrast, samples.size)
    }

    /** Fills empty headings by interpolating between the nearest filled ones on each side. */
    private fun fillGaps(values: FloatArray): FloatArray {
        val out = values.copyOf()
        for (i in values.indices) {
            if (!values[i].isNaN()) continue
            var back = 1
            while (values[(i - back + BINS) % BINS].isNaN()) back++
            var ahead = 1
            while (values[(i + ahead) % BINS].isNaN()) ahead++
            val a = values[(i - back + BINS) % BINS]
            val b = values[(i + ahead) % BINS]
            out[i] = a + (b - a) * back / (back + ahead).toFloat()
        }
        return out
    }
}

/** Follows a full turn: how far the user has turned and which headings have readings. */
class SweepTracker {
    private val samples = ArrayList<SweepSample>()
    private var lastHeading: Float? = null
    private var turned = 0f

    val all: List<SweepSample> get() = samples
    val turnedDegrees: Float get() = kotlin.math.abs(turned)

    /** Feeds the compass as it moves, so turning counts even between readings. */
    fun onHeading(heading: Float) {
        lastHeading?.let { turned += HeadingMath.delta(it, heading) }
        lastHeading = heading
    }

    fun onReading(heading: Float, rssi: Float) {
        samples += SweepSample(heading, rssi)
    }

    fun coverage(): Float = BearingEstimator.coverage(samples)

    fun covered(): BooleanArray = BearingEstimator.covered(samples)

    /** Done after a full turn with readings at most headings. */
    fun isComplete(): Boolean = turnedDegrees >= 350f && coverage() >= 0.9f
}
