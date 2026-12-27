package com.blip.scan

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.blip.data.ScanIntensity
import com.blip.model.AddressKind
import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.system.ScanSource
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Reads Wi-Fi access points. Android limits foreground scans to about 4 per 2 minutes. */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class WifiApScanner(context: Context, private val diagnostics: ScanDiagnostics) : Scanner {
    private val app = context.applicationContext
    private val wifi = app.getSystemService(WifiManager::class.java)

    override val source = ScanSource.WIFI_AP

    override fun observe(intensity: ScanIntensity): Flow<Observation> = callbackFlow {
        val manager = wifi
        if (manager == null) {
            close()
            return@callbackFlow
        }
        // Written from both the scan coroutine and the broadcast receiver.
        val lastTimestamp = ConcurrentHashMap<String, Long>()

        fun emitResults() {
            val results = runCatching { manager.scanResults }.getOrNull().orEmpty()
            val connected = runCatching { manager.connectionInfo?.bssid }.getOrNull()
            val nowElapsedUs = SystemClock.elapsedRealtimeNanos() / 1_000L
            val nowMs = System.currentTimeMillis()
            for (result in results) {
                val bssid = result.BSSID ?: continue
                val ageMs = (nowElapsedUs - result.timestamp) / 1_000L
                if (ageMs > MAX_RESULT_AGE_MS) continue
                // The same cached result comes back until the next scan. Count each one once.
                if (lastTimestamp[bssid] == result.timestamp) continue
                lastTimestamp[bssid] = result.timestamp
                trySend(result.toObservation(bssid, bssid == connected, nowMs - ageMs))
            }
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // This broadcast also fires for other apps' scans, so it says nothing about throttling.
                emitResults()
            }
        }
        ContextCompat.registerReceiver(
            app,
            receiver,
            IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        emitResults()

        val intervalMs = when (intensity) {
            ScanIntensity.BATTERY_SAVER -> 120_000L
            ScanIntensity.BALANCED -> 30_000L
            ScanIntensity.MAX -> if (throttleEnabled(manager)) 30_000L else 10_000L
        }
        val cycles = launch {
            while (isActive) {
                try {
                    val started = manager.startScan()
                    diagnostics.clear(source)
                    // A refused request is how Android reports the foreground scan limit.
                    diagnostics.wifiThrottled.value = !started && throttleEnabled(manager)
                } catch (_: SecurityException) {
                    diagnostics.fail(source, "Wi-Fi scan was not permitted.")
                }
                delay(intervalMs)
            }
        }

        awaitClose {
            cycles.cancel()
            runCatching { app.unregisterReceiver(receiver) }
        }
    }.buffer(512, BufferOverflow.DROP_OLDEST)

    private fun throttleEnabled(manager: WifiManager): Boolean =
        if (Build.VERSION.SDK_INT >= 33) manager.isScanThrottleEnabled else true

    private fun ScanResult.toObservation(bssid: String, connected: Boolean, timeMs: Long): Observation {
        val rawSsid = if (Build.VERSION.SDK_INT >= 33) wifiSsid?.toString() else SSID
        val ssid = rawSsid?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() && it != UNKNOWN_SSID }
        return Observation(
            id = "wifi:$bssid",
            source = DeviceSource.WIFI_AP,
            name = ssid,
            type = DeviceType.ROUTER,
            address = bssid,
            addressKind = if (isLocallyAdministered(bssid)) AddressKind.RANDOM else AddressKind.PUBLIC,
            rssi = level,
            frequencyMhz = frequency,
            timeMs = timeMs,
            raw = buildMap {
                put("ssid", ssid ?: "(hidden)")
                put("frequency_mhz", frequency.toString())
                put("band", band(frequency))
                put("channel_width", widthName(channelWidth))
                put("standard", standardName(wifiStandard))
                put("capabilities", capabilities.orEmpty())
                put("rtt_capable", is80211mcResponder.toString())
                put("connected", connected.toString())
            },
        )
    }

    /** Bit 1 of the first byte marks a locally administered (not factory-assigned) address. */
    private fun isLocallyAdministered(address: String): Boolean =
        (address.take(2).toIntOrNull(16) ?: 0) and 0x02 != 0

    private fun band(frequency: Int): String = when (frequency) {
        in 2400..2500 -> "2.4 GHz"
        in 4900..5924 -> "5 GHz"
        in 5925..7125 -> "6 GHz"
        else -> "$frequency MHz"
    }

    private fun widthName(width: Int): String = when (width) {
        ScanResult.CHANNEL_WIDTH_20MHZ -> "20 MHz"
        ScanResult.CHANNEL_WIDTH_40MHZ -> "40 MHz"
        ScanResult.CHANNEL_WIDTH_80MHZ -> "80 MHz"
        ScanResult.CHANNEL_WIDTH_160MHZ -> "160 MHz"
        ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ -> "80+80 MHz"
        ScanResult.CHANNEL_WIDTH_320MHZ -> "320 MHz"
        else -> "Unknown"
    }

    private fun standardName(standard: Int): String = when (standard) {
        ScanResult.WIFI_STANDARD_LEGACY -> "Legacy (a/b/g)"
        ScanResult.WIFI_STANDARD_11N -> "Wi-Fi 4 (n)"
        ScanResult.WIFI_STANDARD_11AC -> "Wi-Fi 5 (ac)"
        ScanResult.WIFI_STANDARD_11AX -> "Wi-Fi 6 (ax)"
        ScanResult.WIFI_STANDARD_11BE -> "Wi-Fi 7 (be)"
        else -> "Unknown"
    }

    private companion object {
        const val MAX_RESULT_AGE_MS = 120_000L
        const val UNKNOWN_SSID = "<unknown ssid>"
    }
}
