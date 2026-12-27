package com.blip.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.blip.theme.DefaultAccent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

enum class ThemeMode(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }

enum class DistanceUnit(val label: String) { METERS("Meters"), FEET("Feet") }

enum class ScanIntensity(val label: String, val description: String) {
    BATTERY_SAVER("Saver", "Slower updates, lowest battery use."),
    BALANCED("Balanced", "Steady updates with moderate battery use."),
    MAX("Max", "Fastest updates, highest battery use."),
}

data class BlipSettings(
    val accent: Int = DefaultAccent,
    val matchLauncher: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val haptics: Boolean = true,
    val units: DistanceUnit = DistanceUnit.METERS,
    val intensity: ScanIntensity = ScanIntensity.BALANCED,
    val onboardingDone: Boolean = false,
    val retentionDays: Int = 30,
    val wifiTipDismissed: Boolean = false,
    val followCompass: Boolean = true,
    val findBeep: Boolean = false,
    val gyroTilt: Boolean = false,
)

val RetentionChoices = listOf(7, 30, 90, 365)

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore("blip_settings")

class SettingsRepository(context: Context, private val scope: CoroutineScope) {
    private val store = context.applicationContext.dataStore

    val flow: Flow<BlipSettings> = store.data
        .catch { emit(emptyPreferences()) }
        .map { p ->
            BlipSettings(
                accent = p[ACCENT] ?: DefaultAccent,
                matchLauncher = p[MATCH_LAUNCHER] ?: true,
                themeMode = p[THEME].toEnum(ThemeMode.SYSTEM),
                haptics = p[HAPTICS] ?: true,
                units = p[UNITS].toEnum(DistanceUnit.METERS),
                intensity = p[INTENSITY].toEnum(ScanIntensity.BALANCED),
                onboardingDone = p[ONBOARDING_DONE] ?: false,
                retentionDays = p[RETENTION_DAYS] ?: 30,
                wifiTipDismissed = p[WIFI_TIP_DISMISSED] ?: false,
                followCompass = p[FOLLOW_COMPASS] ?: true,
                findBeep = p[FIND_BEEP] ?: false,
                gyroTilt = p[GYRO_TILT] ?: false,
            )
        }
        .distinctUntilChanged()

    suspend fun first(): BlipSettings = flow.first()

    fun setAccent(value: Int) = put(ACCENT, value)
    fun setMatchLauncher(value: Boolean) = put(MATCH_LAUNCHER, value)
    fun setThemeMode(value: ThemeMode) = put(THEME, value.name)
    fun setHaptics(value: Boolean) = put(HAPTICS, value)
    fun setUnits(value: DistanceUnit) = put(UNITS, value.name)
    fun setIntensity(value: ScanIntensity) = put(INTENSITY, value.name)
    fun setOnboardingDone(value: Boolean) = put(ONBOARDING_DONE, value)
    fun setRetentionDays(value: Int) = put(RETENTION_DAYS, value)
    fun setWifiTipDismissed(value: Boolean) = put(WIFI_TIP_DISMISSED, value)
    fun setFollowCompass(value: Boolean) = put(FOLLOW_COMPASS, value)
    fun setFindBeep(value: Boolean) = put(FIND_BEEP, value)
    fun setGyroTilt(value: Boolean) = put(GYRO_TILT, value)

    private fun <T> put(key: Preferences.Key<T>, value: T) {
        scope.launch { store.edit { it[key] = value } }
    }

    private inline fun <reified E : Enum<E>> String?.toEnum(default: E): E =
        enumValues<E>().firstOrNull { it.name == this } ?: default

    private companion object {
        val ACCENT = intPreferencesKey("accent")
        val MATCH_LAUNCHER = booleanPreferencesKey("match_launcher")
        val THEME = stringPreferencesKey("theme")
        val HAPTICS = booleanPreferencesKey("haptics")
        val UNITS = stringPreferencesKey("units")
        val INTENSITY = stringPreferencesKey("intensity")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val RETENTION_DAYS = intPreferencesKey("retention_days")
        val WIFI_TIP_DISMISSED = booleanPreferencesKey("wifi_tip_dismissed")
        val FOLLOW_COMPASS = booleanPreferencesKey("follow_compass")
        val FIND_BEEP = booleanPreferencesKey("find_beep")
        val GYRO_TILT = booleanPreferencesKey("gyro_tilt")
    }
}
