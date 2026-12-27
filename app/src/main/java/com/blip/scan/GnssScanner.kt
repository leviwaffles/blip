package com.blip.scan

import android.annotation.SuppressLint
import android.content.Context
import android.location.GnssStatus
import android.location.LocationListener
import android.location.LocationManager
import com.blip.data.ScanIntensity
import com.blip.model.AddressKind
import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.model.DirectionEstimate
import com.blip.model.Fact
import com.blip.model.FactSection
import com.blip.model.TypeGuess
import com.blip.system.ScanSource
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Reports GNSS satellites being received. These have a real azimuth and elevation. */
@SuppressLint("MissingPermission")
class GnssScanner(context: Context, private val diagnostics: ScanDiagnostics) : Scanner {
    private val location = context.applicationContext.getSystemService(LocationManager::class.java)

    override val source = ScanSource.GNSS

    private class Signal(
        val constellation: Int,
        val svid: Int,
        var cn0: Float,
        val elevation: Float,
        val azimuth: Float,
        var usedInFix: Boolean,
        val bands: MutableSet<String>,
    )

    override fun observe(intensity: ScanIntensity): Flow<Observation> = callbackFlow {
        val manager = location
        if (manager == null || !manager.allProviders.contains(LocationManager.GPS_PROVIDER)) {
            close()
            return@callbackFlow
        }
        val executor = Executors.newSingleThreadExecutor()
        val minGapMs = when (intensity) {
            ScanIntensity.BATTERY_SAVER -> 15_000L
            ScanIntensity.BALANCED -> 2_000L
            ScanIntensity.MAX -> 1_000L
        }
        var lastEmit = 0L
        val callback = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                val now = System.currentTimeMillis()
                if (now - lastEmit < minGapMs) return
                lastEmit = now
                satellites(status).forEach { trySend(it.toObservation(now)) }
            }
        }
        // Satellite status only flows while the GNSS engine is on, which needs a location request.
        val listener = LocationListener { }
        try {
            manager.registerGnssStatusCallback(executor, callback)
            manager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, maxOf(minGapMs, 1_000L), 0f, executor, listener,
            )
            diagnostics.clear(source)
        } catch (_: RuntimeException) {
            diagnostics.fail(source, "Satellite data is unavailable.")
        }
        awaitClose {
            runCatching { manager.removeUpdates(listener) }
            runCatching { manager.unregisterGnssStatusCallback(callback) }
            executor.shutdown()
        }
    }.buffer(256, BufferOverflow.DROP_OLDEST)

    /** A satellite can appear once per frequency. Those become one entry with its best signal. */
    private fun satellites(status: GnssStatus): Collection<Signal> {
        val merged = LinkedHashMap<Long, Signal>()
        for (i in 0 until status.satelliteCount) {
            val cn0 = status.getCn0DbHz(i)
            if (cn0 <= 0f) continue
            val constellation = status.getConstellationType(i)
            val svid = status.getSvid(i)
            val key = constellation.toLong() shl 32 or svid.toLong()
            val band = if (status.hasCarrierFrequencyHz(i)) GnssInfo.band(status.getCarrierFrequencyHz(i)) else null
            val existing = merged[key]
            if (existing == null) {
                merged[key] = Signal(
                    constellation, svid, cn0, status.getElevationDegrees(i), status.getAzimuthDegrees(i),
                    status.usedInFix(i), listOfNotNull(band).toMutableSet(),
                )
            } else {
                existing.cn0 = maxOf(existing.cn0, cn0)
                existing.usedInFix = existing.usedInFix || status.usedInFix(i)
                band?.let(existing.bands::add)
            }
        }
        return merged.values
    }

    private fun Signal.toObservation(timeMs: Long): Observation {
        val name = GnssInfo.constellation(constellation)
        val signal = String.format(Locale.US, "%.1f dB-Hz", cn0)
        return Observation(
            id = "gnss:$constellation:$svid",
            source = DeviceSource.GNSS,
            name = "$name $svid",
            type = DeviceType.SATELLITE,
            address = null,
            addressKind = AddressKind.UNKNOWN,
            rssi = null,
            timeMs = timeMs,
            raw = mapOf(
                "constellation" to name,
                "svid" to svid.toString(),
                "elevation" to elevation.toString(),
                "azimuth" to azimuth.toString(),
                "cn0" to cn0.toString(),
                "used_in_fix" to usedInFix.toString(),
            ),
            direction = DirectionEstimate(azimuth, 0.95f),
            guess = TypeGuess(DeviceType.SATELLITE, 1f, "Reported by the GNSS receiver"),
            sections = listOf(
                FactSection(
                    "Satellite",
                    buildList {
                        add(Fact("Constellation", name))
                        add(Fact("SVID", svid.toString()))
                        add(Fact("Azimuth", "${azimuth.roundToInt()}° from north"))
                        add(Fact("Elevation", "${elevation.roundToInt()}° above horizon"))
                        add(Fact("Signal (C/N0)", signal))
                        if (bands.isNotEmpty()) add(Fact("Bands", bands.joinToString(", ")))
                        add(Fact("Used in fix", if (usedInFix) "Yes" else "No"))
                    },
                ),
            ),
        )
    }
}

object GnssInfo {
    fun constellation(type: Int): String = when (type) {
        GnssStatus.CONSTELLATION_GPS -> "GPS"
        GnssStatus.CONSTELLATION_GLONASS -> "GLONASS"
        GnssStatus.CONSTELLATION_GALILEO -> "Galileo"
        GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou"
        GnssStatus.CONSTELLATION_QZSS -> "QZSS"
        GnssStatus.CONSTELLATION_SBAS -> "SBAS"
        GnssStatus.CONSTELLATION_IRNSS -> "NavIC"
        else -> "Satellite"
    }

    fun band(hertz: Float): String {
        val mhz = hertz / 1_000_000f
        return when {
            mhz in 1559f..1610f -> "L1"
            mhz in 1160f..1190f -> "L5"
            mhz in 1195f..1215f -> "E5b"
            mhz in 1215f..1260f -> "L2"
            mhz in 1260f..1300f -> "E6"
            else -> "${mhz.roundToInt()} MHz"
        }
    }
}
