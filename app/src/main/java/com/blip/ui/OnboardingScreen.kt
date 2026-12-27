package com.blip.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.blip.R
import com.blip.system.BlipPermission
import com.blip.system.appSettingsIntent
import com.blip.theme.Blip

@Composable
fun OnboardingScreen(
    permissions: List<BlipPermission>,
    granted: Set<BlipPermission>,
    onPermissionsChanged: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    // Step 0 is the welcome, then one step per permission, then the summary.
    var step by rememberSaveable { mutableIntStateOf(0) }
    var deniedStep by remember { mutableStateOf<Int?>(null) }
    val lastStep = permissions.size + 1

    val request = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        onPermissionsChanged()
        val current = permissions.getOrNull(step - 1)
        if (current != null && results[current.names.first()] != true) deniedStep = step
    }

    fun next() {
        deniedStep = null
        step = (step + 1).coerceAtMost(lastStep)
    }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        StepDots(count = lastStep + 1, current = step)

        AnimatedContent(
            targetState = step,
            modifier = Modifier.weight(1f),
            transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(140)) },
            label = "onboarding",
        ) { page ->
            when (page) {
                0 -> StepBody(
                    icon = Icons.Outlined.Radar,
                    title = stringResource(R.string.app_name),
                    body = "A live radar of the wireless devices around you. It only listens " +
                        "and runs standard discovery. Distances and directions are labeled as " +
                        "estimated unless they were really measured.",
                )
                lastStep -> SummaryBody(permissions, granted)
                else -> {
                    val permission = permissions[page - 1]
                    val note = when {
                        permission in granted -> "Already allowed."
                        deniedStep == page -> "Not allowed. Everything else still works."
                        else -> null
                    }
                    StepBody(permission.icon, permission.title, permission.why, note)
                }
            }
        }

        val permission = permissions.getOrNull(step - 1)
        when {
            step == 0 -> PrimaryButton("Get started", ::next)
            step == lastStep -> PrimaryButton("Open radar", onDone)
            permission == null || permission in granted -> PrimaryButton("Continue", ::next)
            deniedStep == step -> {
                PrimaryButton("Continue", ::next)
                QuietButton("Open app settings", { context.startActivity(appSettingsIntent(context)) })
            }
            else -> {
                PrimaryButton("Allow", { request.launch(permission.names.toTypedArray()) })
                QuietButton("Not now", ::next)
            }
        }
    }
}

@Composable
private fun StepDots(count: Int, current: Int) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        repeat(count) { index ->
            Box(
                Modifier
                    .padding(horizontal = 3.dp)
                    .size(if (index == current) 8.dp else 6.dp)
                    .background(
                        if (index == current) Blip.colors.accent else Blip.colors.divider,
                        CircleShape,
                    ),
            )
        }
    }
}

@Composable
private fun StepBody(icon: ImageVector, title: String, body: String, note: String? = null) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = Blip.colors.accent, modifier = Modifier.size(36.dp))
        Spacer(Modifier.height(24.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(12.dp))
        Text(body, style = MaterialTheme.typography.bodyLarge, color = Blip.colors.muted)
        if (note != null) {
            Spacer(Modifier.height(16.dp))
            Text(note, style = MaterialTheme.typography.bodyMedium, color = Blip.colors.accent)
        }
    }
}

@Composable
private fun SummaryBody(permissions: List<BlipPermission>, granted: Set<BlipPermission>) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Ready", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(8.dp))
        Text(
            "You can change any of these later.",
            style = MaterialTheme.typography.bodyMedium,
            color = Blip.colors.muted,
        )
        Spacer(Modifier.height(20.dp))
        permissions.forEach { permission ->
            val allowed = permission in granted
            Row(
                Modifier.fillMaxWidth().padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    if (allowed) {
                        Icon(
                            Icons.Outlined.Check,
                            contentDescription = "Allowed",
                            tint = Blip.colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = permission.shortLabel,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (allowed) "Allowed" else "Off",
                    style = MaterialTheme.typography.bodySmall,
                    color = Blip.colors.muted,
                )
            }
        }
    }
}
