package com.blip.scan

import com.blip.model.DeviceType
import com.blip.model.TypeGuess
import java.net.URI

data class HttpTarget(val host: String, val port: Int, val pathAndQuery: String)

data class UpnpInfo(
    val deviceType: String?,
    val friendlyName: String?,
    val manufacturer: String?,
    val modelName: String?,
    val modelNumber: String?,
)

/** Parsing for replies from devices on the network, all of which are treated as untrusted. */
object LanParsing {
    private const val MAX_TEXT = 96
    private const val MAX_PATH = 256

    val SERVICE_LABELS = linkedMapOf(
        "_googlecast._tcp" to "Google Cast",
        "_airplay._tcp" to "AirPlay",
        "_raop._tcp" to "AirPlay audio",
        "_ipp._tcp" to "Printer (IPP)",
        "_ipps._tcp" to "Printer (IPPS)",
        "_printer._tcp" to "Printer (LPD)",
        "_spotify-connect._tcp" to "Spotify Connect",
        "_hap._tcp" to "HomeKit",
        "_smb._tcp" to "File sharing",
        "_companion-link._tcp" to "Apple device",
        "_sonos._tcp" to "Sonos",
        "_amzn-wplay._tcp" to "Amazon Fire TV",
        "_androidtvremote2._tcp" to "Android TV",
        "_matter._tcp" to "Matter",
        "_workstation._tcp" to "Workstation",
        "_device-info._tcp" to "Device info",
    )

    fun cleanText(value: String?): String? =
        value?.replace(Regex("[\\p{Cc}\\p{Cf}]"), " ")?.replace(Regex("\\s+"), " ")?.trim()
            ?.take(MAX_TEXT)?.takeIf { it.isNotEmpty() }

