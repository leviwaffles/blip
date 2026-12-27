package com.blip.scan

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.net.wifi.rtt.RangingRequest
import android.net.wifi.rtt.RangingResult
import android.net.wifi.rtt.RangingResultCallback
import android.net.wifi.rtt.WifiRttManager
import android.os.Build
import com.blip.data.ScanIntensity
import com.blip.model.AddressKind
import com.blip.model.DeviceSource
import com.blip.model.DistanceEstimate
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

/**
 * Measures real distance with Wi-Fi RTT. Ranging exchanges frames with the access point, so it is
 * limited to access points on the network this phone is connected to.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class RttScanner(context: Context) : Scanner {
    private val app = context.applicationContext
    private val wifi = app.getSystemService(WifiManager::class.java)
    private val rtt = app.getSystemService(WifiRttManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()

    override val source = ScanSource.WIFI_RTT

    override fun observe(intensity: ScanIntensity): Flow<Observation> = flow {
        val intervalMs = when (intensity) {
            ScanIntensity.BATTERY_SAVER -> 120_000L
            ScanIntensity.BALANCED -> 20_000L
            ScanIntensity.MAX -> 5_000L
        }
        while (currentCoroutineContext().isActive) {
            val targets = ownNetworkResponders()
            if (targets.isNotEmpty() && rtt?.isAvailable == true) {
                val request = RangingRequest.Builder().addAccessPoints(targets).build()
                val now = System.currentTimeMillis()
                range(request).orEmpty().forEach { result ->
                    if (result.status == RangingResult.STATUS_SUCCESS && result.numSuccessfulMeasurements > 0) {
                        val mac = result.macAddress?.toString() ?: return@forEach
                        emit(result.toObservation(mac, now))
                    }
                }
            }
            delay(intervalMs)
        }
    }

    private fun ownNetworkResponders(): List<ScanResult> {
        val manager = wifi ?: return emptyList()
        val connected = runCatching { manager.connectionInfo?.ssid }.getOrNull()
            ?.removeSurrounding("\"")
            ?.takeIf { it.isNotEmpty() && it != "<unknown ssid>" }
            ?: return emptyList()
        return runCatching { manager.scanResults }.getOrNull().orEmpty()
            .filter { it.is80211mcResponder && ssidOf(it) == connected }
            .sortedByDescending { it.level }
            .take(RangingRequest.getMaxPeers())
    }

    private fun ssidOf(result: ScanResult): String? =
        (if (Build.VERSION.SDK_INT >= 33) result.wifiSsid?.toString() else result.SSID)?.removeSurrounding("\"")

    private suspend fun range(request: RangingRequest): List<RangingResult>? {
        val manager = rtt ?: return null
        return withTimeoutOrNull(RANGE_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val callback = object : RangingResultCallback() {
                    override fun onRangingFailure(code: Int) {
                        if (continuation.isActive) continuation.resume(null)
                    }

                    override fun onRangingResults(results: MutableList<RangingResult>) {
                        if (continuation.isActive) continuation.resume(results)
                    }
                }
                try {
                    manager.startRanging(request, executor, callback)
                } catch (_: RuntimeException) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }
    }

    private fun RangingResult.toObservation(mac: String, timeMs: Long): Observation {
        val meters = (distanceMm / 1000f).coerceAtLeast(MIN_METERS)
        val spread = (distanceStdDevMm / 1000f).coerceAtLeast(0f)
        return Observation(
            id = "wifi:$mac",
            source = DeviceSource.WIFI_AP,
            name = null,
            type = null,
            address = mac,
            addressKind = AddressKind.UNKNOWN,
            rssi = null,
            timeMs = timeMs,
            raw = emptyMap(),
            distance = DistanceEstimate(
                meters = meters,
                lowMeters = (meters - spread).coerceAtLeast(MIN_METERS),
                highMeters = meters + spread,
                confidence = 0.9f,
                measured = true,
            ),
            isRangeUpdate = true,
        )
    }

    private companion object {
        const val RANGE_TIMEOUT_MS = 6_000L
        const val MIN_METERS = 0.1f
    }
}
