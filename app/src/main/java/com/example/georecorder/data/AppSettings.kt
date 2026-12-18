package com.example.georecorder.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class VideoResolution(val label: String) {
    HD("720p (HD)"),
    FHD("1080p (FHD)"),
    UHD("4K (UHD)")
}

enum class AngleUnit(val label: String) {
    DEGREES("Degrees (°)"),
    RADIANS("Radians (rad)")
}

enum class NorthReference(val label: String) {
    MAGNETIC("Magnetic North"),
    TRUE("True North")
}

data class AppSettings(
    val resolution: VideoResolution = VideoResolution.FHD,
    val fps: Int = 30,
    val stabilization: Boolean = false,
    val recordAudio: Boolean = true,
    val sensorRateHz: Int = 50,
    val gpsIntervalMs: Long = 500L,
    val angleUnit: AngleUnit = AngleUnit.DEGREES,
    val northReference: NorthReference = NorthReference.MAGNETIC,
    val keepScreenAwake: Boolean = true,
    val autoUpdateCheck: Boolean = true
)

private val Context.settingsDataStore by preferencesDataStore(name = "telemetry_settings")

class SettingsRepository(context: Context) {
    private val store = context.applicationContext.settingsDataStore

    val settings: Flow<AppSettings> = store.data.map { it.toSettings() }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { prefs -> prefs.write(transform(prefs.toSettings())) }
    }

    private object Keys {
        val resolution = stringPreferencesKey("resolution")
        val fps = intPreferencesKey("fps")
        val stabilization = booleanPreferencesKey("stabilization")
        val audio = booleanPreferencesKey("audio")
        val sensorRate = intPreferencesKey("sensor_rate_hz")
        val gpsInterval = longPreferencesKey("gps_interval_ms")
        val angleUnit = stringPreferencesKey("angle_unit")
        val north = stringPreferencesKey("north_reference")
        val keepAwake = booleanPreferencesKey("keep_awake")
        val autoUpdate = booleanPreferencesKey("auto_update_check")
    }

    private inline fun <reified E : Enum<E>> parseEnum(raw: String?, default: E): E =
        raw?.let { r -> enumValues<E>().firstOrNull { it.name == r } } ?: default

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            resolution = parseEnum(this[Keys.resolution], d.resolution),
            fps = this[Keys.fps] ?: d.fps,
            stabilization = this[Keys.stabilization] ?: d.stabilization,
            recordAudio = this[Keys.audio] ?: d.recordAudio,
            sensorRateHz = this[Keys.sensorRate] ?: d.sensorRateHz,
            gpsIntervalMs = this[Keys.gpsInterval] ?: d.gpsIntervalMs,
            angleUnit = parseEnum(this[Keys.angleUnit], d.angleUnit),
            northReference = parseEnum(this[Keys.north], d.northReference),
            keepScreenAwake = this[Keys.keepAwake] ?: d.keepScreenAwake,
            autoUpdateCheck = this[Keys.autoUpdate] ?: d.autoUpdateCheck
        )
    }

    private fun androidx.datastore.preferences.core.MutablePreferences.write(s: AppSettings) {
        this[Keys.resolution] = s.resolution.name
        this[Keys.fps] = s.fps
        this[Keys.stabilization] = s.stabilization
        this[Keys.audio] = s.recordAudio
        this[Keys.sensorRate] = s.sensorRateHz
        this[Keys.gpsInterval] = s.gpsIntervalMs
        this[Keys.angleUnit] = s.angleUnit.name
        this[Keys.north] = s.northReference.name
        this[Keys.keepAwake] = s.keepScreenAwake
        this[Keys.autoUpdate] = s.autoUpdateCheck
    }
}