    fun ipToInt(bytes: ByteArray): Int =
        ((bytes[0].toInt() and 0xFF) shl 24) or ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)

    fun intToIp(value: Int): String =
        "${value ushr 24 and 0xFF}.${value ushr 16 and 0xFF}.${value ushr 8 and 0xFF}.${value and 0xFF}"

    fun inSubnet(address: Int, own: Int, prefix: Int): Boolean {
        if (prefix !in 1..32) return false
        val mask = -1 shl (32 - prefix)
        return address and mask == own and mask
    }

    /** Hosts to ping: this subnet, capped to this phone's own /24 so a big network stays gentle. */
    fun sweepTargets(own: Int, prefix: Int): List<Int> {
        val bits = prefix.coerceIn(24, 30)
        val mask = -1 shl (32 - bits)
        val network = own and mask
        val count = 1 shl (32 - bits)
        return (1 until count - 1).map { network + it }.filter { it != own }
    }

    fun ssdpHeaders(text: String): Map<String, String> {
        val lines = text.split("\r\n", "\n")
        if (lines.firstOrNull()?.startsWith("HTTP/1.1 200") != true) return emptyMap()
        return lines.drop(1).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) null else line.substring(0, colon).trim().uppercase() to line.substring(colon + 1).trim()
        }.toMap()
    }

    /**
     * A device description may only be fetched from the device that replied: plain HTTP to the
     * same literal IP. This stops a spoofed reply from pointing the app at any other machine.
     */
    fun safeDescriptionTarget(location: String?, senderIp: String): HttpTarget? {
        if (location == null || location.any { it.isISOControl() || it == ' ' }) return null
        val uri = runCatching { URI(location) }.getOrNull() ?: return null
        if (!uri.scheme.equals("http", ignoreCase = true) || uri.host != senderIp || uri.rawUserInfo != null) return null
        val port = if (uri.port == -1) 80 else uri.port
        if (port !in 1..65535) return null
        val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
        if (path.length > MAX_PATH || !path.startsWith("/")) return null
        return HttpTarget(senderIp, port, path)
    }

    /** Reads named fields only, so document types and external entities are never processed. */
    fun parseUpnp(xml: String): UpnpInfo? {
        if (!xml.contains("<device", ignoreCase = true)) return null
        fun field(name: String): String? =
            Regex("<$name>(.*?)</$name>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .find(xml)?.groupValues?.get(1)?.let(::decodeEntities)?.let(::cleanText)
        return UpnpInfo(
            deviceType = field("deviceType"),
            friendlyName = field("friendlyName"),
            manufacturer = field("manufacturer"),
            modelName = field("modelName"),
            modelNumber = field("modelNumber"),
        )
    }

    private fun decodeEntities(text: String): String = text
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
        .replace("&amp;", "&")

    fun guess(services: Set<String>, upnpType: String?, isGateway: Boolean): TypeGuess? {
        val upnp = upnpType.orEmpty()
        return when {
            isGateway -> TypeGuess(DeviceType.ROUTER, 0.9f, "Your network's gateway")
            "InternetGatewayDevice" in upnp -> TypeGuess(DeviceType.ROUTER, 0.85f, "UPnP gateway")
            services.any { it.startsWith("_ipp") || it.startsWith("_printer") } ->
                TypeGuess(DeviceType.PRINTER, 0.85f, "Printer service")
            "Printer" in upnp -> TypeGuess(DeviceType.PRINTER, 0.8f, "UPnP printer")
            "_androidtvremote2._tcp" in services || "_amzn-wplay._tcp" in services ->
                TypeGuess(DeviceType.TV, 0.8f, "TV service")
            "_sonos._tcp" in services -> TypeGuess(DeviceType.SPEAKER, 0.85f, "Sonos service")
            "_googlecast._tcp" in services -> TypeGuess(DeviceType.TV, 0.55f, "Google Cast receiver")
            "_airplay._tcp" in services -> TypeGuess(DeviceType.TV, 0.5f, "AirPlay receiver")
            "_raop._tcp" in services || "_spotify-connect._tcp" in services ->
                TypeGuess(DeviceType.SPEAKER, 0.55f, "Audio receiver service")
            "MediaRenderer" in upnp -> TypeGuess(DeviceType.TV, 0.55f, "UPnP media renderer")
            "_smb._tcp" in services || "_workstation._tcp" in services ->
                TypeGuess(DeviceType.LAPTOP, 0.5f, "Computer service")
            "_companion-link._tcp" in services -> TypeGuess(DeviceType.PHONE, 0.4f, "Apple device service")
            else -> null
        }
    }

    /** A reverse-DNS (PTR) query for an IPv4 address. */
    fun buildPtrQuery(id: Int, ip: ByteArray): ByteArray {
        val labels = listOf(
            (ip[3].toInt() and 0xFF).toString(), (ip[2].toInt() and 0xFF).toString(),
            (ip[1].toInt() and 0xFF).toString(), (ip[0].toInt() and 0xFF).toString(), "in-addr", "arpa",
        )
        val out = ArrayList<Byte>(48)
        fun u16(value: Int) {
            out += (value ushr 8).toByte()
            out += value.toByte()
        }
        u16(id)
        u16(0x0100)
        u16(1)
        u16(0)
        u16(0)
        u16(0)
        labels.forEach { label ->
            out += label.length.toByte()
            label.forEach { out += it.code.toByte() }
        }
        out += 0.toByte()
        u16(12)
        u16(1)
        return out.toByteArray()
    }

    fun parsePtrAnswer(response: ByteArray, id: Int): String? {
        if (response.size < 12) return null
        fun u16(at: Int): Int = ((response[at].toInt() and 0xFF) shl 8) or (response[at + 1].toInt() and 0xFF)
        if (u16(0) != id || response[2].toInt() and 0x80 == 0 || response[3].toInt() and 0x0F != 0) return null
        val questions = u16(4)
        val answers = u16(6)
        var at = 12
        try {
            repeat(questions) { at = skipName(response, at) + 4 }
            repeat(answers) {
                at = skipName(response, at)
                val type = u16(at)
                val length = u16(at + 8)
                val data = at + 10
                if (data + length > response.size) return null
                if (type == 12) return readName(response, data)?.let(::cleanText)
                at = data + length
            }
        } catch (_: IndexOutOfBoundsException) {
            return null
        }
        return null
    }

    private fun skipName(data: ByteArray, start: Int): Int {
        var at = start
        while (true) {
            val length = data[at].toInt() and 0xFF
            if (length == 0) return at + 1
            if (length and 0xC0 == 0xC0) return at + 2
            if (length and 0xC0 != 0) throw IndexOutOfBoundsException()
            at += length + 1
        }
    }

    private fun readName(data: ByteArray, start: Int): String? {
        val parts = ArrayList<String>()
        var at = start
        var jumps = 0
        while (true) {
            val length = data[at].toInt() and 0xFF
            when {
                length == 0 -> return parts.joinToString(".").takeIf { it.isNotEmpty() }
                length and 0xC0 == 0xC0 -> {
                    if (++jumps > 8) return null
                    at = ((length and 0x3F) shl 8) or (data[at + 1].toInt() and 0xFF)
                }
                length and 0xC0 != 0 -> return null
                else -> {
                    parts += String(data, at + 1, length, Charsets.US_ASCII)
                    if (parts.size > 32) return null
                    at += length + 1
                }
            }
        }
    }
}
