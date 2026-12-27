package com.blip.radar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadarMathTest {
    @Test
    fun angleIsStableAndSpreadOut() {
        assertEquals(RadarMath.stableAngle("ble:AA"), RadarMath.stableAngle("ble:AA"))
        val buckets = BooleanArray(8)
        repeat(200) { index ->
            val angle = RadarMath.stableAngle("ble:device-$index")
            assertTrue(angle >= 0f && angle < 2f * Math.PI.toFloat())
            buckets[(angle / (2f * Math.PI.toFloat()) * 8).toInt().coerceAtMost(7)] = true
        }
        assertTrue(buckets.all { it })
    }

    @Test
    fun fartherDevicesSitFartherOutOnBothScales() {
        for (scale in RingScale.entries) {
            val near = RadarMath.fraction(1f, 30f, scale)
            val far = RadarMath.fraction(20f, 30f, scale)
            assertTrue(near < far)
            assertEquals(RadarMath.RANGE_EDGE, RadarMath.fraction(30f, 30f, scale), 0.001f)
        }
    }

    @Test
    fun logScaleGivesNearbyDevicesMoreRoom() {
        assertTrue(RadarMath.fraction(1f, 30f, RingScale.LOG) > RadarMath.fraction(1f, 30f, RingScale.LINEAR))
    }

    @Test
    fun ringsStayInsideTheRange() {
        assertEquals(listOf(1f, 3f, 10f, 30f), RadarMath.rings(30f))
        assertTrue(RadarMath.rings(5f).all { it <= 5f })
    }

    @Test
    fun autoRangeGrowsAtOnceButShrinksOnlyWhenClearlyTooLarge() {
        assertEquals(10f, RadarMath.autoRange(List(10) { 8f }, 3f), 0f)
        assertEquals(30f, RadarMath.autoRange(List(10) { 150f }, 10f), 0f)
        assertEquals(30f, RadarMath.autoRange(List(10) { 9.5f }, 30f), 0f)
        assertEquals(10f, RadarMath.autoRange(List(10) { 4f }, 30f), 0f)
    }

    @Test
    fun labelsNeverOverlap() {
        val requests = List(6) { LabelRequest("d$it", 200f + it * 3f, 200f + it * 3f, 80f, 16f) }
        val spots = RadarMath.placeLabels(requests, 500f, 500f, 10f, emptyMap())
        val boxes = requests.mapNotNull { request ->
            spots[request.id]?.let { floatArrayOf(it.x, it.y, it.x + request.width, it.y + request.height) }
        }
        assertTrue(boxes.size >= 2)
        for (i in boxes.indices) {
            for (j in i + 1 until boxes.size) {
                val a = boxes[i]
                val b = boxes[j]
                assertFalse(maxOf(a[0], b[0]) < minOf(a[2], b[2]) && maxOf(a[1], b[1]) < minOf(a[3], b[3]))
            }
        }
    }

    @Test
    fun sceneSurvivesTheClockGoingBackward() {
        val scene = RadarScene()
        scene.advance(5_000_000_000L, 100f, 100f, 100f)
        scene.pinch(2f)
        scene.advance(0L, 100f, 100f, 100f)
        scene.advance(5_016_000_000L, 100f, 100f, 100f)
        assertTrue(scene.displayRange.isFinite())
        assertTrue(scene.displayRange > 0f)
    }

    @Test
    fun labelsPreferASideClearOfOtherBlips() {
        val request = LabelRequest("d", 250f, 250f, 60f, 14f)
        val onTheRight = LabelObstacle("other", 262f, 240f, 330f, 260f)
        val spots = RadarMath.placeLabels(listOf(request), 500f, 500f, 10f, emptyMap(), listOf(onTheRight))
        assertEquals(1, spots.getValue("d").side)
    }

    @Test
    fun labelKeepsItsPreviousSideWhenFree() {
        val request = LabelRequest("d", 250f, 250f, 60f, 14f)
        val spots = RadarMath.placeLabels(listOf(request), 500f, 500f, 10f, mapOf("d" to 2))
        assertEquals(2, spots.getValue("d").side)
    }
}
