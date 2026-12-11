package com.omnidroid.lib.savesync.romm

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.omnidroid.lib.R
import timber.log.Timber
import java.io.File

/**
 * Holds the RomM server configuration. The API token is the only secret: it is stored encrypted at
 * rest. Everything else (the server url and the sync timestamps, which are not secrets) lives in a
 * plain preferences file, so [isConfigured] never touches the keystore for users without a server.
 *
 * Both files are excluded from backups (backup_rules.xml / data_extraction_rules.xml), so the
 * credentials never leave the device.
 */
class RomMConfig(private val appContext: Context) {
    private val plainPreferences: SharedPreferences by lazy {
        appContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
    }

    private val securePreferences: SharedPreferences by lazy { createSharedPreferences() }

    /** Cheap check for users without a server: the keystore is only opened when a url is set. */
    fun isConfigured(): Boolean = getServerUrl().isNotEmpty() && getApiToken().isNotEmpty()

    fun getServerUrl(): String =
        plainPreferences.getString(appContext.getString(R.string.pref_key_romm_server_url), "") ?: ""

    fun getApiToken(): String =
        if (secureFileExists()) {
            securePreferences.getString(appContext.getString(R.string.pref_key_romm_api_token), "") ?: ""
        } else {
            ""
        }

    fun saveConfig(
        serverUrl: String,
        apiToken: String,
    ) {
        plainPreferences
            .edit()
            .putString(appContext.getString(R.string.pref_key_romm_server_url), normalizeServerUrl(serverUrl))
            .apply()
        securePreferences
            .edit()
            .putString(appContext.getString(R.string.pref_key_romm_api_token), apiToken.trim())
            .apply()
    }

    fun clearConfig() {
        plainPreferences
            .edit()
            .remove(appContext.getString(R.string.pref_key_romm_server_url))
            .remove(appContext.getString(R.string.pref_key_romm_last_sync))
            .remove(appContext.getString(R.string.pref_key_romm_last_library_sync))
            .remove(appContext.getString(R.string.pref_key_romm_last_library_sync_error))
            .apply()
        if (secureFileExists()) {
            securePreferences
                .edit()
                .remove(appContext.getString(R.string.pref_key_romm_api_token))
                .apply()
        }
    }

    fun getLastSyncTimestamp(): Long =
        plainPreferences.getLong(appContext.getString(R.string.pref_key_romm_last_sync), 0)

    fun setLastSyncTimestamp(timestamp: Long) {
        plainPreferences
            .edit()
            .putLong(appContext.getString(R.string.pref_key_romm_last_sync), timestamp)
            .apply()
    }

    fun getLastLibrarySyncTimestamp(): Long =
        plainPreferences.getLong(appContext.getString(R.string.pref_key_romm_last_library_sync), 0)

    fun setLastLibrarySyncTimestamp(timestamp: Long) {
        plainPreferences
            .edit()
            .putLong(appContext.getString(R.string.pref_key_romm_last_library_sync), timestamp)
            .apply()
    }

    fun getLastLibrarySyncError(): String =
        plainPreferences.getString(appContext.getString(R.string.pref_key_romm_last_library_sync_error), "") ?: ""

    fun setLastLibrarySyncError(error: String?) {
        plainPreferences
            .edit()
            .putString(appContext.getString(R.string.pref_key_romm_last_library_sync_error), error.orEmpty())
            .apply()
    }

    private fun createSharedPreferences(): SharedPreferences {
        val secure =
            runCatching { createEncryptedSharedPreferences() }
                .onFailure { Timber.e(it, "RomM: encrypted preferences unavailable.") }
                .getOrNull()

        // In the unlikely case the keystore is broken we fall back to a plain file, rather than
        // making the whole sync feature unusable.
        if (secure == null) {
            return appContext.getSharedPreferences(SECURE_PREFS_FILE, Context.MODE_PRIVATE)
        }
        return secure
    }

    private fun createEncryptedSharedPreferences(): SharedPreferences {
        val masterKey =
            MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
        return EncryptedSharedPreferences.create(
            appContext,
            SECURE_PREFS_FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private fun secureFileExists(): Boolean =
        File(appContext.applicationInfo.dataDir, "shared_prefs/$SECURE_PREFS_FILE.xml").exists()

    companion object {
        private const val PREFS_FILE = "romm_config"
        private const val SECURE_PREFS_FILE = "romm_config_secure"

        /** Normalizes user input into an API base URL: adds the scheme and a single trailing slash. */
        fun normalizeServerUrl(url: String): String {
            var result = url.trim()
            if (result.isEmpty()) return ""
            if (!result.startsWith("http://") && !result.startsWith("https://")) {
                result = "https://$result"
            }
            while (result.endsWith("/")) {
                result = result.dropLast(1)
            }
            return "$result/"
        }
    }
}
