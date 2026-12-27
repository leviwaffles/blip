package com.blip.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.blip.BlipApp
import com.blip.data.BlipSettings
import com.blip.system.BlipPermission
import com.blip.theme.Blip

private enum class Route { RADAR, SOURCES, SETTINGS, ONBOARDING }

@Composable
fun BlipRoot(app: BlipApp, settings: BlipSettings, launcherAccent: Int?) {
    val radioState by app.radios.current.collectAsStateWithLifecycle()
    val granted by app.permissions.granted.collectAsStateWithLifecycle()
    val activeSources by app.devices.activeSources.collectAsStateWithLifecycle()
    var route by rememberSaveable {
        mutableStateOf(if (settings.onboardingDone) Route.RADAR else Route.ONBOARDING)
    }

    BackHandler(enabled = route == Route.SETTINGS || route == Route.SOURCES) { route = Route.RADAR }

    Box(Modifier.fillMaxSize().background(Blip.colors.background)) {
        AnimatedContent(
            targetState = route,
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
            label = "route",
        ) { current ->
            when (current) {
                Route.ONBOARDING -> OnboardingScreen(
                    permissions = BlipPermission.applicable(app.capabilities),
                    granted = granted,
                    onPermissionsChanged = app.permissions::refresh,
                    onDone = {
                        app.settings.setOnboardingDone(true)
                        route = Route.RADAR
                    },
                )
                Route.RADAR -> RadarScreen(
                    app = app,
                    settings = settings,
                    onOpenSources = { route = Route.SOURCES },
                    onOpenSettings = { route = Route.SETTINGS },
                )
                Route.SOURCES -> SourcesScreen(
                    capabilities = app.capabilities,
                    radios = radioState,
                    granted = granted,
                    activeSources = activeSources,
                    onBack = { route = Route.RADAR },
                    onReviewPermissions = { route = Route.ONBOARDING },
                )
                Route.SETTINGS -> SettingsScreen(
                    settings = settings,
                    launcherAccent = launcherAccent,
                    repository = app.settings,
                    onBack = { route = Route.RADAR },
                    onReviewPermissions = { route = Route.ONBOARDING },
                )
            }
        }
    }
}
