package com.blip.decode

import com.blip.model.DeviceType
import com.blip.model.Fact
import com.blip.model.FactSection
import com.blip.model.TrackerInfo
import com.blip.model.TrackerKind
import com.blip.model.TypeGuess
import com.blip.scan.ParsedAdvertisement
import com.blip.scan.toHex
import java.util.Locale

data class AdDecode(
    val sections: List<FactSection>,
    val guesses: List<TypeGuess>,
    val tracker: TrackerInfo?,
)

/** Decodes what devices openly broadcast. Nothing here connects to or queries a device. */
object AdDecoders {
    private const val APPLE = 0x004C
    private const val MICROSOFT = 0x0006
    private const val EDDYSTONE = 0xFEAA
    private const val FAST_PAIR = 0xFE2C
    private const val SMARTTAG = 0xFD5A
    private const val DULT = 0xFCB2
    private val TILE = intArrayOf(0xFEED, 0xFEEC)
    private val CHIPOLO = intArrayOf(0xFE33, 0xFE65)

    private val AIRPODS_MODELS = mapOf(
        0x0220 to "AirPods (1st gen)",
        0x0F20 to "AirPods (2nd gen)",
        0x1320 to "AirPods (3rd gen)",
        0x0E20 to "AirPods Pro",
        0x1420 to "AirPods Pro (2nd gen)",
        0x0A20 to "AirPods Max",
    )

    private val CDP_DEVICES = mapOf(
        1 to ("Xbox One" to DeviceType.TV),
        6 to ("iPhone" to DeviceType.PHONE),
        7 to ("iPad" to DeviceType.LAPTOP),
        8 to ("Android device" to DeviceType.PHONE),
        9 to ("Windows desktop" to DeviceType.LAPTOP),
        11 to ("Windows phone" to DeviceType.PHONE),
        12 to ("Linux device" to DeviceType.LAPTOP),
        13 to ("Windows IoT" to DeviceType.UNKNOWN),
        14 to ("Surface Hub" to DeviceType.TV),
        15 to ("Windows laptop" to DeviceType.LAPTOP),
        16 to ("Windows tablet" to DeviceType.LAPTOP),
    )

    private val URL_SCHEMES = arrayOf("http://www.", "https://www.", "http://", "https://")
    private val URL_ENDINGS = arrayOf(
        ".com/", ".org/", ".edu/", ".net/", ".info/", ".biz/", ".gov/",
        ".com", ".org", ".edu", ".net", ".info", ".biz", ".gov",
    )

    private val NAME_HINTS: List<Pair<Regex, DeviceType>> = listOf(
        hint("air\\s?pods|buds\\d*|earbuds?|headphones?|headset|wf-\\w+|wh-\\w+") to DeviceType.EARBUDS,
        hint("airtag|smarttag|tile|chipolo") to DeviceType.TRACKER,
        hint("watch\\d*|fitbit|garmin|versa|forerunner|instinct") to DeviceType.WATCH,
        hint("tv|bravia|roku|chromecast|fire\\s?tv|apple\\s?tv|shield") to DeviceType.TV,
        hint("speaker|soundbar|sonos|jbl|bose|echo|homepod|nest\\s?(audio|mini)") to DeviceType.SPEAKER,
        hint("iphone|pixel|galaxy\\s?[saz]\\d+|phone") to DeviceType.PHONE,
        hint("macbook|imac|laptop|thinkpad|desktop|pc|surface") to DeviceType.LAPTOP,
        hint("printer|laserjet|officejet|deskjet|epson|brother") to DeviceType.PRINTER,
        hint("car|tesla|toyota|honda|ford|bmw|audi|hyundai|kia") to DeviceType.CAR,
        hint("router|gateway|access\\s?point|mesh") to DeviceType.ROUTER,
    )

