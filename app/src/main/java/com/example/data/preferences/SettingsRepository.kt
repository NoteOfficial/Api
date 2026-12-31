package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.AppSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.fluxSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "fluxfetch_settings"
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val SIGNATURE_RGB_GLASS = booleanPreferencesKey("signature_rgb_glass")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val AUTO_CLIPBOARD_CHECK = booleanPreferencesKey("auto_clipboard_check")
        val MAX_CONCURRENCY = intPreferencesKey("max_concurrency")
        val SPEED_CAP_KBPS = intPreferencesKey("speed_cap_kbps")
        val COOKIE_VAULT_ENABLED = booleanPreferencesKey("cookie_vault_enabled")
        val MANIFEST_URL = stringPreferencesKey("manifest_url")
        val DEFAULT_QUALITY = stringPreferencesKey("default_quality")
        val VAULT_PROFILE_NAME = stringPreferencesKey("vault_profile_name")
    }

    val settingsFlow: Flow<AppSettings> = context.fluxSettingsDataStore.data.map { prefs ->
        AppSettings(
            signatureRgbGlass = prefs[Keys.SIGNATURE_RGB_GLASS] ?: false,
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            autoClipboardCheck = prefs[Keys.AUTO_CLIPBOARD_CHECK] ?: false,
            maxConcurrency = (prefs[Keys.MAX_CONCURRENCY] ?: 2).coerceIn(1, 4),
            speedCapKbps = (prefs[Keys.SPEED_CAP_KBPS] ?: 0).coerceAtLeast(0),
            cookieVaultEnabled = prefs[Keys.COOKIE_VAULT_ENABLED] ?: false,
            manifestUrl = prefs[Keys.MANIFEST_URL] ?: "",
            defaultQuality = prefs[Keys.DEFAULT_QUALITY] ?: com.example.data.model.DefaultQualityPreference.BEST_READY.name,
            vaultProfileName = prefs[Keys.VAULT_PROFILE_NAME]?.takeIf { it.isNotBlank() } ?: "Fu X Eren"
        )
    }

    suspend fun setSignatureRgbGlass(enabled: Boolean) {
        context.fluxSettingsDataStore.edit { it[Keys.SIGNATURE_RGB_GLASS] = enabled }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        context.fluxSettingsDataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    suspend fun setAutoClipboardCheck(enabled: Boolean) {
        context.fluxSettingsDataStore.edit { it[Keys.AUTO_CLIPBOARD_CHECK] = enabled }
    }

    suspend fun setMaxConcurrency(count: Int) {
        context.fluxSettingsDataStore.edit { it[Keys.MAX_CONCURRENCY] = count.coerceIn(1, 4) }
    }

    suspend fun setSpeedCapKbps(kbps: Int) {
        context.fluxSettingsDataStore.edit { it[Keys.SPEED_CAP_KBPS] = kbps.coerceAtLeast(0) }
    }

    suspend fun setCookieVaultEnabled(enabled: Boolean) {
        context.fluxSettingsDataStore.edit { it[Keys.COOKIE_VAULT_ENABLED] = enabled }
    }

    suspend fun setManifestUrl(url: String) {
        context.fluxSettingsDataStore.edit { it[Keys.MANIFEST_URL] = url.trim() }
    }

    suspend fun setDefaultQuality(qualityName: String) {
        context.fluxSettingsDataStore.edit { it[Keys.DEFAULT_QUALITY] = qualityName }
    }

    suspend fun setVaultProfileName(name: String) {
        val cleaned = name.trim().take(40).ifBlank { "Fu X Eren" }
        context.fluxSettingsDataStore.edit { it[Keys.VAULT_PROFILE_NAME] = cleaned }
    }
}
