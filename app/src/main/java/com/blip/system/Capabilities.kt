package com.blip.system

import android.content.Context
import android.content.pm.PackageManager

/** What this phone's hardware supports. Scanners for missing hardware are skipped. */
data class Capabilities(
    val bluetoothClassic: Boolean,
    val ble: Boolean,
    val wifi: Boolean,
    val wifiRtt: Boolean,
    val wifiAware: Boolean,
    val wifiDirect: Boolean,
    val uwb: Boolean,
    val nfc: Boolean,
    val telephony: Boolean,
    val gnss: Boolean,
) {
    companion object {
        fun read(context: Context): Capabilities {
            val pm = context.packageManager
            return Capabilities(
                bluetoothClassic = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH),
                ble = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE),
                wifi = pm.hasSystemFeature(PackageManager.FEATURE_WIFI),
                wifiRtt = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT),
                wifiAware = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE),
                wifiDirect = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT),
                uwb = pm.hasSystemFeature("android.hardware.uwb"),
                nfc = pm.hasSystemFeature(PackageManager.FEATURE_NFC),
                telephony = pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY),
                gnss = pm.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS),
            )
        }
    }
}
