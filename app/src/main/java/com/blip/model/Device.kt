package com.blip.model

enum class DeviceSource(val label: String) {
    BLE("Bluetooth LE"),
    CLASSIC("Bluetooth Classic"),
    WIFI_AP("Wi-Fi AP"),
    WIFI_DIRECT("Wi-Fi Direct"),
    LAN("Network"),
    UWB("UWB"),
    CELL("Cell"),
    GNSS("Satellite"),
    NFC("NFC"),
}

enum class DeviceType(val label: String) {
    PHONE("Phone"),
    EARBUDS("Earbuds"),
    WATCH("Watch"),
    TV("TV"),
    SPEAKER("Speaker"),
    LAPTOP("Computer"),
    ROUTER("Router"),
    TRACKER("Tracker tag"),
    CAR("Car"),
    PRINTER("Printer"),
    CELL_TOWER("Cell tower"),
    SATELLITE("Satellite"),
    NFC_TAG("NFC tag"),
    UNKNOWN("Unknown"),
}

enum class AddressKind(val label: String) {
    PUBLIC("Public"),
    LIKELY_PUBLIC("Likely public"),
    RANDOM("Randomized"),
    LIKELY_RANDOM("Likely randomized"),
    UNKNOWN("Unknown");

    val isRandomLike: Boolean get() = this == RANDOM || this == LIKELY_RANDOM
}

enum class TrackerKind(val label: String) {
    AIRTAG("AirTag"),
    FIND_MY("Find My device"),
    SMARTTAG("Samsung SmartTag"),
    TILE("Tile"),
    CHIPOLO("Chipolo"),
    FIND_HUB("Google Find Hub tag"),
    DULT("Tracker (unwanted-tracking format)"),
}

/** [nearOwner] is true when the tag's broadcast says its owner is close by. */
data class TrackerInfo(val kind: TrackerKind, val nearOwner: Boolean)

/** An inferred device type. Always shown as a guess, with its confidence and reason. */
data class TypeGuess(val type: DeviceType, val confidence: Float, val reason: String)

data class Fact(val label: String, val value: String, val copyable: Boolean = false)

data class FactSection(val title: String, val facts: List<Fact>)

/** A distance is an estimate unless [measured] is true (Wi-Fi RTT, UWB). */
data class DistanceEstimate(
    val meters: Float,
    val lowMeters: Float,
    val highMeters: Float,
    /** 0 to 1. Estimated distances never reach 1. */
    val confidence: Float,
    val measured: Boolean,
)

enum class DirectionSource { SATELLITE, SWEEP }

/** A real bearing in degrees clockwise from true north. A sweep result is rough and ages. */
data class DirectionEstimate(
    val degrees: Float,
    val confidence: Float,
    val source: DirectionSource = DirectionSource.SATELLITE,
    val timeMs: Long = 0L,
)

data class RssiSample(val timeMs: Long, val rssi: Int)

data class Device(
    val id: String,
    val source: DeviceSource,
    val displayName: String,
    val hasRealName: Boolean,
    val nickname: String?,
    val pinned: Boolean,
    val type: DeviceType,
    val typeGuess: TypeGuess?,
    val vendor: String?,
    val tracker: TrackerInfo?,
    val address: String?,
    val addressKind: AddressKind,
    val mergedAddresses: Int,
    val rssi: Int?,
    val smoothedRssi: Float?,
    val rssiHistory: List<RssiSample>,
    val distance: DistanceEstimate?,
    val direction: DirectionEstimate?,
    val firstSeen: Long,
    val lastSeen: Long,
    val timesSeen: Int,
    val sections: List<FactSection>,
    val raw: Map<String, String>,
)
