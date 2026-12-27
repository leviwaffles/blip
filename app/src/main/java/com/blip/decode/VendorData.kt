package com.blip.decode

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

/**
 * Offline lookups, bundled in assets/decoders by tools/build-decoder-data.mjs. The OUI table is
 * searched in place, so only names that are actually displayed get decoded into strings.
 */
class VendorData(
    private val oui: ByteBuffer?,
    private val companies: Map<Int, String>,
    private val uuids: Map<Int, String>,
    private val appearances: Map<Int, String>,
) {
    private class Section(val shift: Int, val count: Int, val keys: Int, val names: Int)

    private val sections: List<Section>
    private val offsetsBase = 12
    private val blobBase: Int

    init {
        val buffer = oui
        if (buffer == null || buffer.capacity() < 12 || buffer.getInt(0) != MAGIC) {
            sections = emptyList()
            blobBase = 0
        } else {
            val nameCount = buffer.getInt(4)
            val blobLength = buffer.getInt(8)
            blobBase = offsetsBase + (nameCount + 1) * 4
            var at = blobBase + blobLength
            // Longest prefixes first, so a specific assignment beats its parent block.
            val parsed = ArrayList<Section>(3)
            for (width in intArrayOf(24, 28, 36)) {
                val count = buffer.getInt(at)
                val keys = at + 4
                val names = keys + count * 8
                parsed.add(0, Section(48 - width, count, keys, names))
                at = names + count * 4
            }
            sections = parsed
        }
    }

    fun hasVendor(address: String): Boolean = nameIndex(address) >= 0

    /** The registered vendor, or null if unknown or the address is locally administered. */
    fun vendorFor(address: String): String? {
        val index = nameIndex(address)
        if (index < 0) return null
        val buffer = oui ?: return null
        val start = buffer.getInt(offsetsBase + index * 4)
        val end = buffer.getInt(offsetsBase + (index + 1) * 4)
        val bytes = ByteArray(end - start)
        for (i in bytes.indices) bytes[i] = buffer.get(blobBase + start + i)
        return String(bytes, Charsets.UTF_8)
    }

    fun company(id: Int): String? = companies[id]

    fun appearance(value: Int): String? = appearances[value] ?: appearances[value and 0xFFC0]

    /** The registered name of a 16-bit service UUID in its full 128-bit form. */
    fun service(uuid: String): String? {
        if (uuid.length != 36 || !uuid.startsWith("0000") || !uuid.endsWith(BASE_SUFFIX)) return null
        return uuid.substring(4, 8).toIntOrNull(16)?.let(uuids::get)
    }

    private fun nameIndex(address: String): Int {
        val buffer = oui ?: return -1
        val value = macValue(address) ?: return -1
        // Bit 1 of the first byte marks an address that was not assigned by a manufacturer.
        if ((value ushr 40) and 0x02L != 0L) return -1
        for (section in sections) {
            val wanted = value ushr section.shift
            var low = 0
            var high = section.count - 1
            while (low <= high) {
                val middle = (low + high) ushr 1
                val key = buffer.getLong(section.keys + middle * 8)
                when {
                    key < wanted -> low = middle + 1
                    key > wanted -> high = middle - 1
                    else -> return buffer.getInt(section.names + middle * 4)
                }
            }
        }
        return -1
    }

    private fun macValue(address: String): Long? {
        if (address.length != 17) return null
        var value = 0L
        for (i in 0 until 6) {
            val high = Character.digit(address[i * 3], 16)
            val low = Character.digit(address[i * 3 + 1], 16)
            if (high < 0 || low < 0) return null
            value = (value shl 8) or (high shl 4 or low).toLong()
        }
        return value
    }

    companion object {
        private const val MAGIC = 0x42_4F_55_49 // "BOUI"
        private const val BASE_SUFFIX = "-0000-1000-8000-00805f9b34fb"

        val EMPTY = VendorData(null, emptyMap(), emptyMap(), emptyMap())

        fun parse(ouiBytes: ByteArray, companies: String, uuids: String, appearance: String) = VendorData(
            oui = ByteBuffer.wrap(ouiBytes),
            companies = parseTable(companies),
            uuids = parseTable(uuids),
            appearances = parseTable(appearance),
        )

        private fun parseTable(text: String): Map<Int, String> {
            val result = HashMap<Int, String>()
            text.lineSequence().forEach { line ->
                val tab = line.indexOf('\t')
                if (tab > 0) line.substring(0, tab).toIntOrNull(16)?.let { result[it] = line.substring(tab + 1) }
            }
            return result
        }
    }
}

/** Loads the bundled tables once, off the main thread. */
class VendorStore(context: Context) {
    private val assets = context.applicationContext.assets
    private val mutex = Mutex()
    private var loaded = false

    @Volatile
    var current: VendorData = VendorData.EMPTY
        private set

    suspend fun ensureLoaded() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (loaded) return@withLock
            current = runCatching {
                VendorData.parse(
                    ouiBytes = assets.open("decoders/oui.bin").use { it.readBytes() },
                    companies = text("companies.tsv"),
                    uuids = text("uuids.tsv"),
                    appearance = text("appearance.tsv"),
                )
            }.getOrDefault(VendorData.EMPTY)
            loaded = true
        }
    }

    private fun text(name: String): String =
        assets.open("decoders/$name").bufferedReader().use { it.readText() }
}
