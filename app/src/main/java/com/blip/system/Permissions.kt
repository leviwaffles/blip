package com.blip.system

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.BluetoothConnected
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.ContextCompat

enum class BlipPermission(
    val names: List<String>,
    val title: String,
    val why: String,
    val shortLabel: String,
    val icon: ImageVector,
) {
    BLUETOOTH_SCAN(
        names = listOf(Manifest.permission.BLUETOOTH_SCAN),
        title = "See Bluetooth devices",
        why = "Picks up the signals nearby Bluetooth devices broadcast, so they can appear on the radar.",
        shortLabel = "Bluetooth scan",
        icon = Icons.Outlined.Bluetooth,
    ),
    BLUETOOTH_CONNECT(
        names = listOf(Manifest.permission.BLUETOOTH_CONNECT),
        title = "Read Bluetooth names",
        why = "Android keeps device names behind this permission. It is used only to read names. " +
            "The app never connects to or pairs with other people's devices.",
        shortLabel = "Bluetooth names",
        icon = Icons.Outlined.BluetoothConnected,
    ),
    LOCATION(
        names = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        title = "Use precise location",
        why = "Android requires this for Bluetooth beacons, Wi-Fi scan results, cell towers and " +
            "satellites. Your location stays on this phone.",
        shortLabel = "Location",
        icon = Icons.Outlined.LocationOn,
    ),
    NEARBY_WIFI(
        names = listOf(Manifest.permission.NEARBY_WIFI_DEVICES),
        title = "See nearby Wi-Fi devices",
        why = "Finds Wi-Fi Direct devices and measures real distance to access points that support it.",
        shortLabel = "Nearby Wi-Fi",
        icon = Icons.Outlined.Wifi,
    ),
    UWB(
        names = listOf(Manifest.permission.UWB_RANGING),
        title = "Use ultra-wideband",
        why = "Measures real distance and direction to compatible ultra-wideband accessories.",
        shortLabel = "Ultra-wideband",
        icon = Icons.Outlined.Sensors,
    ),
    NOTIFICATIONS(
        names = listOf(Manifest.permission.POST_NOTIFICATIONS),
        title = "Send alerts",
        why = "Used only for unknown-tracker warnings and the pinned-device alerts you choose.",
        shortLabel = "Notifications",
        icon = Icons.Outlined.Notifications,
    );

    fun appliesTo(capabilities: Capabilities): Boolean = when (this) {
        BLUETOOTH_SCAN, BLUETOOTH_CONNECT -> capabilities.ble || capabilities.bluetoothClassic
        LOCATION -> true
        NEARBY_WIFI -> Build.VERSION.SDK_INT >= 33 && capabilities.wifi
        UWB -> capabilities.uwb
        NOTIFICATIONS -> Build.VERSION.SDK_INT >= 33
    }

    /** The first name is the level the app actually needs (precise location, for example). */
    fun isGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, names.first()) == PackageManager.PERMISSION_GRANTED

    companion object {
        fun applicable(capabilities: Capabilities): List<BlipPermission> =
            entries.filter { it.appliesTo(capabilities) }

        fun granted(context: Context): Set<BlipPermission> =
            entries.filterTo(mutableSetOf()) { it.isGranted(context) }
    }
}

fun appSettingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
