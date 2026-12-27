package com.blip.system

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Radio(val label: String) {
    BLUETOOTH("Bluetooth"),
    WIFI("Wi-Fi"),
    LOCATION("Location"),
    NFC("NFC"),
}

/** Which radios are currently switched on. */
data class RadioState(val on: Set<Radio>)

class RadioMonitor(context: Context) {
    private val app = context.applicationContext
    private val state = MutableStateFlow(RadioState(read()))
    private var registered = false

    val current: StateFlow<RadioState> = state

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    fun start() {
        if (!registered) {
            val filter = IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                addAction(LocationManager.MODE_CHANGED_ACTION)
                addAction(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED)
            }
            ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }
        refresh()
    }

    fun stop() {
        if (!registered) return
        app.unregisterReceiver(receiver)
        registered = false
    }

    private fun refresh() {
        state.value = RadioState(read())
    }

    private fun read(): Set<Radio> = buildSet {
        val bluetooth = app.getSystemService(BluetoothManager::class.java)?.adapter
        if (bluetooth?.isEnabled == true) add(Radio.BLUETOOTH)
        val wifi = app.getSystemService(WifiManager::class.java)
        if (wifi?.isWifiEnabled == true) add(Radio.WIFI)
        val location = app.getSystemService(LocationManager::class.java)
        if (location?.isLocationEnabled == true) add(Radio.LOCATION)
        if (NfcAdapter.getDefaultAdapter(app)?.isEnabled == true) add(Radio.NFC)
    }
}
