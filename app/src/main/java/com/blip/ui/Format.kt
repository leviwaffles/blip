package com.blip.ui

import com.blip.data.DistanceUnit
import com.blip.model.DeviceSource
import com.blip.model.DistanceEstimate
import java.util.Locale
import kotlin.math.roundToInt

private const val FEET_PER_METER = 3.28084f

fun formatLength(meters: Float, unit: DistanceUnit): String {
    val value = if (unit == DistanceUnit.FEET) meters * FEET_PER_METER else meters
    val suffix = if (unit == DistanceUnit.FEET) "ft" else "m"
    return if (value < 10f) {
        String.format(Locale.US, "%.1f %s", value, suffix)
    } else {
        "${value.roundToInt()} $suffix"
    }
}

/** Estimated distances always carry a tilde. Only real measurements are shown without one. */
fun formatDistance(distance: DistanceEstimate, unit: DistanceUnit): String =
    if (distance.measured) formatLength(distance.meters, unit) else "~" + formatLength(distance.meters, unit)

fun shortSource(source: DeviceSource): String = when (source) {
    DeviceSource.BLE -> "BLE"
    DeviceSource.CLASSIC -> "Classic"
    DeviceSource.WIFI_AP -> "Wi-Fi"
    DeviceSource.WIFI_DIRECT -> "Direct"
    DeviceSource.LAN -> "Network"
    DeviceSource.UWB -> "UWB"
    DeviceSource.CELL -> "Cell"
    DeviceSource.GNSS -> "GNSS"
    DeviceSource.NFC -> "NFC"
}

fun confidenceLabel(confidence: Float): String = when {
    confidence >= 0.6f -> "fair"
    confidence >= 0.3f -> "low"
    else -> "very low"
}
