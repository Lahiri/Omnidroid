package com.omnidroid.lib.savesync.romm

import android.content.Context
import com.omnidroid.common.kotlin.calculateMd5
import com.omnidroid.lib.library.CoreID
import com.omnidroid.lib.library.db.RetrogradeDatabase
import com.omnidroid.lib.library.romm.RomMUris
import com.omnidroid.lib.storage.DirectoriesManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Standalone save/state sync backend for self-hosted RomM instances, based on the classic
 * saves/states endpoints. Files are matched to ROMs by filename first, and by rom hashes as a
 * fallback. Conflicts are resolved with last-write-wins. It is deliberately not a
 * [com.omnidroid.lib.savesync.SaveSyncManager]: it is mutually exclusive with the folder-based
 * cloud providers and dispatched by the save sync workers when the RomM backend is selected.
 */
class RomMSaveSyncManager(
    private val appContext: Context,
    private val directoriesManager: DirectoriesManager,
    private val retrogradeDatabase: RetrogradeDatabase,
    private val romMConfig: RomMConfig,
) {
    private val syncMutex = Mutex()

    fun isConfigured(): Boolean = romMConfig.isConfigured()

    suspend fun sync(cores: Set<CoreID>): Unit =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                runCatching {
                    performSync(cores)
                }.onFailure {
                    Timber.e(it, "Error while performing RomM save sync.")
                }
            }
        }

    private suspend fun performSync(cores: Set<CoreID>) {
        if (!romMConfig.isConfigured()) return

        val client = RomMClient(romMConfig.getServerUrl(), romMConfig.getApiToken())
        // Remote library entries (romm:// uris) have no local files: they never take part in the
        // save/state sync.
        val games = retrogradeDatabase.gameDao().selectAll().filterNot { RomMUris.isRemoteUri(it.fileUri) }
        val romMatcher = RomMatcher(appContext, client.getAllRoms(withExtra = true), games)

        syncFolder(
            client = client,
            localDirectory = directoriesManager.getSavesDirectory(),
            remoteAssets = client.getAllSaves(),
            romMatcher = romMatcher,
            emulator = null,
        )

        if (cores.isNotEmpty()) {
            val remoteStates = client.getAllStates()
            cores.forEach { core ->
                syncFolder(
                    client = client,
                    localDirectory = File(directoriesManager.getStatesDirectory(), core.coreName),
                    remoteAssets = remoteStates,
                    romMatcher = romMatcher,
                    emulator = core.coreName,
                )
            }
        }

        romMConfig.setLastSyncTimestamp(System.currentTimeMillis())
    }

    /** Syncs a local folder of saves (emulator is null) or states against the corresponding remote assets. */
    private suspend fun syncFolder(
        client: RomMClient,
        localDirectory: File,
        remoteAssets: List<RomMAsset>,
        romMatcher: RomMatcher,
        emulator: String?,
    ) {
        val isState = emulator != null

        // In case the server returns multiple versions for the same asset, only the latest one is synced.
        val remoteAssetsByKey =
            remoteAssets
                .groupBy { assetKey(it.romId, it.fileName) }
                .mapValues { (_, versions) -> versions.maxBy { parseTimestamp(it.updatedAt) ?: 0L } }

        // Saves are portable across clients: the RomM web player stores its saves as
        // "<rom> [<timestamp>].srm", and they are valid SRAM images too. So every save of a rom
        // competes for the single local save slot, and the newest one wins. States are not
        // portable across cores, so they keep the exact-name match.
        val remoteSaveByRom = if (isState) emptyMap() else newestSaveByRom(remoteAssets)

        val handledKeys = mutableSetOf<Pair<Int, String>>()
        val handledRoms = mutableSetOf<Int>()

        localDirectory.listFiles().orEmpty()
            .filter { it.isFile && it.length() > 0 }
            .forEach { localFile ->
                val (baseName, suffix) = splitFileName(localFile.name, isState) ?: return@forEach
                val game = romMatcher.findGameForLocalFile(baseName, isState) ?: return@forEach
                val rom = romMatcher.findRomForGame(game) ?: return@forEach
                val remoteFileName = "${remoteBaseName(rom, emulator)}$suffix"
                val key = assetKey(rom.id, remoteFileName)
                handledKeys.add(key)
                if (!isState) handledRoms.add(rom.id)

                runCatching {
                    val competingRemote = if (isState) remoteAssetsByKey[key] else remoteSaveByRom[rom.id]
                    syncAssetFile(
                        client = client,
                        localFile = localFile,
                        remoteAsset = competingRemote,
                        uploadAsset = remoteAssetsByKey[key],
                        remoteFileName = remoteFileName,
                        romId = rom.id,
                        emulator = emulator,
                    )
                }.onFailure {
                    Timber.e(it, "RomM: failed to sync $localFile")
                }
            }

        if (!isState) {
            // A rom whose save was never handled locally gets its newest remote save downloaded
            // (e.g. the user played on the RomM web player and never launched the game here).
            remoteSaveByRom
                .filterKeys { it !in handledRoms }
                .values
                .filter { it.fileSizeBytes != 0L }
                .forEach { asset ->
                    val rom = romMatcher.getRomById(asset.romId) ?: return@forEach
                    val game = romMatcher.findGameForRom(rom.id) ?: return@forEach
                    val localFile = File(localDirectory, "${RomMatcher.localBaseName(game, false)}.srm")

                    // Never overwrite a local file which could not be paired with its remote
                    // counterpart. An empty local file (e.g. created by launching a freshly
                    // downloaded game) is worthless: the remote save is downloaded over it.
                    if (localFile.exists() && localFile.length() > 0L) return@forEach

                    runCatching {
                        Timber.i("RomM: downloading remote-only file ${asset.fileName}")
                        downloadAsset(client, asset, isState, localFile)
                    }.onFailure {
                        Timber.e(it, "RomM: failed to download ${asset.fileName}")
                    }
                }
            return
        }

        remoteAssetsByKey
            .filterKeys { it !in handledKeys }
            .values
            .filter { it.fileSizeBytes != 0L }
            .forEach { asset ->
                val localFile = computeLocalFile(asset, romMatcher, localDirectory, emulator) ?: return@forEach

                // Never overwrite a local file which could not be paired with its remote counterpart.
                if (localFile.exists() && localFile.length() > 0L) return@forEach

                runCatching {
                    Timber.i("RomM: downloading remote-only file ${asset.fileName}")
                    downloadAsset(client, asset, isState, localFile)
                }.onFailure {
                    Timber.e(it, "RomM: failed to download ${asset.fileName}")
                }
            }
    }

    private fun assetKey(
        romId: Int,
        fileName: String,
    ) = romId to fileName.lowercase(Locale.ROOT)

    /**
     * Only the state assets which follow Omnidroid's own naming scheme are downloaded, since states
     * are not portable across cores. Assets created by other clients (e.g. the RomM web player
     * snapshots) are left untouched on the server. Saves go through the newest-save-wins rule in
     * syncFolder instead.
     */
    private fun computeLocalFile(
        asset: RomMAsset,
        romMatcher: RomMatcher,
        localDirectory: File,
        emulator: String?,
    ): File? {
        val isState = emulator != null
        val rom = romMatcher.getRomById(asset.romId) ?: return null
        val (baseName, suffix) = splitFileName(asset.fileName, isState) ?: return null
        if (!baseName.equals(remoteBaseName(rom, emulator), ignoreCase = true)) return null

        // The local file name is derived from the local game file name, which may differ from the remote one.
        val game = romMatcher.findGameForRom(rom.id) ?: return null
        return File(localDirectory, "${RomMatcher.localBaseName(game, isState)}$suffix")
    }

    /**
     * States are not portable across cores, so the core is part of the remote state name. The server
     * identifies assets by name, and doesn't reliably keep the emulator, so this keeps them separated.
     */
    private fun remoteBaseName(
        rom: RomMRom,
        emulator: String?,
    ): String = if (emulator != null) "${rom.fsNameNoExt}.$emulator" else rom.fsNameNoExt

    companion object {
        // Mirrors the naming scheme of SavesManager (<game>.srm) and StatesManager (<game.ext>.state/.slotN).
        // State metadata (states version, disk index) is required to load a state, so it's synced as well.
        private val SAVE_SUFFIX_REGEX = Regex("\\.srm$")
        private val STATE_SUFFIX_REGEX = Regex("\\.(state|slot\\d+)(\\.metadata)?$")

        // ISO 8601, as returned by RomM (e.g. 2024-05-01T12:34:56.123456+00:00).
        private val TIMESTAMP_REGEX =
            Regex("(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2})(?:\\.\\d+)?(Z|[+-]\\d{2}:?\\d{2})?")

        /** Splits a save/state file name into its base name and its suffix, or null if it doesn't match. */
        private fun splitFileName(
            fileName: String,
            isState: Boolean,
        ): Pair<String, String>? {
            val regex = if (isState) STATE_SUFFIX_REGEX else SAVE_SUFFIX_REGEX
            val match = regex.find(fileName) ?: return null
            return fileName.substring(0, match.range.first) to match.value
        }

        /**
         * Syncs one local file with its remote counterpart: the newer one wins, and equal content is
         * detected by hash so that timestamps get aligned without any transfer. Shared by the full
         * save sync and the per-game session sync.
         *
         * @param remoteAsset the remote asset this local file competes with: the newest save of the rom
         * for saves (created by any client), or the exact-name asset for states.
         * @param uploadAsset the remote asset an upload updates: always the exact-name asset, so saves
         * created by other clients are never overwritten (null means the upload creates a new one).
         */
        internal suspend fun syncAssetFile(
            client: RomMClient,
            localFile: File,
            remoteAsset: RomMAsset?,
            uploadAsset: RomMAsset?,
            remoteFileName: String,
            romId: Int,
            emulator: String?,
        ) {
            val localExists = localFile.isFile && localFile.length() > 0L

            if (remoteAsset == null) {
                if (localExists) {
                    Timber.i("RomM: uploading local-only file $localFile")
                    uploadAsset(client, localFile, remoteFileName, romId, emulator, uploadAsset?.id)
                }
                return
            }

            val remoteUpdatedAt = parseTimestamp(remoteAsset.updatedAt) ?: return

            if (!localExists) {
                if (remoteAsset.fileSizeBytes != 0L) {
                    Timber.i("RomM: downloading remote-only file ${remoteAsset.fileName}")
                    downloadAsset(client, remoteAsset, emulator != null, localFile)
                }
                return
            }

            val localUpdatedAt = localFile.lastModified()
            if (remoteUpdatedAt == localUpdatedAt) return

            if (isSameContent(remoteAsset, localFile)) {
                // Align the timestamps, so that the next sync doesn't need to compare the content again.
                localFile.setLastModified(remoteUpdatedAt)
                return
            }

            if (remoteUpdatedAt < localUpdatedAt) {
                Timber.i("RomM: uploading updated file $localFile")
                uploadAsset(client, localFile, remoteFileName, romId, emulator, uploadAsset?.id)
            } else if (remoteAsset.fileSizeBytes != 0L) {
                Timber.i("RomM: downloading updated file $localFile")
                downloadAsset(client, remoteAsset, emulator != null, localFile)
            }
        }

        internal suspend fun downloadAsset(
            client: RomMClient,
            asset: RomMAsset,
            isState: Boolean,
            localFile: File,
        ) {
            client.downloadAsset(asset, isState, localFile)
            parseTimestamp(asset.updatedAt)?.let { localFile.setLastModified(it) }
        }

        private suspend fun uploadAsset(
            client: RomMClient,
            localFile: File,
            remoteFileName: String,
            romId: Int,
            emulator: String?,
            existingAssetId: Int?,
        ) {
            val uploadedAsset =
                if (emulator != null) {
                    client.uploadState(localFile, remoteFileName, romId, emulator, existingAssetId)
                } else {
                    client.uploadSave(localFile, remoteFileName, romId, existingAssetId)
                }

            // Stamp the local file with the server timestamp, so that the next sync is a no-op.
            parseTimestamp(uploadedAsset?.updatedAt)?.let { localFile.setLastModified(it) }
        }

        private fun isSameContent(
            remoteAsset: RomMAsset,
            localFile: File,
        ): Boolean {
            val remoteHash = remoteAsset.contentHash ?: return false
            return runCatching { localFile.calculateMd5() }
                .getOrNull()
                .equals(remoteHash, ignoreCase = true)
        }

        /**
         * java.time is not available on all the supported API levels, so timestamps are parsed manually.
         * Fractional seconds are dropped: a freshly created asset is returned with sub-second precision,
         * but it is listed with whole seconds afterwards, which would otherwise look like a remote change.
         */
        internal fun parseTimestamp(timestamp: String?): Long? {
            val match = timestamp?.let { TIMESTAMP_REGEX.matchEntire(it) } ?: return null
            val (dateTime, offset) = match.destructured

            val format =
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
            val seconds = runCatching { format.parse(dateTime) }.getOrNull()?.time ?: return null

            val offsetMillis =
                if (offset.isEmpty() || offset == "Z") {
                    0L
                } else {
                    val digits = offset.drop(1).replace(":", "")
                    val minutes = digits.take(2).toLong() * 60 + digits.drop(2).toLong()
                    (if (offset.startsWith("-")) -minutes else minutes) * 60_000
                }

            return seconds - offsetMillis
        }
    }
}

/**
 * The newest non-empty save of each rom, across all clients' naming schemes: saves are portable
 * across clients (the RomM web player stores them as "<rom> [<timestamp>].srm"), so they all
 * compete for the single local save slot and the newest one wins.
 */
internal fun newestSaveByRom(assets: List<RomMAsset>): Map<Int, RomMAsset> =
    assets
        .filter { it.fileSizeBytes != 0L }
        .groupBy { it.romId }
        .mapValues { (_, versions) ->
            versions.maxBy { RomMSaveSyncManager.parseTimestamp(it.updatedAt) ?: 0 }
        }
