package com.blip

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.blip.theme.BlipTheme
import com.blip.theme.LauncherAccent
import com.blip.ui.BlipRoot
import kotlinx.coroutines.runBlocking

class MainActivity : ComponentActivity() {
    private val app get() = application as BlipApp

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Read once up front so the first frame already has the right theme and accent.
        val initial = runBlocking { app.settings.first() }
        LauncherAccent.refresh(this)

        setContent {
            val settings by app.settings.flow.collectAsStateWithLifecycle(initial)
            val launcherAccent by LauncherAccent.current.collectAsStateWithLifecycle()
            val accent = if (settings.matchLauncher) launcherAccent ?: settings.accent else settings.accent
            BlipTheme(mode = settings.themeMode, accent = Color(accent)) {
                BlipRoot(app = app, settings = settings, launcherAccent = launcherAccent)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        app.permissions.refresh()
        app.radios.start()
        // Scanning runs only while the app is visible.
        app.devices.start()
        // Logs Wi-Fi readings with your position, to place access points on the map.
        app.accessPoints.start()
    }

    override fun onResume() {
        super.onResume()
        app.permissions.refresh()
        LauncherAccent.refreshAsync(this, app.scope)
        app.nfc.enable(this)
    }

    override fun onPause() {
        app.nfc.disable(this)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        app.nfc.onNewIntent(intent)
    }

    override fun onStop() {
        app.accessPoints.stop()
        app.devices.stop()
        app.radios.stop()
        super.onStop()
    }
}
