package com.blip.scan

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import com.blip.data.ScanIntensity
import com.blip.decode.AdDecoders
import com.blip.decode.VendorStore
import com.blip.model.AddressKind
import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.system.ScanSource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Receives BLE advertisements. It never connects to the devices it hears. */
@SuppressLint("MissingPermission")
class BleScanner(
    context: Context,
    private val diagnostics: ScanDiagnostics,
    private val vendors: VendorStore,
) : Scanner {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    // Address kinds are looked up for every report, so remember them.
    private val addressKinds = ConcurrentHashMap<String, AddressKind>()

    override val source = ScanSource.BLE

    override fun observe(intensity: ScanIntensity): Flow<Observation> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            diagnostics.fail(source, "Bluetooth scanner is unavailable.")
            close()
            return@callbackFlow
        }
        // Set on a Bluetooth callback thread, read by the restart loop.
        val scanFailed = AtomicBoolean(false)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                trySend(result.toObservation())
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { trySend(it.toObservation()) }
            }

            override fun onScanFailed(errorCode: Int) {
                scanFailed.set(true)
                diagnostics.fail(source, "Bluetooth scan failed (code $errorCode). Retrying.")
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(
                if (intensity == ScanIntensity.BATTERY_SAVER) ScanSettings.SCAN_MODE_LOW_POWER
                else ScanSettings.SCAN_MODE_LOW_LATENCY,
            )
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setReportDelay(0)
            .apply {
                if (adapter.isLeExtendedAdvertisingSupported) {
                    setLegacy(false)
                    setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
                }
            }
            .build()

        // Android quietly downgrades scans running over 30 minutes, so restart before that.
        val runner = launch {
            while (isActive) {
                diagnostics.clear(source)
                scanFailed.set(false)
                runCatching { scanner.startScan(null, settings, callback) }
                    .onFailure {
                        scanFailed.set(true)
                        diagnostics.fail(source, "Bluetooth scan could not start.")
                    }
                var waited = 0L
                while (isActive && waited < RESTART_MS && !scanFailed.get()) {
                    delay(CHECK_MS)
                    waited += CHECK_MS
                }
                runCatching { scanner.stopScan(callback) }
                delay(if (scanFailed.get()) RETRY_MS else RESTART_GAP_MS)
            }
        }

        awaitClose {
            runner.cancel()
            runCatching { scanner.stopScan(callback) }
            diagnostics.clear(source)
        }
    }.buffer(1024, BufferOverflow.DROP_OLDEST)

    private fun ScanResult.toObservation(): Observation {
        val bytes = scanRecord?.bytes ?: ByteArray(0)
        val ad = AdvertisementParser.parse(bytes)
        val address = device.address
        val kind = addressKind(device)
        val advertisedTx = ad.txPower
            ?: AdDecoders.calibratedTx(ad)
            ?: txPower.takeIf { it != ScanResult.TX_POWER_NOT_PRESENT }
        val name = ad.localName ?: runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }

        val raw = buildMap {
            put("connectable", isConnectable.toString())
            put("legacy", isLegacy.toString())
            put("primary_phy", phyName(primaryPhy))
            if (secondaryPhy != ScanResult.PHY_UNUSED) put("secondary_phy", phyName(secondaryPhy))
            if (advertisedTx != null) put("tx_power_dbm", advertisedTx.toString())
            ad.flags?.let { put("flags", "0x%02X".format(it)) }
            ad.appearance?.let { put("appearance", "0x%04X".format(it)) }
            if (ad.serviceUuids.isNotEmpty()) put("service_uuids", ad.serviceUuids.joinToString(","))
            ad.manufacturerData.forEach {
                put("manufacturer_%04X".format(it.companyId), it.payload.toHex())
            }
            ad.serviceData.forEach { (uuid, data) -> put("service_data_$uuid", data.toHex()) }
            if (bytes.isNotEmpty()) put("adv_hex", trimmedHex(bytes))
        }

        return Observation(
            id = "ble:$address",
            source = DeviceSource.BLE,
            name = name,
            type = TypeHints.fromAppearance(ad.appearance),
            address = address,
            addressKind = kind,
            rssi = rssi,
            txPower = advertisedTx,
            timeMs = System.currentTimeMillis(),
            raw = raw,
            fingerprint = if (kind.isRandomLike) AdFingerprint.of(ad) else null,
            ad = ad,
        )
    }

    /** Legacy advertisements arrive zero-padded to 62 bytes, so drop the padding. */
    private fun trimmedHex(bytes: ByteArray): String {
        var end = bytes.size
        while (end > 0 && bytes[end - 1] == 0.toByte()) end--
        return bytes.copyOf(end).toHex()
    }

    private fun addressKind(device: BluetoothDevice): AddressKind {
        if (Build.VERSION.SDK_INT >= 35) {
            when (device.addressType) {
                BluetoothDevice.ADDRESS_TYPE_PUBLIC -> return AddressKind.PUBLIC
                BluetoothDevice.ADDRESS_TYPE_RANDOM -> return AddressKind.RANDOM
            }
        }
        val address = device.address
        addressKinds[address]?.let { return it }
        if (addressKinds.size > MAX_REMEMBERED_ADDRESSES) addressKinds.clear()
        return TypeHints.inferBleAddressKind(address, vendors.current.hasVendor(address))
            .also { addressKinds[address] = it }
    }

    private fun phyName(phy: Int): String = when (phy) {
        BluetoothDevice.PHY_LE_1M -> "LE 1M"
        BluetoothDevice.PHY_LE_2M -> "LE 2M"
        BluetoothDevice.PHY_LE_CODED -> "LE Coded"
        else -> "Unknown"
    }

    private companion object {
        const val RESTART_MS = 25L * 60_000L
        const val RESTART_GAP_MS = 500L
        const val RETRY_MS = 10_000L
        const val CHECK_MS = 1_000L
        const val MAX_REMEMBERED_ADDRESSES = 4_096
    }
}

object TypeHints {
    /**
     * Before Android 15 the address type isn't exposed, so this is only a hint: a registered
     * vendor prefix suggests a public address, and otherwise the top two bits are used.
     */
    fun inferBleAddressKind(address: String, hasRegisteredVendor: Boolean = false): AddressKind {
        if (hasRegisteredVendor) return AddressKind.LIKELY_PUBLIC
        val first = address.take(2).toIntOrNull(16) ?: return AddressKind.UNKNOWN
        return when (first ushr 6) {
            0b01, 0b11 -> AddressKind.LIKELY_RANDOM
            else -> AddressKind.UNKNOWN
        }
    }

    /** Maps the Bluetooth SIG appearance category to a device type. */
    fun fromAppearance(appearance: Int?): DeviceType? = when (appearance?.ushr(6)) {
        0x001 -> DeviceType.PHONE
        0x002 -> DeviceType.LAPTOP
        0x003 -> DeviceType.WATCH
        0x005, 0x028 -> DeviceType.TV
        0x008, 0x009 -> DeviceType.TRACKER
        0x014 -> DeviceType.ROUTER
        0x021 -> DeviceType.SPEAKER
        0x023 -> DeviceType.CAR
        0x025, 0x029 -> DeviceType.EARBUDS
        else -> null
    }
}
