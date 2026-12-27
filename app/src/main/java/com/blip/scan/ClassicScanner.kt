package com.blip.scan

import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.blip.data.ScanIntensity
import com.blip.model.AddressKind
import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.system.ScanSource
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Runs periodic Bluetooth Classic discovery. Discovery shares the radio with BLE, so a cycle is
 * skipped while BLE traffic is heavy, but never more than twice in a row.
 */
@SuppressLint("MissingPermission")
class ClassicScanner(
    context: Context,
    private val diagnostics: ScanDiagnostics,
    private val bleIsBusy: () -> Boolean,
) : Scanner {
    private val app = context.applicationContext
    private val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter

    override val source = ScanSource.CLASSIC

    override fun observe(intensity: ScanIntensity): Flow<Observation> = callbackFlow {
        val bluetooth = adapter
        if (bluetooth == null) {
            close()
            return@callbackFlow
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != BluetoothDevice.ACTION_FOUND) return
                val device = IntentCompat.getParcelableExtra(
                    intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java,
                ) ?: return
                // Discovery can also report LE-only devices. The BLE scanner already covers those.
                // Type and bond state need BLUETOOTH_CONNECT, which the user may have declined.
                val deviceType = runCatching { device.type }.getOrDefault(BluetoothDevice.DEVICE_TYPE_UNKNOWN)
                val bonded = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrNull()
                if (deviceType == BluetoothDevice.DEVICE_TYPE_LE) return
                val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE)
                if (rssi == Short.MIN_VALUE) return
                val bluetoothClass = IntentCompat.getParcelableExtra(
                    intent, BluetoothDevice.EXTRA_CLASS, BluetoothClass::class.java,
                )
                val name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME)
                    ?: runCatching { device.name }.getOrNull()
                trySend(
                    Observation(
                        id = "classic:${device.address}",
                        source = DeviceSource.CLASSIC,
                        name = name?.takeIf { it.isNotBlank() },
                        type = bluetoothClass?.let(::typeOf),
                        address = device.address,
                        addressKind = AddressKind.PUBLIC,
                        rssi = rssi.toInt(),
                        timeMs = System.currentTimeMillis(),
                        raw = buildMap {
                            put("bluetooth_type", typeName(deviceType))
                            bonded?.let { put("bonded", it.toString()) }
                            bluetoothClass?.let { put("device_class", "0x%04X".format(it.deviceClass)) }
                        },
                    ),
                )
            }
        }
        ContextCompat.registerReceiver(
            app, receiver, IntentFilter(BluetoothDevice.ACTION_FOUND), ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        val intervalMs = when (intensity) {
            ScanIntensity.BATTERY_SAVER -> 120_000L
            ScanIntensity.BALANCED -> 45_000L
            ScanIntensity.MAX -> 25_000L
        }
        val cycles = launch {
            var skipped = 0
            while (isActive) {
                if (bleIsBusy() && skipped < MAX_SKIPPED) {
                    skipped++
                } else {
                    skipped = 0
                    if (!bluetooth.isDiscovering && !bluetooth.startDiscovery()) {
                        diagnostics.fail(source, "Bluetooth discovery could not start.")
                    } else {
                        diagnostics.clear(source)
                    }
                }
                delay(intervalMs)
            }
        }

        awaitClose {
            cycles.cancel()
            runCatching { app.unregisterReceiver(receiver) }
            runCatching { bluetooth.cancelDiscovery() }
            diagnostics.clear(source)
        }
    }.buffer(256, BufferOverflow.DROP_OLDEST)

    private fun typeName(type: Int): String = when (type) {
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> "Classic"
        BluetoothDevice.DEVICE_TYPE_DUAL -> "Dual mode"
        BluetoothDevice.DEVICE_TYPE_LE -> "LE"
        else -> "Unknown"
    }

    private fun typeOf(bluetoothClass: BluetoothClass): DeviceType? {
        when (bluetoothClass.deviceClass) {
            BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
            BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
            BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE -> return DeviceType.EARBUDS
            BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
            BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
            BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO -> return DeviceType.SPEAKER
            BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO -> return DeviceType.CAR
            BluetoothClass.Device.AUDIO_VIDEO_VIDEO_DISPLAY_AND_LOUDSPEAKER,
            BluetoothClass.Device.AUDIO_VIDEO_VIDEO_MONITOR -> return DeviceType.TV
        }
        return when (bluetoothClass.majorDeviceClass) {
            BluetoothClass.Device.Major.PHONE -> DeviceType.PHONE
            BluetoothClass.Device.Major.COMPUTER -> DeviceType.LAPTOP
            BluetoothClass.Device.Major.WEARABLE -> DeviceType.WATCH
            BluetoothClass.Device.Major.IMAGING -> DeviceType.PRINTER
            BluetoothClass.Device.Major.NETWORKING -> DeviceType.ROUTER
            else -> null
        }
    }

    private companion object {
        const val MAX_SKIPPED = 2
    }
}
