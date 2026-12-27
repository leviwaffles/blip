package com.blip.scan

import com.blip.radar.RadarMath
import com.blip.system.HeadingMath
import com.blip.ui.HotCold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos

class DirectionTest {
    // Row-major rotation matrices, device to world (x east, y north, z up).
    private val uprightFacingNorth = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f)
    private val flatTopEast = floatArrayOf(0f, 1f, 0f, -1f, 0f, 0f, 0f, 0f, 1f)

    @Test
    fun headingFromUprightAndFlatPhone() {
        assertEquals(0f, HeadingMath.facing(uprightFacingNorth)!!, 0.5f)
        assertEquals(90f, HeadingMath.facing(flatTopEast)!!, 0.5f)
    }

    @Test
    fun headingWrapsTheShortWay() {
        assertEquals(2f, HeadingMath.delta(359f, 1f), 0.001f)
        assertEquals(-2f, HeadingMath.delta(1f, 359f), 0.001f)
        assertEquals(0f, HeadingMath.ease(350f, 10f, 0.5f), 0.001f)
        assertEquals("NE", HeadingMath.cardinal(40f))
        assertEquals("N", HeadingMath.cardinal(350f))
    }

    private fun sweep(peak: Float, swingDb: Float, from: Int = 0, to: Int = 360, noise: Boolean = true): List<SweepSample> =
        (from until to step 5).flatMap { h ->
            listOf(0, 1).map { k ->
                val wobble = if (noise) (if ((h / 5 + k) % 2 == 0) 0.8f else -0.8f) else 0f
                SweepSample(h.toFloat(), -70f + swingDb * cos(Math.toRadians((h - peak).toDouble())).toFloat() + wobble)
            }
        }

    @Test
    fun findsTheStrongestHeading() {
        val result = BearingEstimator.estimate(sweep(peak = 120f, swingDb = 8f))
        assertNotNull(result)
        assertTrue("bearing ${result!!.degrees}", abs(HeadingMath.delta(result.degrees, 120f)) < 10f)
        assertTrue(result.confidence >= BearingEstimator.USABLE_CONFIDENCE)
        assertTrue(result.confidence < 1f)
    }

    @Test
    fun findsAPeakAcrossNorth() {
        val result = BearingEstimator.estimate(sweep(peak = 355f, swingDb = 8f))!!
        assertTrue("bearing ${result.degrees}", abs(HeadingMath.delta(result.degrees, 355f)) < 10f)
    }

    @Test
    fun flatSignalIsNotUsable() {
        val result = BearingEstimator.estimate(sweep(peak = 0f, swingDb = 0.3f))
        assertTrue(result == null || result.confidence < BearingEstimator.USABLE_CONFIDENCE)
    }

    @Test
    fun halfATurnIsNotEnough() {
        assertNull(BearingEstimator.estimate(sweep(peak = 90f, swingDb = 8f, from = 0, to = 180)))
        assertNull(BearingEstimator.estimate(sweep(peak = 90f, swingDb = 8f).take(8)))
    }

    @Test
    fun trackerNeedsAFullTurnAndCoverage() {
        val tracker = SweepTracker()
        for (h in 0..200 step 5) {
            tracker.onHeading(h.toFloat())
            tracker.onReading(h.toFloat(), -60f)
        }
        assertFalse(tracker.isComplete())
        for (h in 205..360 step 5) {
            tracker.onHeading(h.toFloat())
            tracker.onReading(h.toFloat(), -60f)
        }
        assertTrue(tracker.isComplete())
    }

    @Test
    fun pulsesSpeedUpWhenCloser() {
        val far = HotCold.pulseIntervalMs(HotCold.proximityOf(-92f))
        val near = HotCold.pulseIntervalMs(HotCold.proximityOf(-45f))
        assertTrue(near < far)
        assertTrue(near >= 100)
        assertTrue(far <= 1_400)
    }

    @Test
    fun blendTakesTheShortWayRound() {
        val from = Math.toRadians(350.0).toFloat()
        val to = Math.toRadians(10.0).toFloat()
        val half = Math.toDegrees(RadarMath.blendAngle(from, to, 0.5f).toDouble()).toFloat()
        assertEquals(0f, HeadingMath.delta(0f, half), 0.5f)
    }
}
