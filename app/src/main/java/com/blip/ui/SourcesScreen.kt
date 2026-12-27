package com.blip.ui

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.blip.system.BlipPermission
import com.blip.system.Capabilities
import com.blip.system.Radio
import com.blip.system.RadioState
import com.blip.system.ScanSource
import com.blip.system.SourceState
import com.blip.theme.Blip

/** What can scan right now, with one-tap fixes for radios that are off or permissions missing. */
@SuppressLint("MissingPermission")
@Composable
fun SourcesScreen(
    capabilities: Capabilities,
    radios: RadioState,
    granted: Set<BlipPermission>,
    activeSources: Set<ScanSource>,
    onBack: () -> Unit,
    onReviewPermissions: () -> Unit,
) {
    val context = LocalContext.current
    val enableBluetooth = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { }

    fun turnOn(radio: Radio) {
        when (radio) {
            Radio.BLUETOOTH ->
                if (BlipPermission.BLUETOOTH_CONNECT in granted) {
                    enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                } else {
                    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                }
            Radio.WIFI -> context.startActivity(Intent(Settings.Panel.ACTION_WIFI))
            Radio.LOCATION -> context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            Radio.NFC -> context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS))
        }
    }

    val offRadios = Radio.entries.filter { radio ->
        radio !in radios.on && ScanSource.entries.any { radio in it.radios && it.isSupported(capabilities) }
    }
    val missing = BlipPermission.applicable(capabilities).filter { it !in granted }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
            }
            Text("Sources", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
        }

        if (offRadios.isNotEmpty()) {
            Column {
                SectionLabel("Switched off")
                BlipCard {
                    offRadios.forEachIndexed { index, radio ->
                        if (index > 0) HorizontalDivider(color = Blip.colors.divider)
                        Row(
                            Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(radio.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            SmallAction("Turn on") { turnOn(radio) }
                        }
                    }
                }
            }
        }

        if (missing.isNotEmpty()) {
            Column {
                SectionLabel("Missing permissions")
                BlipCard {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = missing.joinToString(", ") { it.shortLabel },
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        SmallAction("Review", onReviewPermissions)
                    }
                }
            }
        }

        Column {
            SectionLabel("Sources")
            BlipCard {
                ScanSource.entries.forEachIndexed { index, source ->
                    if (index > 0) HorizontalDivider(color = Blip.colors.divider)
                    val state = source.state(capabilities, radios, granted)
                    val scanning = source in activeSources
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(source.label, style = MaterialTheme.typography.bodyMedium)
                            source.note?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = Blip.colors.muted)
                            }
                        }
                        Text(
                            text = when {
                                scanning -> "Scanning"
                                state == SourceState.READY -> "Unavailable"
                                else -> state.label
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (scanning) Blip.colors.accent else Blip.colors.muted,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}
