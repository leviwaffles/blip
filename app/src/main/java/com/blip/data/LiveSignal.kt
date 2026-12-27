package com.blip.data

import android.content.Context
import android.net.wifi.WifiManager
import com.blip.model.Device
import com.blip.model.DeviceSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** Why a device can't be swept for direction, or null when it can. */
enum class SweepBlock(val message: String) {
    NO_COMPASS("This phone has no compass sensor."),
    SLOW_SOURCE("This kind of device only reports its signal every so often, too slowly to sweep."),
    WIFI_NOT_CONNECTED("Wi-Fi access points can only be swept when you're connected to them, because Android limits Wi-Fi scans."),
    NO_SIGNAL("This device has no radio signal to follow."),
}

/**
 * A fast stream of signal readings for one device. BLE readings come straight from the scanner.
 * For the Wi-Fi network you're connected to, the phone's own link strength is read several times
 * a second, which needs no scan and sends nothing.
 */
class LiveSignal(context: Context, private val devices: DeviceRepository) {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)

    fun sweepBlock(device: Device, hasCompass: Boolean): SweepBlock? = when {
        !hasCompass -> SweepBlock.NO_COMPASS
        device.source == DeviceSource.BLE -> null
        device.source == DeviceSource.WIFI_AP ->
            if (isConnectedAp(device)) null else SweepBlock.WIFI_NOT_CONNECTED
        device.source == DeviceSource.CLASSIC || device.source == DeviceSource.WIFI_DIRECT -> SweepBlock.SLOW_SOURCE
        else -> SweepBlock.NO_SIGNAL
    }

    /** Whether Find it has anything to follow for this device. */
    fun canFollow(device: Device): Boolean =
        device.source in FOLLOWABLE && (device.rssi != null || isConnectedAp(device))

    fun readings(device: Device): Flow<SignalReading> =
        if (device.source == DeviceSource.WIFI_AP && isConnectedAp(device)) {
            pollConnection(device.id)
        } else {
            devices.readings.filter { it.id == device.id }
        }

    @Suppress("DEPRECATION")
    private fun isConnectedAp(device: Device): Boolean {
        val bssid = runCatching { wifi?.connectionInfo?.bssid }.getOrNull() ?: return false
        return device.address.equals(bssid, ignoreCase = true)
    }

    @Suppress("DEPRECATION")
    private fun pollConnection(id: String): Flow<SignalReading> = flow {
        var last: Int? = null
        var lastAt = 0L
        while (true) {
            val rssi = runCatching { wifi?.connectionInfo?.rssi }.getOrNull()
            val now = System.currentTimeMillis()
            // -127 means no reading. Android refreshes the value every few seconds, so repeats of
            // the same number are skipped unless it has held steady a while; otherwise one stale
            // reading would be counted at every heading the phone turned through.
            if (rssi != null && rssi > -127 && rssi < 0 && (rssi != last || now - lastAt >= STEADY_MS)) {
                last = rssi
                lastAt = now
                emit(SignalReading(id, rssi, now))
            }
            delay(POLL_MS)
        }
    }.flowOn(Dispatchers.IO)

    private companion object {
        const val POLL_MS = 200L
        const val STEADY_MS = 2_500L
        val FOLLOWABLE = setOf(DeviceSource.BLE, DeviceSource.CLASSIC, DeviceSource.WIFI_AP, DeviceSource.WIFI_DIRECT)
    }
}
