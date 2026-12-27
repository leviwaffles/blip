package com.blip.decode

import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.model.Fact
import com.blip.model.FactSection
import com.blip.model.TrackerInfo
import com.blip.model.TypeGuess
import com.blip.scan.Observation
import com.blip.scan.toHex

data class DecodedDevice(
    val vendor: String?,
    val guess: TypeGuess?,
    val tracker: TrackerInfo?,
    val sections: List<FactSection>,
)

/** Turns one observation into the labeled sections shown on the detail sheet. */
object DeviceDecoder {
    fun decode(observation: Observation, vendors: VendorData): DecodedDevice = when (observation.source) {
        DeviceSource.BLE -> decodeBle(observation, vendors)
        DeviceSource.CLASSIC -> decodeClassic(observation, vendors)
        DeviceSource.WIFI_AP -> decodeWifi(observation, vendors)
        // These scanners build their own sections from the system APIs they read.
        else -> DecodedDevice(null, observation.guess, null, observation.sections.orEmpty())
    }

    private fun decodeBle(o: Observation, vendors: VendorData): DecodedDevice {
        val ad = o.ad
        val decoded = ad?.let { AdDecoders.decode(it, vendors) }
        val addressVendor = o.address?.takeUnless { o.addressKind.isRandomLike }?.let(vendors::vendorFor)
        val companies = ad?.manufacturerData.orEmpty().map {
            vendors.company(it.companyId) ?: "Unknown (0x%04X)".format(it.companyId)
        }.distinct()

        val bluetooth = buildList {
            o.address?.let { add(Fact("Address", it, copyable = true)) }
            add(Fact("Address type", o.addressKind.label))
            addressVendor?.let { add(Fact("Vendor", it)) }
            if (companies.isNotEmpty()) add(Fact("Manufacturer", companies.joinToString(", ")))
            ad?.appearance?.let { add(Fact("Appearance", vendors.appearance(it) ?: "0x%04X".format(it))) }
            o.txPower?.let { add(Fact("TX power", "$it dBm")) }
            o.raw["connectable"]?.let { add(Fact("Connectable", yesNo(it))) }
            o.raw["primary_phy"]?.let { primary ->
                add(Fact("PHY", listOfNotNull(primary, o.raw["secondary_phy"]).joinToString(" + ")))
            }
            o.raw["legacy"]?.let { add(Fact("Advertising", if (it == "true") "Legacy" else "Extended")) }
        }
        val sections = ArrayList<FactSection>()
        sections += FactSection("Bluetooth", bluetooth)
        decoded?.sections?.let(sections::addAll)

        val services = ad?.serviceUuids.orEmpty().map { uuid ->
            val short = shortUuid(uuid)
            Fact(vendors.service(uuid) ?: "Unknown service", short ?: uuid, copyable = short == null)
        }
        if (services.isNotEmpty()) sections += FactSection("Services", services)

        val payloads = buildList {
            ad?.manufacturerData.orEmpty().forEach {
                add(Fact(vendors.company(it.companyId) ?: "0x%04X".format(it.companyId), it.payload.toHex(), copyable = true))
            }
            ad?.serviceData.orEmpty().forEach { (uuid, data) ->
                add(Fact(vendors.service(uuid) ?: shortUuid(uuid) ?: uuid, data.toHex(), copyable = true))
            }
        }
        if (payloads.isNotEmpty()) sections += FactSection("Broadcast data", payloads)
        o.raw["adv_hex"]?.let {
            sections += FactSection("Raw advertisement", listOf(Fact("Hex", it, copyable = true)))
        }

        val guess = (
            decoded?.guesses.orEmpty() +
                listOfNotNull(
                    AdDecoders.guessFromAppearance(ad?.appearance, vendors),
                    AdDecoders.guessFromName(o.name),
                )
            ).maxByOrNull { it.confidence }
        return DecodedDevice(addressVendor ?: companies.firstOrNull(), guess, decoded?.tracker, sections)
    }

    private fun decodeClassic(o: Observation, vendors: VendorData): DecodedDevice {
        val vendor = o.address?.let(vendors::vendorFor)
        val facts = buildList {
            o.address?.let { add(Fact("Address", it, copyable = true)) }
            add(Fact("Address type", o.addressKind.label))
            vendor?.let { add(Fact("Vendor", it)) }
            o.raw["bluetooth_type"]?.let { add(Fact("Radio", it)) }
            o.raw["device_class"]?.let { add(Fact("Device class", it)) }
            o.raw["bonded"]?.let { add(Fact("Paired with this phone", yesNo(it))) }
        }
        val guess = o.type?.takeIf { it != DeviceType.UNKNOWN }
            ?.let { TypeGuess(it, 0.75f, "Bluetooth device class") }
            ?: AdDecoders.guessFromName(o.name)
        return DecodedDevice(vendor, guess, null, listOf(FactSection("Bluetooth", facts)))
    }

    private fun decodeWifi(o: Observation, vendors: VendorData): DecodedDevice {
        val vendor = o.address?.let(vendors::vendorFor)
        val frequency = o.raw["frequency_mhz"]?.toIntOrNull()
        val facts = buildList {
            o.raw["ssid"]?.let { add(Fact("SSID", it, copyable = it != "(hidden)")) }
            o.address?.let { add(Fact("BSSID", it, copyable = true)) }
            add(Fact("Address type", o.addressKind.label))
            vendor?.let { add(Fact("Vendor", it)) }
            o.raw["band"]?.let { add(Fact("Band", it)) }
            frequency?.let { mhz -> wifiChannel(mhz)?.let { add(Fact("Channel", "$it ($mhz MHz)")) } }
            o.raw["channel_width"]?.let { add(Fact("Width", it)) }
            o.raw["standard"]?.let { add(Fact("Standard", it)) }
            o.raw["capabilities"]?.let { add(Fact("Security", wifiSecurity(it))) }
            o.raw["rtt_capable"]?.let { add(Fact("RTT capable", yesNo(it))) }
            o.raw["connected"]?.let { add(Fact("Your network", yesNo(it))) }
        }
        return DecodedDevice(
            vendor,
            TypeGuess(DeviceType.ROUTER, 0.7f, "Wi-Fi access point"),
            null,
            listOf(FactSection("Wi-Fi", facts)),
        )
    }

    fun wifiChannel(mhz: Int): Int? = when (mhz) {
        2484 -> 14
        in 2412..2472 -> (mhz - 2407) / 5
        5935 -> 2
        in 5955..7115 -> (mhz - 5950) / 5
        in 5160..5895 -> (mhz - 5000) / 5
        else -> null
    }

    fun wifiSecurity(capabilities: String): String {
        val flags = capabilities.uppercase()
        val kinds = buildList {
            if ("SAE" in flags) add("WPA3")
            if ("OWE" in flags) add("Enhanced Open")
            if ("EAP" in flags) add("Enterprise")
            if ("RSN-PSK" in flags || "WPA2-PSK" in flags) add("WPA2")
            if ("[WPA-PSK" in flags) add("WPA")
            if ("WEP" in flags) add("WEP")
        }
        return if (kinds.isEmpty()) "Open" else kinds.joinToString(" / ")
    }

    private fun yesNo(value: String) = if (value == "true") "Yes" else "No"

    private fun shortUuid(uuid: String): String? =
        if (uuid.length == 36 && uuid.startsWith("0000") && uuid.endsWith("-0000-1000-8000-00805f9b34fb")) {
            "0x" + uuid.substring(4, 8).uppercase()
        } else {
            null
        }
}
