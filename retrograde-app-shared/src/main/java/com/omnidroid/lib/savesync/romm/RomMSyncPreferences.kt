package com.omnidroid.lib.savesync.romm

import android.content.Context
import com.omnidroid.lib.R
import com.omnidroid.lib.preferences.SharedPreferencesHelper

/**
 * The RomM sync settings, kept in the shared preferences next to the other save sync settings.
 * "Synchronize with RomM" selects the RomM backend for save/state sync (mutually exclusive with
 * the folder-based cloud providers); "Synchronize library" enables the remote library view.
 */
class RomMSyncPreferences(private val context: Context) {
    private val preferences get() = SharedPreferencesHelper.getSharedPreferences(context)

    private fun key(resId: Int) = context.getString(resId)

    /** True when the RomM backend is selected for save/state sync (the server must also be paired). */
    fun isSaveSyncBackend(romMConfig: RomMConfig): Boolean =
        isSaveSyncBackendEnabled() && romMConfig.isConfigured()

    fun isSaveSyncBackendEnabled(): Boolean =
        preferences.getBoolean(key(R.string.pref_key_romm_save_sync_enable), false)

    fun setSaveSyncBackendEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(key(R.string.pref_key_romm_save_sync_enable), enabled).apply()
    }

    fun isLibrarySyncEnabled(): Boolean =
        preferences.getBoolean(key(R.string.pref_key_romm_library_sync_enable), false)

    fun setLibrarySyncEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(key(R.string.pref_key_romm_library_sync_enable), enabled).apply()
    }

    /** The Omnidroid system dbnames the user selected; empty means all supported platforms. */
    fun librarySyncSystems(): Set<String> =
        preferences.getStringSet(key(R.string.pref_key_romm_library_sync_systems), emptySet()) ?: emptySet()

    fun setLibrarySyncSystems(systems: Set<String>) {
        preferences.edit().putStringSet(key(R.string.pref_key_romm_library_sync_systems), systems).apply()
    }
}
