package com.blip.scan

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Where you were and how strong one AP was there. */
data class ApSample(val lat: Double, val lon: Double, val accuracyMeters: Float, val rssi: Int)

/** An estimated AP location. The AP is probably within [accuracyMeters] of it. */
data class ApEstimate(val lat: Double, val lon: Double, val accuracyMeters: Float, val samples: Int)

object ApPositioning {
    const val MIN_SAMPLES = 3

    /** Readings must come from places at least this far apart, or there's nothing to triangulate. */
    const val MIN_SPREAD_METERS = 8.0

    private const val EARTH_METERS_PER_DEGREE = 111_320.0

    /**
     * A weighted centroid: each place you stood counts more the stronger the AP was there.
     * Null until there are enough readings from enough different places.
     */
    fun estimate(samples: List<ApSample>): ApEstimate? {
        if (samples.size < MIN_SAMPLES) return null
        val origin = samples.first()
        val points = samples.map { toLocal(origin.lat, origin.lon, it.lat, it.lon) }
        var extent = 0.0
        for (i in points.indices) for (j in i + 1 until points.size) {
            extent = maxOf(extent, hypot(points[i].first - points[j].first, points[i].second - points[j].second))
        }
        if (extent < MIN_SPREAD_METERS) return null

        // Signal amplitude as the weight: 6 dB stronger counts twice as much.
        val weights = samples.map { 10.0.pow((it.rssi + 100) / 20.0) }
        val total = weights.sum()
        val east = points.indices.sumOf { points[it].first * weights[it] } / total
        val north = points.indices.sumOf { points[it].second * weights[it] } / total

        // The AP is somewhere near the strongest reading, so that reading's rough range sets the size.
        // Walking around it (a wide spread of readings) shrinks the circle.
        val strongest = samples.maxOf { it.rssi }
        val nearest = roughRangeMeters(strongest)
        val gps = samples.map { it.accuracyMeters.toDouble() }.average()
        val coverage = (extent / (2 * nearest)).coerceIn(0.0, 1.0)
        val accuracy = sqrt(nearest * nearest + gps * gps) * (1.0 - 0.5 * coverage)

        val (lat, lon) = fromLocal(origin.lat, origin.lon, east, north)
        return ApEstimate(lat, lon, accuracy.toFloat().coerceIn(5f, 250f), samples.size)
    }

    /** Typical indoor path loss from -40 dBm at 1 m. Only a rough scale for the accuracy circle. */
    fun roughRangeMeters(rssi: Int): Double = 10.0.pow((-40.0 - rssi) / 27.0).coerceIn(1.0, 150.0)

    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val (e, n) = toLocal(lat1, lon1, lat2, lon2)
        return hypot(e, n)
    }

    /** A point [meters] away along [bearingDegrees] (clockwise from north). Fine for short distances. */
    fun offset(lat: Double, lon: Double, bearingDegrees: Double, meters: Double): Pair<Double, Double> {
        val radians = bearingDegrees * PI / 180.0
        return fromLocal(lat, lon, meters * sin(radians), meters * cos(radians))
    }

    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val (e, n) = toLocal(lat1, lon1, lat2, lon2)
        return (atan2(e, n) * 180.0 / PI + 360.0) % 360.0
    }

    private fun toLocal(lat0: Double, lon0: Double, lat: Double, lon: Double): Pair<Double, Double> =
        (lon - lon0) * EARTH_METERS_PER_DEGREE * cos(lat0 * PI / 180.0) to (lat - lat0) * EARTH_METERS_PER_DEGREE

    private fun fromLocal(lat0: Double, lon0: Double, east: Double, north: Double): Pair<Double, Double> =
        lat0 + north / EARTH_METERS_PER_DEGREE to lon0 + east / (EARTH_METERS_PER_DEGREE * cos(lat0 * PI / 180.0))
}
