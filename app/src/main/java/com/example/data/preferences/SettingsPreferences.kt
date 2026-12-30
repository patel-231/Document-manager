package com.example.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.ThemePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "docvault_settings")

class SettingsPreferences(private val context: Context) {

    private object Keys {
        val THEME_PREFERENCE = stringPreferencesKey("theme_preference")
        val AUTO_EXTRACT = booleanPreferencesKey("auto_extract_enabled")
        val AUTO_ANALYZE_AI = booleanPreferencesKey("auto_analyze_ai_enabled")
        val AI_PROVIDER_MODE = stringPreferencesKey("ai_provider_mode")
    }

    val themePreference: Flow<ThemePreference> = context.settingsDataStore.data.map { prefs ->
        val raw = prefs[Keys.THEME_PREFERENCE] ?: ThemePreference.SYSTEM.name
        runCatching { ThemePreference.valueOf(raw) }.getOrDefault(ThemePreference.SYSTEM)
    }

    val autoExtractEnabled: Flow<Boolean> = context.settingsDataStore.data.map { prefs ->
        prefs[Keys.AUTO_EXTRACT] ?: true
    }

    val autoAnalyzeAiEnabled: Flow<Boolean> = context.settingsDataStore.data.map { prefs ->
        prefs[Keys.AUTO_ANALYZE_AI] ?: true
    }

    val aiProviderMode: Flow<com.example.domain.model.AiProviderMode> = context.settingsDataStore.data.map { prefs ->
        com.example.domain.model.AiProviderMode.fromStored(prefs[Keys.AI_PROVIDER_MODE])
    }

    suspend fun setThemePreference(preference: ThemePreference) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.THEME_PREFERENCE] = preference.name
        }
    }

    suspend fun setAutoExtractEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.AUTO_EXTRACT] = enabled
        }
    }

    suspend fun setAutoAnalyzeAiEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.AUTO_ANALYZE_AI] = enabled
        }
    }

    suspend fun setAiProviderMode(mode: com.example.domain.model.AiProviderMode) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.AI_PROVIDER_MODE] = mode.name
        }
    }
}
