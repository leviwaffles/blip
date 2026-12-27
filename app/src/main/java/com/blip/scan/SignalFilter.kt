package com.blip.scan

import kotlin.math.sqrt

/**
 * A one-dimensional Kalman filter for RSSI. Uncertainty grows with time between readings, so a
 * device that comes back after a gap catches up quickly, while steady readings smooth heavily.
 */
class SignalFilter(
    private val processNoisePerSecond: Float = 1.2f,
    private val measurementNoise: Float = 16f,
) {
    private var estimateValue = 0f
    private var variance = 0f
    private var lastTimeMs = 0L
    private val recent = FloatArray(WINDOW)
    private var recentCount = 0
    private var recentIndex = 0

    var samples = 0
        private set

    val estimate: Float? get() = if (samples == 0) null else estimateValue

    /** Standard deviation of the recent raw readings, in dB. */
    val jitterDb: Float
        get() {
            if (recentCount < 2) return 0f
            var sum = 0f
            for (i in 0 until recentCount) sum += recent[i]
            val mean = sum / recentCount
            var squares = 0f
            for (i in 0 until recentCount) {
                val delta = recent[i] - mean
                squares += delta * delta
            }
            return sqrt(squares / (recentCount - 1))
        }

    fun update(rssi: Int, timeMs: Long): Float {
        val value = rssi.toFloat()
        if (samples == 0 || timeMs - lastTimeMs > RESET_GAP_MS) {
            estimateValue = value
            variance = measurementNoise
            recentCount = 0
            recentIndex = 0
        } else {
            val seconds = ((timeMs - lastTimeMs).coerceAtLeast(0L)) / 1000f
            val predicted = variance + processNoisePerSecond * seconds.coerceAtLeast(MIN_STEP_SECONDS)
            val gain = predicted / (predicted + measurementNoise)
            estimateValue += gain * (value - estimateValue)
            variance = (1f - gain) * predicted
        }
        recent[recentIndex] = value
        recentIndex = (recentIndex + 1) % WINDOW
        if (recentCount < WINDOW) recentCount++
        lastTimeMs = timeMs
        samples++
        return estimateValue
    }

    private companion object {
        const val WINDOW = 16
        const val RESET_GAP_MS = 60_000L
        const val MIN_STEP_SECONDS = 0.05f
    }
}
