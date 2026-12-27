package com.blip.scan

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.blip.data.ScanIntensity
import com.blip.model.AddressKind
import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.model.Fact
import com.blip.model.FactSection
import com.blip.model.TypeGuess
import com.blip.system.ScanSource
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Lists Wi-Fi Direct peers. It only runs discovery and never invites or connects to a peer. */
@SuppressLint("MissingPermission")
class WifiDirectScanner(context: Context, private val diagnostics: ScanDiagnostics) : Scanner {
    private val app = context.applicationContext
    private val manager = app.getSystemService(WifiP2pManager::class.java)

    override val source = ScanSource.WIFI_DIRECT

    override fun observe(intensity: ScanIntensity): Flow<Observation> = callbackFlow {
        val p2p = manager
        val channel = p2p?.initialize(app, Looper.getMainLooper(), null)
        if (p2p == null || channel == null) {
            close()
            return@callbackFlow
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION) return
                runCatching {
                    p2p.requestPeers(channel) { peers ->
                        val now = System.currentTimeMillis()
                        peers?.deviceList?.forEach { trySend(it.toObservation(now)) }
                    }
                }
            }
        }
        ContextCompat.registerReceiver(
            app,
            receiver,
            IntentFilter(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val pauseMs = when (intensity) {
            ScanIntensity.BATTERY_SAVER -> 300_000L
            ScanIntensity.BALANCED -> 120_000L
            ScanIntensity.MAX -> 60_000L
        }
        val cycles = launch {
            while (isActive) {
                try {
                    p2p.discoverPeers(channel, null)
                    diagnostics.clear(source)
                } catch (_: SecurityException) {
                    diagnostics.fail(source, "Wi-Fi Direct discovery was not permitted.")
                }
                delay(DISCOVERY_MS)
                runCatching { p2p.stopPeerDiscovery(channel, null) }
                delay(pauseMs)
            }
        }
        awaitClose {
            cycles.cancel()
            runCatching { app.unregisterReceiver(receiver) }
            runCatching { p2p.stopPeerDiscovery(channel, null) }
            runCatching { channel.close() }
        }
    }.buffer(64, BufferOverflow.DROP_OLDEST)

    private fun WifiP2pDevice.toObservation(timeMs: Long): Observation {
        val name = LanParsing.cleanText(deviceName)
        val type = typeOf(primaryDeviceType)
        val state = statusName(status)
        return Observation(
            id = "direct:$deviceAddress",
            source = DeviceSource.WIFI_DIRECT,
            name = name,
            type = type,
            address = deviceAddress,
            addressKind = if ((deviceAddress.take(2).toIntOrNull(16) ?: 0) and 0x02 != 0) {
                AddressKind.RANDOM
            } else {
                AddressKind.LIKELY_PUBLIC
            },
            rssi = null,
            timeMs = timeMs,
            raw = mapOf("status" to state, "primary_type" to primaryDeviceType.orEmpty()),
            guess = type?.let { TypeGuess(it, 0.7f, "Wi-Fi Direct device category") },
            sections = listOf(
                FactSection(
                    "Wi-Fi Direct",
                    buildList {
                        name?.let { add(Fact("Name", it)) }
                        add(Fact("Address", deviceAddress, copyable = true))
                        add(Fact("Status", state))
                        primaryDeviceType?.takeIf { it.isNotEmpty() }?.let { add(Fact("Device category", it)) }
                    },
                ),
            ),
        )
    }

    private fun typeOf(primary: String?): DeviceType? =
        when (primary?.substringBefore('-')?.toIntOrNull()) {
            1 -> DeviceType.LAPTOP
            3 -> DeviceType.PRINTER
            6 -> DeviceType.ROUTER
            7, 8 -> DeviceType.TV
            10 -> DeviceType.PHONE
            11 -> DeviceType.SPEAKER
            else -> null
        }

    private fun statusName(status: Int): String = when (status) {
        WifiP2pDevice.AVAILABLE -> "Available"
        WifiP2pDevice.CONNECTED -> "Connected"
        WifiP2pDevice.INVITED -> "Invited"
        WifiP2pDevice.FAILED -> "Failed"
        WifiP2pDevice.UNAVAILABLE -> "Unavailable"
        else -> "Unknown"
    }

    private companion object {
        const val DISCOVERY_MS = 20_000L
    }
}
