package com.blip.scan

data class AdStructure(val type: Int, val data: ByteArray)

data class ManufacturerData(val companyId: Int, val payload: ByteArray)

data class ParsedAdvertisement(
    val flags: Int? = null,
    val localName: String? = null,
    val nameIsShortened: Boolean = false,
    val txPower: Int? = null,
    val appearance: Int? = null,
    val serviceUuids: List<String> = emptyList(),
    val serviceData: Map<String, ByteArray> = emptyMap(),
    val manufacturerData: List<ManufacturerData> = emptyList(),
    val structures: List<AdStructure> = emptyList(),
)

fun ByteArray.toHex(): String = buildString(size * 2) {
    for (byte in this@toHex) {
        val value = byte.toInt() and 0xFF
        append(HEX[value ushr 4])
        append(HEX[value and 0x0F])
    }
}

private const val HEX = "0123456789ABCDEF"

/** Parses raw BLE advertising data (a sequence of length-type-value structures). */
object AdvertisementParser {
    private const val BASE_UUID_SUFFIX = "-0000-1000-8000-00805f9b34fb"

    fun parse(bytes: ByteArray): ParsedAdvertisement {
        var flags: Int? = null
        var name: String? = null
        var shortened = false
        var txPower: Int? = null
        var appearance: Int? = null
        val uuids = LinkedHashSet<String>()
        val serviceData = LinkedHashMap<String, ByteArray>()
        val manufacturer = ArrayList<ManufacturerData>()
        val structures = ArrayList<AdStructure>()

        var offset = 0
        while (offset < bytes.size) {
            val length = bytes[offset].toInt() and 0xFF
            if (length == 0 || offset + length >= bytes.size) break
            val type = bytes[offset + 1].toInt() and 0xFF
            val data = bytes.copyOfRange(offset + 2, offset + 1 + length)
            structures += AdStructure(type, data)

            when (type) {
                0x01 -> if (data.isNotEmpty()) flags = data[0].toInt() and 0xFF
                0x02, 0x03 -> chunks(data, 2).forEach { uuids += uuid16(it) }
                0x04, 0x05 -> chunks(data, 4).forEach { uuids += uuid32(it) }
                0x06, 0x07 -> chunks(data, 16).forEach { uuids += uuid128(it) }
                0x08 -> if (name == null) {
                    name = text(data)
                    shortened = true
                }
                0x09 -> {
                    name = text(data)
                    shortened = false
                }
                0x0A -> if (data.isNotEmpty()) txPower = data[0].toInt()
                0x16 -> if (data.size >= 2) {
                    serviceData[uuid16(data.copyOfRange(0, 2))] = data.copyOfRange(2, data.size)
                }
                0x19 -> if (data.size >= 2) appearance = littleEndian16(data, 0)
                0x20 -> if (data.size >= 4) {
                    serviceData[uuid32(data.copyOfRange(0, 4))] = data.copyOfRange(4, data.size)
                }
                0x21 -> if (data.size >= 16) {
                    serviceData[uuid128(data.copyOfRange(0, 16))] = data.copyOfRange(16, data.size)
                }
                0xFF -> if (data.size >= 2) {
                    manufacturer += ManufacturerData(littleEndian16(data, 0), data.copyOfRange(2, data.size))
                }
            }
            offset += length + 1
        }

        return ParsedAdvertisement(
            flags = flags,
            localName = name?.takeIf { it.isNotBlank() },
            nameIsShortened = shortened,
            txPower = txPower,
            appearance = appearance,
            serviceUuids = uuids.toList(),
            serviceData = serviceData,
            manufacturerData = manufacturer,
            structures = structures,
        )
    }

    private fun chunks(data: ByteArray, size: Int): List<ByteArray> =
        (0 until data.size / size).map { data.copyOfRange(it * size, (it + 1) * size) }

    private fun littleEndian16(data: ByteArray, at: Int): Int =
        (data[at].toInt() and 0xFF) or ((data[at + 1].toInt() and 0xFF) shl 8)

    private fun text(data: ByteArray): String =
        String(data, Charsets.UTF_8).trimEnd('\u0000').trim()

    private fun uuid16(le: ByteArray): String =
        "0000" + le.reversedArray().toHex().lowercase() + BASE_UUID_SUFFIX

    private fun uuid32(le: ByteArray): String =
        le.reversedArray().toHex().lowercase() + BASE_UUID_SUFFIX

    private fun uuid128(le: ByteArray): String {
        val hex = le.reversedArray().toHex().lowercase()
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20)}"
    }
}
