package com.blip.scan

import com.blip.model.AddressKind
import com.blip.model.DeviceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ScanEngineTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun parsesCommonAdvertisementFields() {
        val ad = AdvertisementParser.parse(
            bytes(
                0x02, 0x01, 0x06,
                0x03, 0x03, 0x0F, 0x18,
                0x02, 0x0A, 0xF4,
                0x05, 0x09, 'B'.code, 'u'.code, 'd'.code, 's'.code,
                0x05, 0xFF, 0x4C, 0x00, 0x12, 0x34,
                0x05, 0x16, 0x2C, 0xFE, 0xAA, 0xBB,
                0x03, 0x19, 0x41, 0x09,
            ),
        )
        assertEquals(0x06, ad.flags)
        assertEquals("Buds", ad.localName)
        assertEquals(-12, ad.txPower)
        assertEquals("0000180f-0000-1000-8000-00805f9b34fb", ad.serviceUuids.single())
        assertEquals(0x004C, ad.manufacturerData.single().companyId)
        assertEquals("1234", ad.manufacturerData.single().payload.toHex())
        assertEquals("AABB", ad.serviceData["0000fe2c-0000-1000-8000-00805f9b34fb"]?.toHex())
        assertEquals(0x0941, ad.appearance)
    }

    @Test
    fun truncatedAdvertisementDoesNotCrash() {
        val ad = AdvertisementParser.parse(bytes(0x02, 0x01, 0x06, 0x1F, 0xFF, 0x4C))
        assertEquals(0x06, ad.flags)
        assertTrue(ad.manufacturerData.isEmpty())
    }

    @Test
    fun filterSmoothsNoiseAroundTheTrueSignal() {
        val filter = SignalFilter()
        val noise = intArrayOf(-6, 5, -3, 7, -5, 4, -7, 6, -2, 3)
        var time = 0L
        repeat(10) { round ->
            noise.forEach {
                filter.update(-60 + it, time)
                time += 200
            }
            if (round == 9) assertTrue(abs(filter.estimate!! + 60f) < 3f)
        }
        assertTrue(filter.jitterDb > 3f)
    }

    @Test
    fun weakerSignalMeansFartherAndJitterLowersConfidence() {
        val near = DistanceEstimator.estimate(DeviceSource.BLE, -50f, null, null, 1f, 20)
        val far = DistanceEstimator.estimate(DeviceSource.BLE, -85f, null, null, 1f, 20)
        val jumpy = DistanceEstimator.estimate(DeviceSource.BLE, -50f, null, null, 10f, 20)
        assertTrue(far.meters > near.meters)
        assertTrue(near.lowMeters < near.meters && near.meters < near.highMeters)
        assertTrue(jumpy.confidence < near.confidence)
        assertFalse(near.measured)
        assertTrue(near.confidence < 1f)
    }

    @Test
    fun higherWifiBandAssumesShorterRangeAtTheSameSignal() {
        val low = DistanceEstimator.estimate(DeviceSource.WIFI_AP, -60f, null, 2437, 1f, 10)
        val high = DistanceEstimator.estimate(DeviceSource.WIFI_AP, -60f, null, 5500, 1f, 10)
        assertTrue(high.meters < low.meters)
    }

    private val print = AdFingerprint("Buds|||", FingerprintStrength.NAME)
    private fun candidate(id: String, lastSeen: Long, rssi: Float = -60f) =
        RotationMerger.Candidate(id, print, lastSeen, rssi)

    @Test
    fun mergesARotatedAddressWhenTheOldOneWentQuiet() {
        assertEquals("a", RotationMerger.findMatch(print, -62, 100_000, listOf(candidate("a", 90_000))))
    }

    @Test
    fun doesNotMergeWhileBothAddressesAreActive() {
        assertNull(RotationMerger.findMatch(print, -62, 100_000, listOf(candidate("a", 99_900))))
    }

    @Test
    fun doesNotMergeWhenTwoDevicesCouldMatch() {
        val candidates = listOf(candidate("a", 90_000), candidate("b", 91_000))
        assertNull(RotationMerger.findMatch(print, -62, 100_000, candidates))
    }

    @Test
    fun doesNotMergeAcrossAVeryDifferentSignal() {
        assertNull(RotationMerger.findMatch(print, -90, 100_000, listOf(candidate("a", 90_000, -50f))))
    }

    @Test
    fun fingerprintNeedsSomethingIdentifying() {
        assertNull(AdFingerprint.of(ParsedAdvertisement()))
        assertNotNull(AdFingerprint.of(ParsedAdvertisement(localName = "Buds")))
        val shortPayload = ParsedAdvertisement(manufacturerData = listOf(ManufacturerData(76, ByteArray(4) { 1 })))
        assertNull(AdFingerprint.of(shortPayload))
    }

    @Test
    fun addressHintIsNeverCertain() {
        assertEquals(AddressKind.LIKELY_RANDOM, TypeHints.inferBleAddressKind("5A:11:22:33:44:55"))
        assertEquals(AddressKind.LIKELY_RANDOM, TypeHints.inferBleAddressKind("C4:11:22:33:44:55"))
        assertEquals(AddressKind.UNKNOWN, TypeHints.inferBleAddressKind("00:11:22:33:44:55"))
    }
}