    private fun hint(words: String) = Regex("(?<![\\p{L}\\p{N}])($words)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

    fun uuid16(short: Int): String =
        String.format(Locale.US, "0000%04x-0000-1000-8000-00805f9b34fb", short)

    fun guessFromName(name: String?): TypeGuess? {
        if (name.isNullOrBlank()) return null
        val type = NAME_HINTS.firstOrNull { it.first.containsMatchIn(name) }?.second ?: return null
        return TypeGuess(type, 0.5f, "Device name")
    }

    fun guessFromAppearance(appearance: Int?, vendors: VendorData): TypeGuess? {
        val value = appearance ?: return null
        val type = when (value ushr 6) {
            0x001 -> DeviceType.PHONE
            0x002 -> DeviceType.LAPTOP
            0x003 -> DeviceType.WATCH
            0x005, 0x028 -> DeviceType.TV
            0x008, 0x009 -> DeviceType.TRACKER
            0x014 -> DeviceType.ROUTER
            0x021 -> DeviceType.SPEAKER
            0x023 -> DeviceType.CAR
            0x025, 0x029 -> DeviceType.EARBUDS
            else -> return null
        }
        val named = vendors.appearance(value) ?: "appearance"
        return TypeGuess(type, 0.85f, "Declares itself: $named")
    }

    /**
     * The transmit power a beacon states, as power at the antenna. iBeacon publishes its expected
     * signal at 1 m, so 41 dB of first-meter loss is added back.
     */
    fun calibratedTx(ad: ParsedAdvertisement): Int? {
        ad.manufacturerData.firstOrNull { it.companyId == APPLE }?.let { apple ->
            appleRecords(apple.payload).firstOrNull { it.type == 0x02 && it.data.size == 21 }?.let {
                return it.data[20].toInt() + 41
            }
        }
        val eddystone = ad.serviceData[uuid16(EDDYSTONE)]
        if (eddystone != null && eddystone.size >= 2 && eddystone[0].toInt() and 0xFF in intArrayOf(0x00, 0x10, 0x30)) {
            return eddystone[1].toInt()
        }
        return null
    }

    fun decode(ad: ParsedAdvertisement, vendors: VendorData): AdDecode {
        val sections = ArrayList<FactSection>()
        val guesses = ArrayList<TypeGuess>()
        var tracker: TrackerInfo? = null

        ad.manufacturerData.firstOrNull { it.companyId == APPLE }?.let { apple ->
            val result = decodeApple(apple.payload)
            sections += result.sections
            guesses += result.guesses
            tracker = tracker ?: result.tracker
        }
        ad.manufacturerData.firstOrNull { it.companyId == MICROSOFT }?.let { microsoft ->
            val result = decodeMicrosoft(microsoft.payload)
            sections += result.sections
            guesses += result.guesses
        }
        ad.serviceData[uuid16(EDDYSTONE)]?.let { data ->
            val result = decodeEddystone(data)
            sections += result.sections
            tracker = tracker ?: result.tracker
            guesses += result.guesses
        }
        ad.serviceData[uuid16(FAST_PAIR)]?.let { data ->
            val discoverable = data.size == 3
            sections += FactSection(
                "Google Fast Pair",
                buildList {
                    add(Fact("State", if (discoverable) "Ready to pair" else "Not in pairing mode"))
                    if (discoverable) add(Fact("Model ID", data.toHex(), copyable = true))
                },
            )
            guesses += TypeGuess(DeviceType.EARBUDS, if (discoverable) 0.6f else 0.4f, "Fast Pair is mostly audio devices")
        }
        if (has(ad, SMARTTAG)) {
            tracker = tracker ?: TrackerInfo(TrackerKind.SMARTTAG, nearOwner = false)
            sections += trackerSection(TrackerKind.SMARTTAG, "Samsung SmartTag service")
            guesses += TypeGuess(DeviceType.TRACKER, 0.8f, "Samsung SmartTag service")
        }
        if (TILE.any { has(ad, it) }) {
            tracker = tracker ?: TrackerInfo(TrackerKind.TILE, nearOwner = false)
            sections += trackerSection(TrackerKind.TILE, "Tile service")
            guesses += TypeGuess(DeviceType.TRACKER, 0.85f, "Tile service")
        }
        if (CHIPOLO.any { has(ad, it) }) {
            tracker = tracker ?: TrackerInfo(TrackerKind.CHIPOLO, nearOwner = false)
            sections += trackerSection(TrackerKind.CHIPOLO, "Chipolo service")
            guesses += TypeGuess(DeviceType.TRACKER, 0.85f, "Chipolo service")
        }
        if (has(ad, DULT)) {
            tracker = tracker ?: TrackerInfo(TrackerKind.DULT, nearOwner = false)
            sections += trackerSection(TrackerKind.DULT, "Detecting Unwanted Location Trackers service")
            guesses += TypeGuess(DeviceType.TRACKER, 0.8f, "Unwanted-tracker alert format")
        }
        return AdDecode(sections, guesses, tracker)
    }

    private fun has(ad: ParsedAdvertisement, short: Int): Boolean {
        val uuid = uuid16(short)
        return uuid in ad.serviceUuids || ad.serviceData.containsKey(uuid)
    }

    private fun trackerSection(kind: TrackerKind, source: String) = FactSection(
        "Tracker",
        listOf(Fact("Format", kind.label), Fact("Identified from", source)),
    )

    private class AppleRecord(val type: Int, val data: ByteArray)

    private fun appleRecords(payload: ByteArray): List<AppleRecord> {
        val records = ArrayList<AppleRecord>()
        var at = 0
        while (at + 2 <= payload.size) {
            val type = payload[at].toInt() and 0xFF
            val length = payload[at + 1].toInt() and 0x1F
            val end = at + 2 + length
            if (end > payload.size) break
            records += AppleRecord(type, payload.copyOfRange(at + 2, end))
            at = end
        }
        return records
    }

    private fun decodeApple(payload: ByteArray): AdDecode {
        val facts = ArrayList<Fact>()
        val sections = ArrayList<FactSection>()
        val guesses = ArrayList<TypeGuess>()
        var tracker: TrackerInfo? = null

        for (record in appleRecords(payload)) {
            when (record.type) {
                0x02 -> if (record.data.size == 21) {
                    sections += FactSection(
                        "iBeacon",
                        listOf(
                            Fact("UUID", formatUuid(record.data.copyOfRange(0, 16)), copyable = true),
                            Fact("Major", bigEndian(record.data, 16).toString()),
                            Fact("Minor", bigEndian(record.data, 18).toString()),
                            Fact("Signal at 1 m", "${record.data[20].toInt()} dBm"),
                        ),
                    )
                }
                0x03 -> {
                    facts += Fact("Broadcasting", "AirPrint")
                    guesses += TypeGuess(DeviceType.PRINTER, 0.75f, "Apple AirPrint")
                }
                0x05 -> facts += Fact("Broadcasting", "AirDrop")
                0x06 -> facts += Fact("Broadcasting", "HomeKit")
                0x07 -> if (record.data.size >= 3) {
                    val model = bigEndian(record.data, 1)
                    val name = AIRPODS_MODELS[model]
                    facts += Fact("Audio model", name ?: "AirPods or Beats (0x%04X)".format(model))
                    guesses += TypeGuess(DeviceType.EARBUDS, if (name != null) 0.85f else 0.7f, "Apple audio pairing broadcast")
                }
                0x09 -> {
                    facts += Fact("Broadcasting", "AirPlay target")
                    guesses += TypeGuess(DeviceType.TV, 0.5f, "AirPlay target")
                }
                0x0B -> {
                    facts += Fact("Broadcasting", "Watch connection")
                    guesses += TypeGuess(DeviceType.WATCH, 0.65f, "Apple Watch broadcast")
                }
                0x0C -> {
                    facts += Fact("Broadcasting", "Handoff")
                    guesses += TypeGuess(DeviceType.PHONE, 0.35f, "Apple Handoff (iPhone, iPad or Mac)")
                }
                0x0E -> {
                    facts += Fact("Broadcasting", "Hotspot source")
                    guesses += TypeGuess(DeviceType.PHONE, 0.6f, "Apple hotspot broadcast")
                }
                0x0F -> facts += Fact("Broadcasting", "Nearby Action")
                0x10 -> {
                    facts += Fact("Broadcasting", "Nearby Info")
                    guesses += TypeGuess(DeviceType.PHONE, 0.35f, "Apple Nearby Info (iPhone, iPad or Mac)")
                }
                0x12 -> if (record.data.isNotEmpty()) {
                    val nearOwner = record.data.size <= 2
                    val subtype = (record.data[0].toInt() ushr 4) and 0x03
                    val kind = if (subtype == 1) TrackerKind.AIRTAG else TrackerKind.FIND_MY
                    tracker = TrackerInfo(kind, nearOwner)
                    sections += FactSection(
                        "Apple Find My",
                        listOf(
                            Fact("Looks like", kind.label),
                            Fact("Owner", if (nearOwner) "Nearby" else "Away from this device"),
                        ),
                    )
                    guesses += TypeGuess(
                        DeviceType.TRACKER,
                        if (kind == TrackerKind.AIRTAG) 0.8f else 0.45f,
                        "Find My broadcast",
                    )
                }
            }
        }
        if (facts.isNotEmpty()) sections.add(0, FactSection("Apple Continuity", facts))
        return AdDecode(sections, guesses, tracker)
    }

    private fun decodeMicrosoft(payload: ByteArray): AdDecode {
        if (payload.isEmpty()) return AdDecode(emptyList(), emptyList(), null)
        return when (payload[0].toInt() and 0xFF) {
            0x01 -> {
                val device = if (payload.size >= 2) CDP_DEVICES[payload[1].toInt() and 0x3F] else null
                AdDecode(
                    listOf(
                        FactSection(
                            "Microsoft Connected Devices",
                            listOf(Fact("Device", device?.first ?: "Unspecified")),
                        ),
                    ),
                    listOfNotNull(
                        device?.takeIf { it.second != DeviceType.UNKNOWN }
                            ?.let { TypeGuess(it.second, 0.65f, "Microsoft device broadcast: ${it.first}") },
                    ),
                    null,
                )
            }
            0x03 -> AdDecode(
                listOf(FactSection("Microsoft Swift Pair", listOf(Fact("State", "Ready to pair")))),
                emptyList(),
                null,
            )
            else -> AdDecode(emptyList(), emptyList(), null)
        }
    }

    private fun decodeEddystone(data: ByteArray): AdDecode {
        if (data.isEmpty()) return AdDecode(emptyList(), emptyList(), null)
        val facts = ArrayList<Fact>()
        var tracker: TrackerInfo? = null
        val guesses = ArrayList<TypeGuess>()
        when (val frame = data[0].toInt() and 0xFF) {
            0x00 -> if (data.size >= 18) {
                facts += Fact("Frame", "UID")
                facts += Fact("Namespace", data.copyOfRange(2, 12).toHex(), copyable = true)
                facts += Fact("Instance", data.copyOfRange(12, 18).toHex(), copyable = true)
                facts += Fact("Power at 0 m", "${data[1].toInt()} dBm")
            }
            0x10 -> if (data.size >= 3) {
                facts += Fact("Frame", "URL")
                facts += Fact("URL", decodeUrl(data), copyable = true)
                facts += Fact("Power at 0 m", "${data[1].toInt()} dBm")
            }
            0x20 -> if (data.size >= 14) {
                facts += Fact("Frame", "Telemetry")
                val millivolts = bigEndian(data, 2)
                if (millivolts != 0) facts += Fact("Battery", String.format(Locale.US, "%.2f V", millivolts / 1000f))
                if (bigEndian(data, 4) != 0x8000) {
                    val celsius = ((data[4].toInt() shl 8) or (data[5].toInt() and 0xFF)) / 256f
                    facts += Fact("Temperature", String.format(Locale.US, "%.1f °C", celsius))
                }
            }
            0x30 -> if (data.size >= 10) {
                facts += Fact("Frame", "Ephemeral ID")
                facts += Fact("Ephemeral ID", data.copyOfRange(2, 10).toHex())
            }
            0x40, 0x41 -> {
                facts += Fact("Frame", "Find Hub network")
                tracker = TrackerInfo(TrackerKind.FIND_HUB, nearOwner = false)
                guesses += TypeGuess(
                    DeviceType.TRACKER,
                    if (frame == 0x41) 0.85f else 0.7f,
                    "Google Find Hub broadcast",
                )
            }
        }
        val sections = if (facts.isEmpty()) emptyList() else listOf(FactSection("Eddystone", facts))
        return AdDecode(sections, guesses, tracker)
    }

    private fun decodeUrl(data: ByteArray): String = buildString {
        val scheme = data[2].toInt() and 0xFF
        if (scheme < URL_SCHEMES.size) append(URL_SCHEMES[scheme])
        for (i in 3 until data.size) {
            val value = data[i].toInt() and 0xFF
            when {
                value < URL_ENDINGS.size -> append(URL_ENDINGS[value])
                value in 0x21..0x7E -> append(value.toChar())
            }
        }
    }

    private fun formatUuid(bytes: ByteArray): String {
        val hex = bytes.toHex().lowercase()
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20)}"
    }

    private fun bigEndian(data: ByteArray, at: Int): Int =
        ((data[at].toInt() and 0xFF) shl 8) or (data[at + 1].toInt() and 0xFF)
}
