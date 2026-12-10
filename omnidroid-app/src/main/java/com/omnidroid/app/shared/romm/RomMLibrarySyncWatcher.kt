package com.omnidroid.app.shared.romm

import android.content.Context
import android.content.SharedPreferences
import com.omnidroid.lib.library.romm.RomMLibrarySyncer
import com.omnidroid.lib.preferences.SharedPreferencesHelper
import com.omnidroid.lib.savesync.romm.RomMConfig
import com.omnidroid.lib.savesync.romm.RomMSyncPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Watches the RomM settings. The virtual RomM entries are views of the server library: they are
 * removed when the sync is disabled or the server is unpaired, and a first sync runs right when
 * the sync is enabled, so the user does not have to trigger it manually. Local games are never
 * touched. Registering also self-heals states left behind while the app was not running.
 */
@Singleton
class RomMLibrarySyncWatcher
    @Inject
    constructor(
        @ApplicationContext private val appContext: Context,
        private val romMConfig: RomMConfig,
        private val romMLibrarySyncer: RomMLibrarySyncer,
    ) : SharedPreferences.OnSharedPreferenceChangeListener {
        private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun register() {
            val preferences = SharedPreferencesHelper.getSharedPreferences(appContext)
            preferences.registerOnSharedPreferenceChangeListener(this)
            // Check off the main thread: configured users may need to open the Android keystore.
            removeRemoteGames()
        }

        fun removeRemoteGames() {
            coroutineScope.launch {
                val preferences = RomMSyncPreferences(appContext)
                romMLibrarySyncer.removeRemoteGames {
                    !(romMConfig.isConfigured() && preferences.isLibrarySyncEnabled())
                }
            }
        }

        override fun onSharedPreferenceChanged(
            preferences: SharedPreferences,
            key: String?,
        ) {
            val librarySyncKey = appContext.getString(com.omnidroid.lib.R.string.pref_key_romm_library_sync_enable)

            when (key) {
                librarySyncKey ->
                    if (preferences.getBoolean(librarySyncKey, false)) {
                        RomMLibrarySyncWork.enqueueManualWork(appContext)
                    } else {
                        removeRemoteGames()
                    }
            }
        }
    }
