package com.blip.scan

import android.annotation.SuppressLint
import android.content.Context
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrengthNr
import android.telephony.TelephonyManager
import com.blip.data.ScanIntensity
import com.blip.model.AddressKind
import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.model.DistanceEstimate
import com.blip.model.Fact
import com.blip.model.FactSection
import com.blip.model.TypeGuess
import com.blip.system.ScanSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/** Timing advance to coarse distance. One step is a fixed amount of signal travel. */
object CellMath {
    const val LTE_METERS_PER_STEP = 78.12f
    const val GSM_METERS_PER_STEP = 553.5f

    fun distance(steps: Int, metersPerStep: Float): DistanceEstimate {
        val meters = (steps * metersPerStep).coerceAtLeast(metersPerStep / 2f)
        return DistanceEstimate(
            meters = meters,
            lowMeters = ((steps - 0.5f) * metersPerStep).coerceAtLeast(0f),
            highMeters = (steps + 0.5f) * metersPerStep,
            confidence = 0.5f,
            measured = true,
        )
    }
}

/** Reads the serving and neighbor cells the modem already knows about. */
@SuppressLint("MissingPermission")
class CellScanner(context: Context) : Scanner {
    private val telephony = context.applicationContext.getSystemService(TelephonyManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()

    override val source = ScanSource.CELL

    private class Reading(
        val technology: String,
        val key: String,
        val serving: Boolean,
        val operator: String?,
        val band: String?,
        val channelLabel: String,
        val channel: Int?,
        val physicalId: Pair<String, Int>?,
        val cellId: String?,
        val areaCode: Int?,
        val dbm: Int?,
        val quality: List<Fact>,
        val distance: DistanceEstimate?,
    )

    override fun observe(intensity: ScanIntensity): Flow<Observation> = flow {
        val manager = telephony ?: return@flow
        val intervalMs = when (intensity) {
            ScanIntensity.BATTERY_SAVER -> 60_000L
            ScanIntensity.BALANCED -> 15_000L
            ScanIntensity.MAX -> 8_000L
        }
        while (currentCoroutineContext().isActive) {
            val cells = refreshed(manager) ?: runCatching { manager.allCellInfo }.getOrNull().orEmpty()
            val now = System.currentTimeMillis()
            cells.mapNotNull(::read).distinctBy { it.key }.forEach { emit(it.toObservation(now)) }
            delay(intervalMs)
        }
    }

    private suspend fun refreshed(manager: TelephonyManager): List<CellInfo>? =
        withTimeoutOrNull(REFRESH_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                try {
                    manager.requestCellInfoUpdate(
                        executor,
                        object : TelephonyManager.CellInfoCallback() {
                            override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                                if (continuation.isActive) continuation.resume(cellInfo)
                            }

                            override fun onError(errorCode: Int, detail: Throwable?) {
                                if (continuation.isActive) continuation.resume(null)
                            }
                        },
                    )
                } catch (_: RuntimeException) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }

    private fun Int.known(): Int? = takeIf { it != CellInfo.UNAVAILABLE }

    private fun Long.known(): Long? = takeIf { it != CellInfo.UNAVAILABLE_LONG }

