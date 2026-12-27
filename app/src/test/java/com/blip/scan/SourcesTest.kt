package com.blip.scan

import com.blip.model.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcesTest {
    private fun ip(a: Int, b: Int, c: Int, d: Int) = LanParsing.ipToInt(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()))

    @Test
    fun ipConversionRoundTrips() {
        assertEquals("192.168.0.114", LanParsing.intToIp(ip(192, 168, 0, 114)))
    }

    @Test
    fun sweepCoversOnlyThisSlash24AndSkipsThisPhone() {
        val own = ip(192, 168, 0, 114)
        val targets = LanParsing.sweepTargets(own, 24)
        assertEquals(253, targets.size)
        assertFalse(own in targets)
        assertFalse(ip(192, 168, 0, 0) in targets)
        assertFalse(ip(192, 168, 0, 255) in targets)
        assertTrue(targets.all { LanParsing.inSubnet(it, own, 24) })
    }

    @Test
    fun largeSubnetIsCappedToOwnSlash24() {
        assertEquals(253, LanParsing.sweepTargets(ip(10, 1, 2, 3), 8).size)
    }

    @Test
    fun descriptionOnlyFetchedFromTheDeviceThatReplied() {
        val ok = LanParsing.safeDescriptionTarget("http://192.168.0.5:49152/desc.xml?a=1", "192.168.0.5")
        assertEquals(HttpTarget("192.168.0.5", 49152, "/desc.xml?a=1"), ok)
        assertNull(LanParsing.safeDescriptionTarget("http://192.168.0.9/desc.xml", "192.168.0.5"))
        assertNull(LanParsing.safeDescriptionTarget("http://example.com/desc.xml", "192.168.0.5"))
        assertNull(LanParsing.safeDescriptionTarget("https://192.168.0.5/desc.xml", "192.168.0.5"))
        assertNull(LanParsing.safeDescriptionTarget("file:///etc/hosts", "192.168.0.5"))
        assertNull(LanParsing.safeDescriptionTarget("http://user@192.168.0.5/x", "192.168.0.5"))
        assertNull(LanParsing.safeDescriptionTarget("http://192.168.0.5/x\r\nHost: evil", "192.168.0.5"))
    }

    @Test
    fun parsesSsdpReply() {
        val headers = LanParsing.ssdpHeaders("HTTP/1.1 200 OK\r\nLOCATION: http://1.2.3.4/d.xml\r\nServer: Test/1.0\r\n\r\n")
        assertEquals("http://1.2.3.4/d.xml", headers["LOCATION"])
        assertEquals("Test/1.0", headers["SERVER"])
        assertTrue(LanParsing.ssdpHeaders("NOTIFY * HTTP/1.1\r\nLOCATION: x\r\n").isEmpty())
    }

    @Test
    fun parsesUpnpWithoutProcessingEntities() {
        val xml = """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]>
            <root><device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
            <friendlyName>Den &amp; TV &x;</friendlyName><manufacturer>Acme</manufacturer>
            <modelName>X1</modelName></device></root>"""
        val info = LanParsing.parseUpnp(xml)
        assertEquals("Den & TV &x;", info?.friendlyName)
        assertEquals("Acme", info?.manufacturer)
        assertEquals("X1", info?.modelName)
        assertNull(LanParsing.parseUpnp("<html>nope</html>"))
    }

    @Test
    fun guessesFromServices() {
        assertEquals(DeviceType.PRINTER, LanParsing.guess(setOf("_ipp._tcp"), null, false)?.type)
        assertEquals(DeviceType.ROUTER, LanParsing.guess(emptySet(), null, true)?.type)
        assertEquals(DeviceType.SPEAKER, LanParsing.guess(setOf("_sonos._tcp"), null, false)?.type)
        assertNull(LanParsing.guess(setOf("_hap._tcp"), null, false))
    }

    @Test
    fun ptrQueryAndAnswerRoundTrip() {
        val query = LanParsing.buildPtrQuery(0x1234, byteArrayOf(192.toByte(), 168.toByte(), 0, 5))
        assertTrue(String(query, Charsets.ISO_8859_1).contains("in-addr"))
        val nameOffset = query.size
        val answer = query.toMutableList().apply {
            this[2] = 0x81.toByte()
            this[3] = 0x80.toByte()
            this[7] = 1
            addAll(listOf(0xC0, 12, 0, 12, 0, 1, 0, 0, 0, 60, 0, 9).map { it.toByte() })
            addAll(listOf(7).map { it.toByte() })
            addAll("printer".toByteArray().toList())
            add(0)
        }.toByteArray()
        assertTrue(nameOffset > 12)
        assertEquals("printer", LanParsing.parsePtrAnswer(answer, 0x1234))
        assertNull(LanParsing.parsePtrAnswer(answer, 0x9999))
    }

    @Test
    fun malformedDnsDoesNotCrashOrLoop() {
        val loop = ByteArray(32)
        loop[0] = 0x12
        loop[1] = 0x34
        loop[2] = 0x81.toByte()
        loop[7] = 1
        loop[12] = 0xC0.toByte()
        loop[13] = 24
        loop[15] = 12
        loop[23] = 2
        loop[24] = 0xC0.toByte()
        loop[25] = 24
        assertNull(LanParsing.parsePtrAnswer(loop, 0x1234))
        assertNull(LanParsing.parsePtrAnswer(ByteArray(5), 0))
    }

    @Test
    fun cleanTextRemovesControlCharacters() {
        assertEquals("a b", LanParsing.cleanText("a\u0000\n b"))
        assertNull(LanParsing.cleanText(" \u0007 "))
    }

    @Test
    fun timingAdvanceGivesACoarseMeasuredRange() {
        val d = CellMath.distance(10, CellMath.LTE_METERS_PER_STEP)
        assertEquals(781.2f, d.meters, 0.1f)
        assertTrue(d.measured)
        assertTrue(d.lowMeters < d.meters && d.meters < d.highMeters)
        assertTrue(CellMath.distance(0, CellMath.LTE_METERS_PER_STEP).meters > 0f)
    }

    @Test
    fun decodesNdefRecords() {
        val text = byteArrayOf(2, 'e'.code.toByte(), 'n'.code.toByte()) + "Hello".toByteArray()
        assertEquals("Text" to "Hello", NdefDecoder.decode(1, "T".toByteArray(), text))
        val uri = byteArrayOf(4) + "example.com".toByteArray()
        assertEquals("Link" to "https://example.com", NdefDecoder.decode(1, "U".toByteArray(), uri))
        assertNotNull(NdefDecoder.decode(1, "T".toByteArray(), ByteArray(0)))
    }
}
