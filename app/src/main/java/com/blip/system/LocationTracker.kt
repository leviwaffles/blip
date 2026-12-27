package com.blip.system

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Your own position, for the map and for placing Wi-Fi access points.
 * It runs only while something holds it, and never leaves the phone.
 */
class LocationTracker(context: Context) : LocationListener {
    private val manager = context.applicationContext.getSystemService(LocationManager::class.java)
    private var holders = 0
    private val state = MutableStateFlow<Location?>(null)

    val location: StateFlow<Location?> = state

    @SuppressLint("MissingPermission")
    @Synchronized
    fun acquire() {
        holders++
        if (holders != 1 || manager == null) return
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            runCatching {
                if (manager.isProviderEnabled(provider)) {
                    manager.getLastKnownLocation(provider)?.let(::offer)
                    manager.requestLocationUpdates(provider, INTERVAL_MS, 0f, this, Looper.getMainLooper())
                }
            }
        }
    }

    @Synchronized
    fun release() {
        if (holders == 0) return
        holders--
        if (holders == 0) runCatching { manager?.removeUpdates(this) }
    }

    override fun onLocationChanged(location: Location) = offer(location)

    /** A coarse network fix never replaces a fresh, sharper GPS fix. */
    private fun offer(location: Location) {
        val current = state.value
        val fresh = current == null || location.time - current.time > STALE_MS
        if (fresh || !location.hasAccuracy() || !current!!.hasAccuracy() || location.accuracy <= current.accuracy * 1.5f) {
            state.value = location
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit

    private companion object {
        const val INTERVAL_MS = 1_000L
        const val STALE_MS = 10_000L
    }
}
