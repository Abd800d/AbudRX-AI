package com.example.core

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.abudRxDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "abudrx_settings"
)

data class AppPreferences(
    val languageCode: String = "en",
    val languageChosen: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val cloudConsentGranted: Boolean = false,
    val retentionDays: Int = 90,
    val offlineModeEnabled: Boolean = false,
    val lastSyncMillis: Long = 0L,
)

class SettingsDataStore(private val context: Context) {

    private object Keys {
        val LANGUAGE = stringPreferencesKey("language_code")
        val LANGUAGE_CHOSEN = booleanPreferencesKey("language_chosen")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val CLOUD_CONSENT = booleanPreferencesKey("cloud_consent")
        val RETENTION_DAYS = intPreferencesKey("retention_days")
        val OFFLINE_MODE = booleanPreferencesKey("offline_mode")
        val LAST_SYNC = longPreferencesKey("last_sync_millis")
    }

    val preferencesFlow: Flow<AppPreferences> = context.abudRxDataStore.data.map { prefs ->
        AppPreferences(
            languageCode = prefs[Keys.LANGUAGE] ?: "en",
            languageChosen = prefs[Keys.LANGUAGE_CHOSEN] ?: false,
            onboardingCompleted = prefs[Keys.ONBOARDING_DONE] ?: false,
            cloudConsentGranted = prefs[Keys.CLOUD_CONSENT] ?: false,
            retentionDays = (prefs[Keys.RETENTION_DAYS] ?: 90).coerceIn(7, 365),
            offlineModeEnabled = prefs[Keys.OFFLINE_MODE] ?: false,
            lastSyncMillis = prefs[Keys.LAST_SYNC] ?: 0L,
        )
    }

    suspend fun setLanguage(code: String) {
        val normalized = if (code == "ar") "ar" else "en"
        context.abudRxDataStore.edit { prefs ->
            prefs[Keys.LANGUAGE] = normalized
            prefs[Keys.LANGUAGE_CHOSEN] = true
        }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.abudRxDataStore.edit { prefs ->
            prefs[Keys.ONBOARDING_DONE] = completed
        }
    }

    suspend fun setCloudConsent(granted: Boolean) {
        context.abudRxDataStore.edit { prefs ->
            prefs[Keys.CLOUD_CONSENT] = granted
        }
    }

    suspend fun setRetentionDays(days: Int) {
        context.abudRxDataStore.edit { prefs ->
            prefs[Keys.RETENTION_DAYS] = days.coerceIn(7, 365)
        }
    }

    suspend fun setOfflineMode(enabled: Boolean) {
        context.abudRxDataStore.edit { prefs ->
            prefs[Keys.OFFLINE_MODE] = enabled
        }
    }

    suspend fun updateLastSync(millis: Long) {
        context.abudRxDataStore.edit { prefs ->
            prefs[Keys.LAST_SYNC] = millis
        }
    }
}
