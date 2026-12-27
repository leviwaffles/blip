package com.blip.decode

import com.blip.model.DeviceType
import com.blip.model.TrackerKind
import com.blip.scan.AdvertisementParser
import com.blip.scan.ManufacturerData
import com.blip.scan.ParsedAdvertisement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DecodersTest {
    private val vendors: VendorData by lazy {
        val dir = File("src/main/assets/decoders")
        VendorData.parse(
            File(dir, "oui.bin").readBytes(),
            File(dir, "companies.tsv").readText(),
            File(dir, "uuids.tsv").readText(),
            File(dir, "appearance.tsv").readText(),
        )
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun apple(vararg payload: Int) =
        ParsedAdvertisement(manufacturerData = listOf(ManufacturerData(0x004C, bytes(*payload))))
    private fun service(short: Int, vararg data: Int) =
        ParsedAdvertisement(serviceData = mapOf(AdDecoders.uuid16(short) to bytes(*data)))
    private fun facts(decode: AdDecode) = decode.sections.flatMap { it.facts }.associate { it.label to it.value }

    @Test
    fun bundledTablesResolveKnownEntries() {
        assertEquals("Xerox Corporation", vendors.vendorFor("00:00:01:12:34:56"))
        assertEquals("Apple, Inc.", vendors.company(0x004C))
        assertEquals("Battery", vendors.service(AdDecoders.uuid16(0x180F)))
        assertEquals("Earbud", vendors.appearance(0x0941))
        assertEquals("Tile, Inc.", vendors.service(AdDecoders.uuid16(0xFEED)))
    }

    @Test
    fun longestVendorPrefixWins() {
        assertEquals("Converging Systems Inc.", vendors.vendorFor("00:1B:C5:00:01:23"))
    }

    @Test
    fun randomizedAddressGetsNoVendor() {
        assertNull(vendors.vendorFor("02:00:01:12:34:56"))
        assertFalse(vendors.hasVendor("DA:11:22:33:44:55"))
    }

    @Test
    fun decodesIBeacon() {
        val ad = apple(
            0x02, 0x15,
            0xF7, 0x82, 0x6D, 0xA6, 0x4F, 0xA2, 0x4E, 0x98, 0x80, 0x24, 0xBC, 0x5B, 0x71, 0xE0, 0x89, 0x3E,
            0x00, 0x01, 0x00, 0x02, 0xC5,
        )
        val decoded = facts(AdDecoders.decode(ad, vendors))
        assertEquals("f7826da6-4fa2-4e98-8024-bc5b71e0893e", decoded["UUID"])
        assertEquals("1", decoded["Major"])
        assertEquals("2", decoded["Minor"])
        assertEquals("-59 dBm", decoded["Signal at 1 m"])
        assertEquals(-18, AdDecoders.calibratedTx(ad))
    }

    @Test
    fun decodesEddystoneUrl() {
        val ad = service(0xFEAA, 0x10, 0xEE, 0x03, 'g'.code, 'o'.code, 0x07)
        val decoded = facts(AdDecoders.decode(ad, vendors))
        assertEquals("https://go.com", decoded["URL"])
        assertEquals(-18, AdDecoders.calibratedTx(ad))
    }

    @Test
    fun airTagAwayFromOwnerIsATracker() {
        val payload = IntArray(27) { 0x11 }
        payload[0] = 0x12
        payload[1] = 0x19
        payload[2] = 0x10
        val decoded = AdDecoders.decode(apple(*payload), vendors)
        assertEquals(TrackerKind.AIRTAG, decoded.tracker?.kind)
        assertEquals(false, decoded.tracker?.nearOwner)
        assertEquals(DeviceType.TRACKER, decoded.guesses.maxByOrNull { it.confidence }?.type)
    }

    @Test
    fun findMyNearOwnerIsFlagged() {
        val decoded = AdDecoders.decode(apple(0x12, 0x02, 0x10, 0x00), vendors)
        assertEquals(true, decoded.tracker?.nearOwner)
    }

    @Test
    fun recognizesOtherTrackers() {
        assertEquals(TrackerKind.SMARTTAG, AdDecoders.decode(service(0xFD5A, 1, 2), vendors).tracker?.kind)
        assertEquals(TrackerKind.TILE, AdDecoders.decode(service(0xFEED, 1, 2), vendors).tracker?.kind)
        assertEquals(TrackerKind.CHIPOLO, AdDecoders.decode(service(0xFE33, 1, 2), vendors).tracker?.kind)
        assertEquals(TrackerKind.FIND_HUB, AdDecoders.decode(service(0xFEAA, 0x41, 1), vendors).tracker?.kind)
    }

    @Test
    fun fastPairModelSuggestsEarbudsAsAGuess() {
        val decoded = AdDecoders.decode(service(0xFE2C, 0xAA, 0xBB, 0xCC), vendors)
        assertEquals("AABBCC", facts(decoded)["Model ID"])
        val guess = decoded.guesses.single()
        assertEquals(DeviceType.EARBUDS, guess.type)
        assertTrue(guess.confidence < 1f)
    }

    @Test
    fun microsoftBroadcastsDecode() {
        val pc = ParsedAdvertisement(manufacturerData = listOf(ManufacturerData(6, bytes(0x01, 0x09, 0, 0))))
        assertEquals(DeviceType.LAPTOP, AdDecoders.decode(pc, vendors).guesses.single().type)
        val swift = ParsedAdvertisement(manufacturerData = listOf(ManufacturerData(6, bytes(0x03, 0x00, 0x80))))
        assertEquals("Ready to pair", facts(AdDecoders.decode(swift, vendors))["State"])
    }

    @Test
    fun malformedPayloadsAreIgnored() {
        assertNull(AdDecoders.decode(apple(0x12, 0x1F, 0x10), vendors).tracker)
        assertTrue(AdDecoders.decode(service(0xFEAA), vendors).sections.isEmpty())
        assertNull(AdDecoders.calibratedTx(apple(0x02, 0x15, 0x01)))
    }

    @Test
    fun nameHintsNeedWholeWords() {
        assertEquals(DeviceType.TV, AdDecoders.guessFromName("Living Room TV")?.type)
        assertEquals(DeviceType.EARBUDS, AdDecoders.guessFromName("Galaxy Buds2 Pro")?.type)
        assertEquals(DeviceType.WATCH, AdDecoders.guessFromName("Galaxy Watch6")?.type)
        assertNull(AdDecoders.guessFromName("Scarlet"))
        assertNotNull(AdDecoders.guessFromName("WH-1000XM5"))
    }

    @Test
    fun wifiDetails() {
        assertEquals(6, DeviceDecoder.wifiChannel(2437))
        assertEquals(149, DeviceDecoder.wifiChannel(5745))
        assertEquals(5, DeviceDecoder.wifiChannel(5975))
        assertEquals("WPA3 / WPA2", DeviceDecoder.wifiSecurity("[RSN-PSK+SAE-CCMP][ESS]"))
        assertEquals("Open", DeviceDecoder.wifiSecurity("[ESS]"))
    }

    @Test
    fun parserAndDecoderWorkTogether() {
        val raw = bytes(0x04, 0x16, 0x5A, 0xFD, 0x01)
        assertEquals(TrackerKind.SMARTTAG, AdDecoders.decode(AdvertisementParser.parse(raw), vendors).tracker?.kind)
    }
}
