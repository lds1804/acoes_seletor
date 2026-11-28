package com.lynchscreener.data.repository

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class ThemeMode(val label: String) {
    DARK("Escuro"),
    LIGHT("Claro"),
    SYSTEM("Sistema");

    companion object {
        fun fromName(raw: String?): ThemeMode =
            entries.firstOrNull { it.name == raw } ?: DARK
    }
}

/**
 * User-tunable sync toggles (wifi-only, charging-only) and UI theme preference.
 */
class SyncSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("sync_settings", Context.MODE_PRIVATE)

    init {
        if (!prefs.getBoolean(KEY_CHARGING_MIGRATED, false)) {
            prefs.edit()
                .putBoolean(KEY_CHARGING_ONLY, false)
                .putBoolean(KEY_CHARGING_MIGRATED, true)
                .apply()
        }
    }

    private val _themeMode = MutableStateFlow(ThemeMode.fromName(prefs.getString(KEY_THEME_MODE, null)))
    val themeMode: StateFlow<ThemeMode> = _themeMode

    var wifiOnly: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ONLY, true)
        set(value) = prefs.edit().putBoolean(KEY_WIFI_ONLY, value).apply()

    var chargingOnly: Boolean
        get() = prefs.getBoolean(KEY_CHARGING_ONLY, false)
        set(value) = prefs.edit().putBoolean(KEY_CHARGING_ONLY, value).apply()

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
        _themeMode.value = mode
    }

    private companion object {
        const val KEY_WIFI_ONLY = "wifi_only"
        const val KEY_CHARGING_ONLY = "charging_only"
        const val KEY_CHARGING_MIGRATED = "charging_default_migrated"
        const val KEY_THEME_MODE = "theme_mode"
    }
}
