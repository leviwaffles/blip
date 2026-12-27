package com.blip.scan

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import androidx.core.content.IntentCompat
import com.blip.data.ScanIntensity
import com.blip.model.AddressKind
import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.model.DistanceEstimate
import com.blip.model.Fact
import com.blip.model.FactSection
import com.blip.model.TypeGuess
import com.blip.system.ScanSource
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.map

/** Decodes the common NDEF record types. Pure, so it can be tested without a tag. */
object NdefDecoder {
    private val URI_PREFIXES = arrayOf(
        "", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:",
        "ftp://anonymous:anonymous@", "ftp://ftp.", "ftps://", "sftp://", "smb://", "nfs://", "ftp://",
        "dav://", "news:", "telnet://", "imap:", "rtsp://", "urn:", "pop:", "sip:", "sips:", "tftp:",
        "btspp://", "btl2cap://", "btgoep://", "tcpobex://", "irdaobex://", "file://", "urn:epc:id:",
        "urn:epc:tag:", "urn:epc:pat:", "urn:epc:raw:", "urn:epc:", "urn:nfc:",
    )

    fun decode(tnf: Int, type: ByteArray, payload: ByteArray): Pair<String, String> {
        val typeText = String(type, Charsets.US_ASCII)
        return when {
            tnf == 1 && typeText == "T" && payload.isNotEmpty() -> {
                val status = payload[0].toInt() and 0xFF
                val languageLength = status and 0x3F
                val charset = if (status and 0x80 != 0) Charsets.UTF_16 else Charsets.UTF_8
                val start = 1 + languageLength
                "Text" to if (start <= payload.size) String(payload, start, payload.size - start, charset) else ""
            }
            tnf == 1 && typeText == "U" && payload.isNotEmpty() -> {
                val prefix = URI_PREFIXES.getOrElse(payload[0].toInt() and 0xFF) { "" }
                "Link" to prefix + String(payload, 1, payload.size - 1, Charsets.UTF_8)
            }
            tnf == 2 -> "Data ($typeText)" to payload.toHex()
            tnf == 3 -> "Link" to String(type, Charsets.UTF_8)
            tnf == 4 -> "External ($typeText)" to payload.toHex()
            else -> "Record" to payload.toHex()
        }
    }
}

/**
 * Shows a tag or card when it is tapped. Only the ID and any NDEF message Android already read are
 * used: the app sends no commands to the tag. Foreground dispatch leaves tap-to-pay working.
 */
class NfcScanner(context: Context) : Scanner {
    private val adapter = NfcAdapter.getDefaultAdapter(context.applicationContext)
    private val tags = MutableSharedFlow<Tag>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override val source = ScanSource.NFC

    override fun observe(intensity: ScanIntensity): Flow<Observation> =
        tags.map { it.toObservation(System.currentTimeMillis()) }

    fun enable(activity: Activity) {
        val nfc = adapter ?: return
        val intent = Intent(activity, activity.javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            activity, 0, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching { nfc.enableForegroundDispatch(activity, pending, null, null) }
    }

    fun disable(activity: Activity) {
        runCatching { adapter?.disableForegroundDispatch(activity) }
    }

    fun onNewIntent(intent: Intent) {
        IntentCompat.getParcelableExtra(intent, NfcAdapter.EXTRA_TAG, Tag::class.java)?.let(tags::tryEmit)
    }

    private fun Tag.toObservation(timeMs: Long): Observation {
        val uid = id?.toHex().orEmpty()
        val technologies = techList.map { it.substringAfterLast('.') }
        val ndef = Ndef.get(this)
        val message: NdefMessage? = ndef?.cachedNdefMessage
        val records = message?.records.orEmpty().map {
            NdefDecoder.decode(it.tnf.toInt(), it.type, it.payload)
        }
        val sections = buildList {
            add(
                FactSection(
                    "NFC",
                    buildList {
                        if (uid.isNotEmpty()) add(Fact("ID", uid, copyable = true))
                        add(Fact("Technologies", technologies.joinToString(", ")))
                        ndef?.type?.let { add(Fact("NDEF type", it)) }
                        ndef?.let { add(Fact("Capacity", "${it.maxSize} bytes")) }
                        ndef?.let { add(Fact("Writable", if (it.isWritable) "Yes" else "No")) }
                    },
                ),
            )
            if (records.isNotEmpty()) {
                add(
                    FactSection(
                        "NDEF contents",
                        records.map { (label, value) -> Fact(label, value.take(MAX_RECORD_TEXT), copyable = true) },
                    ),
                )
            }
        }
        return Observation(
            id = "nfc:$uid",
            source = DeviceSource.NFC,
            name = "NFC tag ${uid.takeLast(6)}",
            type = DeviceType.NFC_TAG,
            address = uid.takeIf { it.isNotEmpty() },
            addressKind = AddressKind.UNKNOWN,
            rssi = null,
            timeMs = timeMs,
            raw = mapOf("technologies" to technologies.joinToString(",")),
            // NFC only works within a few centimeters, so contact is effectively a measurement.
            distance = DistanceEstimate(0.1f, 0f, 0.1f, 0.9f, measured = true),
            guess = TypeGuess(DeviceType.NFC_TAG, 1f, "Tapped on this phone"),
            sections = sections,
        )
    }

    private companion object {
        const val MAX_RECORD_TEXT = 1_024
    }
}
