package com.blip.scan

import com.blip.data.ScanIntensity
import com.blip.model.AddressKind
import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.model.DirectionEstimate
import com.blip.model.DistanceEstimate
import com.blip.model.FactSection
import com.blip.model.TypeGuess
import com.blip.system.ScanSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** One reading of one device from one scanner. */
data class Observation(
    val id: String,
    val source: DeviceSource,
    val name: String?,
    val type: DeviceType?,
    val address: String?,
    val addressKind: AddressKind,
    /** Null for sources with no radio signal to report, such as IP-only network devices. */
    val rssi: Int?,
    /** Advertised transmit power in dBm, when the device states it. */
    val txPower: Int? = null,
    val frequencyMhz: Int? = null,
    val timeMs: Long,
    val raw: Map<String, String>,
    val fingerprint: AdFingerprint? = null,
    val ad: ParsedAdvertisement? = null,
    /** A real measurement or source-specific distance. Replaces the path-loss estimate. */
    val distance: DistanceEstimate? = null,
    val direction: DirectionEstimate? = null,
    val guess: TypeGuess? = null,
    val sections: List<FactSection>? = null,
    /** True when this only adds a ranging result to a device another scanner already found. */
    val isRangeUpdate: Boolean = false,
)

/** A device source. Collecting [observe] runs the scan; cancelling stops it. */
interface Scanner {
    val source: ScanSource
    fun observe(intensity: ScanIntensity): Flow<Observation>
}

/** Problems scanners report, so the UI can explain them instead of showing an empty list. */
class ScanDiagnostics {
    val errors = MutableStateFlow<Map<ScanSource, String>>(emptyMap())
    val wifiThrottled = MutableStateFlow(false)

    fun fail(source: ScanSource, message: String) = errors.update { it + (source to message) }
    fun clear(source: ScanSource) = errors.update { it - source }
}
