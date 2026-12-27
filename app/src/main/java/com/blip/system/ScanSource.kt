package com.blip.system

enum class SourceState(val label: String) {
    READY("Ready"),
    NEEDS_PERMISSION("Needs permission"),
    RADIO_OFF("Radio off"),
    UNSUPPORTED("Not on this phone"),
}

/** Each kind of device source, and what it needs before it can scan. */
enum class ScanSource(
    val label: String,
    val radios: List<Radio>,
    val permissions: List<BlipPermission>,
) {
    BLE(
        "Bluetooth LE",
        listOf(Radio.BLUETOOTH, Radio.LOCATION),
        listOf(BlipPermission.BLUETOOTH_SCAN, BlipPermission.LOCATION),
    ),
    CLASSIC(
        "Bluetooth Classic",
        listOf(Radio.BLUETOOTH, Radio.LOCATION),
        listOf(BlipPermission.BLUETOOTH_SCAN, BlipPermission.LOCATION),
    ),
    WIFI_AP("Wi-Fi access points", listOf(Radio.WIFI, Radio.LOCATION), listOf(BlipPermission.LOCATION)),
    WIFI_RTT(
        "Wi-Fi RTT ranging",
        listOf(Radio.WIFI, Radio.LOCATION),
        listOf(BlipPermission.LOCATION, BlipPermission.NEARBY_WIFI),
    ),
    WIFI_DIRECT(
        "Wi-Fi Direct",
        listOf(Radio.WIFI, Radio.LOCATION),
        listOf(BlipPermission.LOCATION, BlipPermission.NEARBY_WIFI),
    ),
    LAN("My Wi-Fi network", listOf(Radio.WIFI), emptyList()),
    UWB("Ultra-wideband", emptyList(), listOf(BlipPermission.UWB)),
    CELL("Cell towers", listOf(Radio.LOCATION), listOf(BlipPermission.LOCATION)),
    GNSS("GPS / satellites", listOf(Radio.LOCATION), listOf(BlipPermission.LOCATION)),
    NFC("NFC tags", listOf(Radio.NFC), emptyList());

    /** A limit worth knowing about, shown under the source's name. */
    val note: String?
        get() = when (this) {
            WIFI_RTT -> "Only ranges access points on your own network."
            WIFI_DIRECT -> "Discovery makes this phone briefly visible to other Wi-Fi Direct devices."
            LAN -> "Only the Wi-Fi network you're connected to. No port scanning."
            UWB -> "Android only allows ranging with accessories set up for an app, so nearby tags can't be measured."
            CELL -> "Distance only when the network reports timing advance."
            NFC -> "Shows a tag when you tap it while the app is open."
            else -> null
        }

    fun isSupported(capabilities: Capabilities): Boolean = when (this) {
        BLE -> capabilities.ble
        CLASSIC -> capabilities.bluetoothClassic
        WIFI_AP, LAN -> capabilities.wifi
        WIFI_RTT -> capabilities.wifiRtt
        WIFI_DIRECT -> capabilities.wifiDirect
        UWB -> capabilities.uwb
        CELL -> capabilities.telephony
        GNSS -> capabilities.gnss
        NFC -> capabilities.nfc
    }

    fun state(capabilities: Capabilities, radios: RadioState, granted: Set<BlipPermission>): SourceState = when {
        !isSupported(capabilities) -> SourceState.UNSUPPORTED
        permissions.any { it.appliesTo(capabilities) && it !in granted } -> SourceState.NEEDS_PERMISSION
        radios.on.containsAll(this.radios).not() -> SourceState.RADIO_OFF
        else -> SourceState.READY
    }
}
