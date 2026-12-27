package com.blip.scan

import com.blip.model.DeviceSource
import com.blip.model.DistanceEstimate
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow

/**
 * Log-distance path-loss model: d = 10 ^ ((RSSI at 1 m - RSSI) / (10 n)).
 * Every result here is an estimate. Walls, bodies and antennas easily move it by a factor of two.
 */
object DistanceEstimator {
    private const val MIN_METERS = 0.1f
    private const val MAX_METERS = 200f
    /** Typical indoor shadowing, added to the measured jitter when computing the range. */
    private const val SHADOWING_DB = 5f
    /** Rough loss over the first meter at 2.4 GHz, used with an advertised transmit power. */
    private const val BLE_LOSS_AT_1M_DB = 41f
    private const val BLE_DEFAULT_AT_1M = -59f
    private const val CLASSIC_DEFAULT_AT_1M = -55f
    /** Assumed access point output (EIRP), since Wi-Fi doesn't report it. */
    private const val WIFI_ASSUMED_EIRP_DBM = 17f
    private const val WIFI_DEFAULT_MHZ = 2437

    fun rssiAtOneMeter(source: DeviceSource, txPower: Int?, frequencyMhz: Int?): Float = when (source) {
        DeviceSource.BLE ->
            if (txPower != null && txPower in -40..20) txPower - BLE_LOSS_AT_1M_DB else BLE_DEFAULT_AT_1M
        DeviceSource.CLASSIC -> CLASSIC_DEFAULT_AT_1M
        DeviceSource.WIFI_AP, DeviceSource.WIFI_DIRECT ->
            WIFI_ASSUMED_EIRP_DBM - freeSpaceLossAtOneMeter(frequencyMhz ?: WIFI_DEFAULT_MHZ)
        else -> BLE_DEFAULT_AT_1M
    }

    fun pathLossExponent(source: DeviceSource): Float = when (source) {
        DeviceSource.BLE, DeviceSource.CLASSIC -> 2.5f
        DeviceSource.WIFI_AP, DeviceSource.WIFI_DIRECT -> 3.0f
        else -> 2.7f
    }

    fun estimate(
        source: DeviceSource,
        smoothedRssi: Float,
        txPower: Int?,
        frequencyMhz: Int?,
        jitterDb: Float,
        samples: Int,
    ): DistanceEstimate {
        val reference = rssiAtOneMeter(source, txPower, frequencyMhz)
        val exponent = pathLossExponent(source)
        val spread = jitterDb + SHADOWING_DB
        return DistanceEstimate(
            meters = toMeters(reference, smoothedRssi, exponent),
            lowMeters = toMeters(reference, smoothedRssi + spread, exponent),
            highMeters = toMeters(reference, smoothedRssi - spread, exponent),
            confidence = confidence(source, txPower, jitterDb, samples),
            measured = false,
        )
    }

    private fun toMeters(reference: Float, rssi: Float, exponent: Float): Float =
        10f.pow((reference - rssi) / (10f * exponent)).coerceIn(MIN_METERS, MAX_METERS)

    /** Free-space path loss at 1 m in dB. Higher frequencies lose more. */
    private fun freeSpaceLossAtOneMeter(frequencyMhz: Int): Float =
        20f * log10(frequencyMhz.toFloat()) - 27.55f

    private fun confidence(source: DeviceSource, txPower: Int?, jitterDb: Float, samples: Int): Float {
        val base = when {
            source == DeviceSource.BLE && txPower != null -> 0.7f
            source == DeviceSource.BLE || source == DeviceSource.CLASSIC -> 0.5f
            else -> 0.45f
        }
        val settled = min(1f, samples / 8f).coerceAtLeast(0.3f)
        val steady = 1f / (1f + (jitterDb / 5f).pow(2))
        return (base * settled * steady).coerceIn(0.05f, 0.85f)
    }
}