    private fun read(info: CellInfo): Reading? = when (info) {
        is CellInfoLte -> {
            val id = info.cellIdentity
            val signal = info.cellSignalStrength
            val pci = id.pci.known()
            val channel = id.earfcn.known()
            val cell = id.ci.known()
            val network = network(id.mccString, id.mncString)
            Reading(
                technology = "LTE",
                key = if (cell != null) "lte:$network:$cell" else "lte:$pci:$channel",
                serving = info.isRegistered,
                operator = id.operatorAlphaLong?.toString(),
                band = id.bands.firstOrNull()?.let { "B$it" },
                channelLabel = "EARFCN",
                channel = channel,
                physicalId = pci?.let { "PCI" to it },
                cellId = cell?.toString(),
                areaCode = id.tac.known(),
                dbm = signal.rsrp.known(),
                quality = buildList {
                    signal.rsrp.known()?.let { add(Fact("RSRP", "$it dBm")) }
                    signal.rsrq.known()?.let { add(Fact("RSRQ", "$it dB")) }
                    signal.rssnr.known()?.let { add(Fact("SINR", "$it dB")) }
                    signal.timingAdvance.known()?.let { add(Fact("Timing advance", it.toString())) }
                },
                distance = signal.timingAdvance.known()?.takeIf { it in 0..1282 }
                    ?.let { CellMath.distance(it, CellMath.LTE_METERS_PER_STEP) },
            )
        }
        is CellInfoNr -> {
            val id = info.cellIdentity as? CellIdentityNr
            val signal = info.cellSignalStrength as? CellSignalStrengthNr
            if (id == null || signal == null) {
                null
            } else {
                val pci = id.pci.known()
                val channel = id.nrarfcn.known()
                val cell = id.nci.known()
                val network = network(id.mccString, id.mncString)
                Reading(
                    technology = "5G",
                    key = if (cell != null) "nr:$network:$cell" else "nr:$pci:$channel",
                    serving = info.isRegistered,
                    operator = id.operatorAlphaLong?.toString(),
                    band = id.bands.firstOrNull()?.let { "n$it" },
                    channelLabel = "NR-ARFCN",
                    channel = channel,
                    physicalId = pci?.let { "PCI" to it },
                    cellId = cell?.toString(),
                    areaCode = id.tac.known(),
                    dbm = signal.ssRsrp.known(),
                    quality = buildList {
                        signal.ssRsrp.known()?.let { add(Fact("RSRP", "$it dBm")) }
                        signal.ssRsrq.known()?.let { add(Fact("RSRQ", "$it dB")) }
                        signal.ssSinr.known()?.let { add(Fact("SINR", "$it dB")) }
                    },
                    distance = null,
                )
            }
        }
        is CellInfoWcdma -> {
            val id = info.cellIdentity
            val cell = id.cid.known()
            val psc = id.psc.known()
            val channel = id.uarfcn.known()
            Reading(
                technology = "3G",
                key = if (cell != null) "wcdma:${network(id.mccString, id.mncString)}:$cell" else "wcdma:$psc:$channel",
                serving = info.isRegistered,
                operator = id.operatorAlphaLong?.toString(),
                band = null,
                channelLabel = "UARFCN",
                channel = channel,
                physicalId = psc?.let { "PSC" to it },
                cellId = cell?.toString(),
                areaCode = id.lac.known(),
                dbm = info.cellSignalStrength.dbm.known(),
                quality = listOfNotNull(info.cellSignalStrength.dbm.known()?.let { Fact("Signal", "$it dBm") }),
                distance = null,
            )
        }
        is CellInfoGsm -> {
            val id = info.cellIdentity
            val cell = id.cid.known()
            val channel = id.arfcn.known()
            val advance = info.cellSignalStrength.timingAdvance.known()
            Reading(
                technology = "2G",
                key = if (cell != null) "gsm:${network(id.mccString, id.mncString)}:$cell" else "gsm:${id.bsic}:$channel",
                serving = info.isRegistered,
                operator = id.operatorAlphaLong?.toString(),
                band = null,
                channelLabel = "ARFCN",
                channel = channel,
                physicalId = id.bsic.known()?.let { "BSIC" to it },
                cellId = cell?.toString(),
                areaCode = id.lac.known(),
                dbm = info.cellSignalStrength.dbm.known(),
                quality = buildList {
                    info.cellSignalStrength.dbm.known()?.let { add(Fact("Signal", "$it dBm")) }
                    advance?.let { add(Fact("Timing advance", it.toString())) }
                },
                distance = advance?.takeIf { it in 0..219 }?.let { CellMath.distance(it, CellMath.GSM_METERS_PER_STEP) },
            )
        }
        else -> null
    }

    private fun network(mcc: String?, mnc: String?): String = "${mcc.orEmpty()}-${mnc.orEmpty()}"

    private fun Reading.toObservation(timeMs: Long): Observation {
        val role = if (serving) "serving" else "neighbor"
        val title = listOfNotNull(operator?.let(LanParsing::cleanText), technology, band).joinToString(" ")
        val name = if (serving) title else "$technology $role" +
            (physicalId?.let { " ${it.first} ${it.second}" } ?: "") + (band?.let { " $it" } ?: "")
        return Observation(
            id = "cell:$key",
            source = DeviceSource.CELL,
            name = name,
            type = DeviceType.CELL_TOWER,
            address = null,
            addressKind = AddressKind.UNKNOWN,
            rssi = dbm,
            timeMs = timeMs,
            raw = buildMap {
                put("technology", technology)
                put("role", role)
                operator?.let { put("operator", it) }
                band?.let { put("band", it) }
                channel?.let { put(channelLabel.lowercase(), it.toString()) }
                physicalId?.let { put(it.first.lowercase(), it.second.toString()) }
                cellId?.let { put("cell_id", it) }
                quality.forEach { put(it.label.lowercase().replace(' ', '_'), it.value) }
            },
            distance = distance,
            guess = TypeGuess(DeviceType.CELL_TOWER, 0.95f, "Reported by the phone's modem"),
            sections = listOf(
                FactSection(
                    "Cell",
                    buildList {
                        add(Fact("Technology", technology))
                        add(Fact("Role", if (serving) "Serving cell" else "Neighbor cell"))
                        operator?.let(LanParsing::cleanText)?.let { add(Fact("Operator", it)) }
                        band?.let { add(Fact("Band", it)) }
                        channel?.let { add(Fact(channelLabel, it.toString())) }
                        physicalId?.let { add(Fact(it.first, it.second.toString())) }
                        cellId?.let { add(Fact("Cell ID", it, copyable = true)) }
                        areaCode?.let { add(Fact("Area code", it.toString())) }
                        addAll(quality)
                    },
                ),
            ),
        )
    }

    private companion object {
        const val REFRESH_TIMEOUT_MS = 4_000L
    }
}
