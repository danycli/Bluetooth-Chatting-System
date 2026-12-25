package com.example.bluetoothchattingsystem.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.example.bluetoothchattingsystem.mesh.Profile
import com.example.bluetoothchattingsystem.mesh.cleanName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class SettingsState(
    val name: String = "",
    val avatarId: Int = 1,
    val onboarded: Boolean = false,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val notifications: Boolean = true,
    val sounds: Boolean = true,
    val background: Boolean = true,
    val readReceipts: Boolean = true,
    val autoDownloadBytes: Long = 5L * 1024 * 1024,
    val fastWifi: Boolean = true,
    val bridge: Boolean = false,
    val tor: Boolean = false,
    val updates: Boolean = false,
    val demo: Boolean = false
) {
    val profile: Profile get() = Profile(name, avatarId)
}

/** Everything the person can choose. Reads and writes the same keys as earlier versions of the app. */
class Settings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("bchat_prefs", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<SettingsState> = _state.asStateFlow()
    val now: SettingsState get() = _state.value

    private fun load() = SettingsState(
        name = prefs.getString("settings_display_name", null).orEmpty(),
        avatarId = prefs.getInt("profile_avatar_id", 1),
        onboarded = prefs.getBoolean("has_completed_onboarding", false) && !prefs.getString("settings_display_name", null).isNullOrBlank(),
        theme = ThemeMode.entries.getOrElse(prefs.getInt("theme_mode", 0)) { ThemeMode.SYSTEM },
        notifications = prefs.getBoolean("settings_push_notifications", true),
        sounds = prefs.getBoolean("settings_sound_alerts", true),
        background = prefs.getBoolean("settings_background", true),
        readReceipts = prefs.getBoolean("settings_read_receipts", true),
        autoDownloadBytes = prefs.getLong("settings_auto_download", 5L * 1024 * 1024),
        fastWifi = prefs.getBoolean("settings_fast_wifi", true),
        bridge = prefs.getBoolean("settings_enable_internet_bridge", false),
        tor = prefs.getBoolean("settings_enable_tor", false),
        updates = prefs.getBoolean("settings_enable_updates", false),
        demo = prefs.getBoolean("settings_demo", false)
    )

    fun update(change: (SettingsState) -> SettingsState) {
        val next = change(_state.value)
        prefs.edit {
            putString("settings_display_name", next.name)
            putInt("profile_avatar_id", next.avatarId)
            putBoolean("has_completed_onboarding", next.onboarded)
            putInt("theme_mode", next.theme.ordinal)
            putBoolean("settings_push_notifications", next.notifications)
            putBoolean("settings_sound_alerts", next.sounds)
            putBoolean("settings_background", next.background)
            putBoolean("settings_read_receipts", next.readReceipts)
            putLong("settings_auto_download", next.autoDownloadBytes)
            putBoolean("settings_fast_wifi", next.fastWifi)
            putBoolean("settings_enable_internet_bridge", next.bridge)
            putBoolean("settings_enable_tor", next.tor)
            putBoolean("settings_enable_updates", next.updates)
            putBoolean("settings_demo", next.demo)
        }
        _state.value = next
    }

    fun setProfile(name: String, avatarId: Int) = update { it.copy(name = name.cleanName(), avatarId = avatarId) }

    fun erase() {
        prefs.edit(commit = true) { clear() }
        _state.value = load()
    }
}
