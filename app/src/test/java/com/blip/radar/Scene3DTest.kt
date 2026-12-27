package com.blip.radar

import com.blip.scan.ApPositioning
import com.blip.scan.ApSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Scene3DTest {
    private fun camera(pitch: Float = 34f, yaw: Float = 0f) = Camera3D().apply {
        this.pitch = pitch
        this.yaw = yaw
        setViewport(1000f, 1000f)
        update()
    }

    @Test
    fun forwardIsUpTheScreenAndRightIsRight() {
        val c = camera()
        assertTrue(c.project(0f, 0f, 0f))
        val centerY = c.sy
        val centerX = c.sx
        assertTrue(c.project(0f, 0f, 1f))
        assertTrue("forward should be higher on screen", c.sy < centerY)
        assertTrue(c.project(1f, 0f, 0f))
        assertTrue("right should be right", c.sx > centerX)
        assertTrue(c.project(0f, 0.4f, 0f))
        assertTrue("up should be higher on screen", c.sy < centerY)
    }

    @Test
    fun nearerThingsLookBigger() {
        val c = camera()
        c.project(0f, 0f, -0.8f)
        val near = c.scaleAt(c.depth)
        c.project(0f, 0f, 0.8f)
        val far = c.scaleAt(c.depth)
        assertTrue(near > far)
    }

    @Test
    fun lookingStraightDownMatchesTheFlatRadar() {
        val c = camera(pitch = 89f)
        c.project(0f, 0f, 0f)
        val cx = c.sx
        val cy = c.sy
        c.project(0f, 0f, 0.5f)
        assertEquals(cx, c.sx, 1f)
        val up = cy - c.sy
        c.project(0.5f, 0f, 0f)
        assertEquals(up, c.sx - cx, up * 0.05f)
    }

    @Test
    fun turningTheCameraTurnsTheScene() {
        val c = camera(yaw = 90f)
        c.project(0f, 0f, 0f)
        val cx = c.sx
        // Turned a quarter right, the point to the right is now straight ahead.
        c.project(1f, 0f, 0f)
        assertEquals(cx, c.sx, 2f)
    }

    @Test
    fun stemsGrowWithSignal() {
        assertTrue(stemHeight(device(-45)) > stemHeight(device(-90)))
    }

    private fun device(rssi: Int) = com.blip.model.Device(
        id = "x", source = com.blip.model.DeviceSource.BLE, displayName = "x", hasRealName = false,
        nickname = null, pinned = false, type = com.blip.model.DeviceType.UNKNOWN, typeGuess = null, vendor = null,
        tracker = null, address = null, addressKind = com.blip.model.AddressKind.UNKNOWN, mergedAddresses = 0,
        rssi = rssi, smoothedRssi = rssi.toFloat(), rssiHistory = emptyList(), distance = null, direction = null,
        firstSeen = 0, lastSeen = 0, timesSeen = 1, sections = emptyList(), raw = emptyMap(),
    )

    // Wi-Fi AP positioning

    private val lat0 = 40.0
    private val lon0 = -105.0

    private fun at(eastMeters: Double, northMeters: Double, rssi: Int): ApSample {
        val (lat, lon) = ApPositioning.offset(lat0, lon0, Math.toDegrees(kotlin.math.atan2(eastMeters, northMeters)), kotlin.math.hypot(eastMeters, northMeters))
        return ApSample(lat, lon, 5f, rssi)
    }

    @Test
    fun walkingAroundAnApFindsIt() {
        // The AP is at 20 m east. Readings are stronger nearer to it.
        val samples = listOf(
            at(0.0, 0.0, -75), at(10.0, 0.0, -62), at(20.0, 5.0, -48), at(25.0, -5.0, -52),
            at(30.0, 0.0, -60), at(20.0, -15.0, -63), at(5.0, 10.0, -72),
        )
        val estimate = ApPositioning.estimate(samples)
        assertNotNull(estimate)
        val off = ApPositioning.distanceMeters(estimate!!.lat, estimate.lon, at(20.0, 0.0, 0).lat, at(20.0, 0.0, 0).lon)
        assertTrue("estimate is $off m off", off < 8.0)
        assertTrue(estimate.accuracyMeters >= 5f)
    }

    @Test
    fun standingStillGivesNoPosition() {
        assertNull(ApPositioning.estimate(listOf(at(0.0, 0.0, -60), at(1.0, 0.0, -61), at(0.0, 2.0, -59))))
        assertNull(ApPositioning.estimate(listOf(at(0.0, 0.0, -60), at(30.0, 0.0, -70))))
    }

    @Test
    fun walkingAroundShrinksTheCircle() {
        val short = ApPositioning.estimate(listOf(at(0.0, 0.0, -70), at(9.0, 0.0, -68), at(4.0, 3.0, -69)))!!
        val wide = ApPositioning.estimate(
            listOf(at(0.0, 0.0, -70), at(9.0, 0.0, -68), at(4.0, 3.0, -69), at(-40.0, 0.0, -80), at(40.0, 10.0, -80)),
        )!!
        assertTrue(wide.accuracyMeters < short.accuracyMeters)
    }

    @Test
    fun offsetAndBearingAgree() {
        val (lat, lon) = ApPositioning.offset(lat0, lon0, 90.0, 100.0)
        assertEquals(100.0, ApPositioning.distanceMeters(lat0, lon0, lat, lon), 0.5)
        assertEquals(90.0, ApPositioning.bearingDegrees(lat0, lon0, lat, lon), 0.5)
        assertFalse(lat.isNaN())
    }
}
