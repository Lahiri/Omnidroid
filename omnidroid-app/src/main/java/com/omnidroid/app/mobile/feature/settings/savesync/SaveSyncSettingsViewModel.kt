package com.omnidroid.app.mobile.feature.settings.savesync

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.omnidroid.app.shared.library.PendingOperationsMonitor
import com.omnidroid.app.shared.savesync.LemuroidMigrationManager
import com.omnidroid.app.shared.savesync.SaveBackupWork
import com.omnidroid.lib.library.CoreID
import com.omnidroid.lib.savesync.CloudSaveProviderInfo
import com.omnidroid.lib.savesync.ConflictResolution
import com.omnidroid.lib.savesync.SaveConflict
import com.omnidroid.lib.savesync.SaveSyncManager
import com.omnidroid.lib.savesync.romm.RomMConfig
import com.omnidroid.lib.savesync.romm.RomMSyncPreferences
import com.omnidroid.lib.storage.DirectoriesManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat

class SaveSyncSettingsViewModel(
    private val application: Application,
    private val saveSyncManager: SaveSyncManager,
    private val directoriesManager: DirectoriesManager,
    private val romMConfig: RomMConfig,
) : ViewModel() {
    private val migrationManager = LemuroidMigrationManager(application.applicationContext, directoriesManager)

    class Factory(
        private val application: Application,
        private val saveSyncManager: SaveSyncManager,
        private val directoriesManager: DirectoriesManager,
        private val romMConfig: RomMConfig,
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SaveSyncSettingsViewModel(application, saveSyncManager, directoriesManager, romMConfig) as T
        }
    }

    val saveSyncInProgress = PendingOperationsMonitor(getContext()).anySaveOperationInProgress()

    data class State(
        val isConfigured: Boolean = false,
        val savesSpace: String = "",
        val lastSyncInfo: String = "",
        val coreNames: List<String> = emptyList(),
        val coreVisibleNames: List<String> = emptyList(),
        val providers: List<CloudSaveProviderInfo> = emptyList(),
        val conflicts: List<SaveConflict> = emptyList(),
        val lemuroidStats: LemuroidMigrationManager.LemuroidSaveStats? = null,
        val rommConfigured: Boolean = false,
        val rommServerUrl: String = "",
        val rommLibrarySyncInfo: String = "",
    )

    private val refreshTick = MutableStateFlow(0)

    val uiState =
        flow {
            refreshTick.collect {
                emit(buildState())
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), State())

    fun refresh() {
        refreshTick.value += 1
    }

    fun signOut(providerId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            saveSyncManager.signOut(providerId)
            withContext(Dispatchers.Main) { refresh() }
        }
    }

    fun resolveConflict(
        conflictId: String,
        resolution: ConflictResolution,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            saveSyncManager.resolveConflict(conflictId, resolution)
            withContext(Dispatchers.Main) { refresh() }
        }
    }

    fun migrateFromLemuroid() {
        SaveBackupWork.enqueueLemuroidMigration(getContext())
        refresh()
    }

    private suspend fun buildState(): State = withContext(Dispatchers.IO) {
        val stats = withContext(Dispatchers.IO) {
            migrationManager.detectLemuroidSaves()
        }
        val rommConfigured = romMConfig.isConfigured()
        val rommLibrarySyncInfo =
            if (!rommConfigured) {
                ""
            } else {
                val error = romMConfig.getLastLibrarySyncError()
                if (error.isNotBlank()) {
                    getContext().getString(
                        com.omnidroid.R.string.romm_library_sync_last_failed,
                        error,
                    )
                } else {
                    val timestamp = romMConfig.getLastLibrarySyncTimestamp()
                    if (timestamp > 0) {
                        getContext().getString(
                            com.omnidroid.R.string.romm_library_sync_last_completed,
                            SimpleDateFormat.getDateTimeInstance().format(timestamp),
                        )
                    } else {
                        getContext().getString(com.omnidroid.R.string.romm_library_sync_never_synced)
                    }
                }
            }
        val lastSyncInfo =
            if (RomMSyncPreferences(getContext()).isSaveSyncBackend(romMConfig)) {
                val timestamp = romMConfig.getLastSyncTimestamp()
                if (timestamp > 0) {
                    SimpleDateFormat.getDateTimeInstance().format(timestamp)
                } else {
                    "-"
                }
            } else {
                saveSyncManager.getLastSyncInfo()
            }
        State(
            isConfigured = saveSyncManager.isConfigured() || rommConfigured,
            savesSpace = saveSyncManager.computeSavesSpace(),
            lastSyncInfo = lastSyncInfo,
            coreNames = CoreID.values().map { it.coreName },
            coreVisibleNames = CoreID.values().map { saveSyncManager.getDisplayNameForCore(getContext(), it) },
            providers = saveSyncManager.getProviders(),
            conflicts = saveSyncManager.getConflicts(),
            lemuroidStats = stats,
            rommConfigured = rommConfigured,
            rommServerUrl = if (rommConfigured) romMConfig.getServerUrl() else "",
            rommLibrarySyncInfo = rommLibrarySyncInfo,
        )
    }

    private fun getContext(): Context = application.applicationContext
}
