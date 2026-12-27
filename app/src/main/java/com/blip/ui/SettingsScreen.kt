package com.blip.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.blip.data.BlipSettings
import com.blip.data.DistanceUnit
import com.blip.data.RetentionChoices
import com.blip.data.ScanIntensity
import com.blip.data.SettingsRepository
import com.blip.data.ThemeMode
import com.blip.theme.AccentChoices
import com.blip.theme.Blip

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: BlipSettings,
    launcherAccent: Int?,
    repository: SettingsRepository,
    onBack: () -> Unit,
    onReviewPermissions: () -> Unit,
) {
    val usingLauncher = settings.matchLauncher && launcherAccent != null

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
            }
            Text("Settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
        }

        Column {
            SectionLabel("Accent")
            BlipCard {
                SwitchRow(
                    title = "Match launcher accent",
                    subtitle = when {
                        !settings.matchLauncher -> "Using the accent picked below."
                        launcherAccent != null -> "Following Themed Launcher."
                        else -> "Launcher not found. Using the accent below."
                    },
                    checked = settings.matchLauncher,
                    onChange = repository::setMatchLauncher,
                )
                HorizontalDivider(color = Blip.colors.divider)
                FlowRow(
                    Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .alpha(if (usingLauncher) 0.4f else 1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AccentChoices.forEach { choice ->
                        AccentSwatch(
                            argb = choice,
                            selected = choice == settings.accent,
                            enabled = !usingLauncher,
                            onClick = { repository.setAccent(choice) },
                        )
                    }
                }
            }
        }

        Column {
            SectionLabel("Appearance")
            SegmentedChoice(
                options = ThemeMode.entries.map { it to it.label },
                selected = settings.themeMode,
                onSelect = repository::setThemeMode,
            )
        }

        Column {
            SectionLabel("Scan intensity")
            SegmentedChoice(
                options = ScanIntensity.entries.map { it to it.label },
                selected = settings.intensity,
                onSelect = repository::setIntensity,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = settings.intensity.description,
                modifier = Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = Blip.colors.muted,
            )
        }

        Column {
            SectionLabel("Radar")
            BlipCard {
                SwitchRow(
                    title = "Follow the compass",
                    subtitle = "Up is the way you're facing, so real directions point the right way. Off keeps north up.",
                    checked = settings.followCompass,
                    onChange = repository::setFollowCompass,
                )
                HorizontalDivider(color = Blip.colors.divider)
                SwitchRow(
                    title = "Tilt 3D with the phone",
                    subtitle = "Hold the phone flat to look down on the 3D radar, raise it to look across.",
                    checked = settings.gyroTilt,
                    onChange = repository::setGyroTilt,
                )
            }
        }

        Column {
            SectionLabel("Units")
            SegmentedChoice(
                options = DistanceUnit.entries.map { it to it.label },
                selected = settings.units,
                onSelect = repository::setUnits,
            )
        }

        Column {
            SectionLabel("Keep history for")
            SegmentedChoice(
                options = RetentionChoices.map { it to "$it d" },
                selected = settings.retentionDays,
                onSelect = repository::setRetentionDays,
            )
        }

        Column {
            SectionLabel("Feedback")
            BlipCard {
                SwitchRow(
                    title = "Haptics",
                    subtitle = "A light tick when a new device appears, and pulses in Find it.",
                    checked = settings.haptics,
                    onChange = repository::setHaptics,
                )
                HorizontalDivider(color = Blip.colors.divider)
                SwitchRow(
                    title = "Beep in Find it",
                    subtitle = "Clicks faster as you get closer, like a Geiger counter.",
                    checked = settings.findBeep,
                    onChange = repository::setFindBeep,
                )
            }
        }

        Column {
            SectionLabel("Permissions")
            BlipCard {
                Text(
                    text = "Review permissions",
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClick = onReviewPermissions)
                        .padding(16.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun AccentSwatch(argb: Int, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val color = Color(argb)
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(shape)
            .background(color)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) Blip.colors.onBackground else Blip.colors.divider,
                shape = shape,
            )
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                Icons.Outlined.Check,
                contentDescription = "Selected",
                tint = if (color.luminance() > 0.45f) Color.Black else Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
