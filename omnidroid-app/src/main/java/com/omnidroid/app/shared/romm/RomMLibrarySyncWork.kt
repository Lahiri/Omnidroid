package com.omnidroid.app.shared.romm

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.omnidroid.R
import com.omnidroid.app.mobile.shared.NotificationsManager
import com.omnidroid.app.utils.android.createSyncForegroundInfo
import com.omnidroid.lib.library.SystemID
import com.omnidroid.lib.library.romm.RomMLibrarySyncer
import com.omnidroid.lib.savesync.romm.RomMConfig
import com.omnidroid.lib.savesync.romm.RomMException
import com.omnidroid.lib.savesync.romm.RomMSyncPreferences
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * A worker which synchronizes the remote RomM library. It only runs when the server is paired
 * and the library sync is enabled, and it is piggybacked on every library refresh: the library
 * scan, the manual sync action, and the periodic save sync.
 */
@HiltWorker
class RomMLibrarySyncWork
    @AssistedInject
    constructor(
        @Assisted context: Context,
        @Assisted workerParams: WorkerParameters,
        private val romMLibrarySyncer: RomMLibrarySyncer,
        private val romMConfig: RomMConfig,
    ) : CoroutineWorker(context, workerParams) {
        override suspend fun doWork(): Result {
            val preferences = RomMSyncPreferences(applicationContext)

            if (!isActive(preferences)) {
                return Result.success()
            }

            displayNotification()

            try {
                romMLibrarySyncer.syncLibrary(resolveEnabledSystems(preferences)) { isActive(preferences) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.e(e, "Error in RomM library sync")
                romMConfig.setLastLibrarySyncError(describeError(e))
            }

            return Result.success()
        }

        private suspend fun isActive(preferences: RomMSyncPreferences): Boolean =
            romMConfig.isConfigured() && preferences.isLibrarySyncEnabled()

        private fun resolveEnabledSystems(preferences: RomMSyncPreferences): Set<SystemID> {
            val selectedSystems = preferences.librarySyncSystems()
            if (selectedSystems.isEmpty()) return SystemID.values().toSet()
            return SystemID.values().filter { it.dbname in selectedSystems }.toSet()
        }

        /** A missing scope must be actionable: the user is told to re-pair the server. */
        private fun describeError(e: Throwable): String =
            if (e is RomMException && (e.code == 401 || e.code == 403)) {
                applicationContext.getString(R.string.romm_insufficient_scopes)
            } else {
                e.message ?: e.javaClass.simpleName
            }

        private fun displayNotification() {
            val notificationsManager = NotificationsManager(applicationContext)
            val foregroundInfo =
                createSyncForegroundInfo(
                    NotificationsManager.ROMM_LIBRARY_SYNC_NOTIFICATION_ID,
                    notificationsManager.romMLibrarySyncNotification(),
                )
            setForegroundAsync(foregroundInfo)
        }

        companion object {
            fun enqueueManualWork(applicationContext: Context) {
                WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                    UNIQUE_WORK_ID,
                    ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<RomMLibrarySyncWork>().build(),
                )
            }

            val UNIQUE_WORK_ID: String = RomMLibrarySyncWork::class.java.simpleName
        }
    }
