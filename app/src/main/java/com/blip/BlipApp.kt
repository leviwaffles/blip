package com.blip

import android.app.Application
import com.blip.data.ApMapper
import com.blip.data.DeviceRepository
import com.blip.data.LiveSignal
import com.blip.data.SettingsRepository
import com.blip.data.db.BlipDatabase
import com.blip.decode.VendorStore
import com.blip.scan.BleScanner
import com.blip.scan.CellScanner
import com.blip.scan.ClassicScanner
import com.blip.scan.GnssScanner
import com.blip.scan.LanScanner
import com.blip.scan.NfcScanner
import com.blip.scan.RttScanner
import com.blip.scan.ScanDiagnostics
import com.blip.scan.WifiApScanner
import com.blip.scan.WifiDirectScanner
import com.blip.system.Capabilities
import com.blip.system.Compass
import com.blip.system.LocationTracker
import com.blip.system.PermissionMonitor
import com.blip.system.RadioMonitor
import com.blip.theme.LauncherAccent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class BlipApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val diagnostics = ScanDiagnostics()

    lateinit var settings: SettingsRepository
        private set
    lateinit var radios: RadioMonitor
        private set
    lateinit var permissions: PermissionMonitor
        private set
    lateinit var capabilities: Capabilities
        private set
    lateinit var devices: DeviceRepository
        private set
    lateinit var nfc: NfcScanner
        private set
    lateinit var compass: Compass
        private set
    lateinit var signal: LiveSignal
        private set
    lateinit var location: LocationTracker
        private set
    lateinit var accessPoints: ApMapper
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsRepository(this, scope)
        radios = RadioMonitor(this)
        permissions = PermissionMonitor(this)
        capabilities = Capabilities.read(this)
        val vendors = VendorStore(this)
        val database = BlipDatabase.create(this)
        location = LocationTracker(this)
        nfc = NfcScanner(this)
        devices = DeviceRepository(
            scope = scope,
            dao = database.devices(),
            settings = settings,
            capabilities = capabilities,
            radios = radios.current,
            granted = permissions.granted,
            diagnostics = diagnostics,
            vendors = vendors,
        ) { repository ->
            listOf(
                BleScanner(this, diagnostics, vendors),
                ClassicScanner(this, diagnostics, repository::isBleBusy),
                WifiApScanner(this, diagnostics),
                LanScanner(this, diagnostics),
                RttScanner(this),
                WifiDirectScanner(this, diagnostics),
                CellScanner(this),
                GnssScanner(this, diagnostics),
                nfc,
            )
        }
        compass = Compass(this)
        signal = LiveSignal(this, devices)
        accessPoints = ApMapper(scope, database.accessPoints(), devices, location, settings)
        org.maplibre.android.MapLibre.getInstance(this)
        LauncherAccent.observe(this, scope)
    }
}
