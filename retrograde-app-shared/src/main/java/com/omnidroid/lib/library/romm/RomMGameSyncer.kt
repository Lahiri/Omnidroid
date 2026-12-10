package com.omnidroid.lib.library.romm

import android.content.Context
import android.net.Uri
import com.omnidroid.common.kotlin.calculateMd5
import com.omnidroid.lib.library.db.RetrogradeDatabase
import com.omnidroid.lib.library.db.entity.Game
import com.omnidroid.lib.library.db.entity.RomMRomEntity
import com.omnidroid.lib.savesync.romm.RomMAsset
import com.omnidroid.lib.savesync.romm.RomMClient
import com.omnidroid.lib.savesync.romm.RomMConfig
import com.omnidroid.lib.savesync.romm.RomMSaveSyncManager
import com.omnidroid.lib.savesync.romm.RomMatcher
import com.omnidroid.lib.savesync.romm.newestSaveByRom
import com.omnidroid.lib.storage.DirectoriesManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

/**
 * Syncs the saves and states of a single game with the RomM server, right before it is started and
 * after a session ends: like Steam, only the game being played is synced, which keeps it fast and
 * avoids syncing games which are never run. The rom is looked up in the local `romm_roms` mirror,
 * so no library listing is needed; games which are not on the server are left untouched.
 * Conflicts follow the same last-write-wins policy as the full save sync.
 */
class RomMGameSyncer(
    private val appContext: Context,
    private val romMConfig: RomMConfig,
    private val retrogradeDatabase: RetrogradeDatabase,
    private val directoriesManager: DirectoriesManager,
) {
    suspend fun syncGame(
        game: Game,
        coreName: String,
        syncStates: Boolean,
    ): Unit =
        withContext(Dispatchers.IO) {
            runCatching {
                if (!romMConfig.isConfigured()) return@runCatching
                val rom = findMirrorRom(game) ?: return@runCatching
                val client = RomMClient(romMConfig.getServerUrl(), romMConfig.getApiToken())

                val saveFile = File(directoriesManager.getSavesDirectory(), "${game.saveBaseName()}.srm")
                val remoteSaves = client.getSavesForRom(rom.romId)
                // Saves are portable across clients: the newest save of the rom wins, even when it
                // was created by the RomM web player under another name. Uploads always go to the
                // canonical name, so saves created by other clients are left untouched.
                val canonicalName = "${rom.fsNameNoExt}.srm"
                val newestSave = newestSaveByRom(remoteSaves)[rom.romId]
                val canonicalSave = latestAsset(remoteSaves, canonicalName)
                syncFile(client, saveFile, newestSave, canonicalSave, canonicalName, rom.romId, null)

                if (syncStates) {
                    syncStates(client, rom, game, coreName)
                }
            }.onFailure { Timber.e(it, "RomM: per-game sync failed for ${game.fileName}") }
        }

    private suspend fun syncStates(
        client: RomMClient,
        rom: RomMRomEntity,
        game: Game,
        coreName: String,
    ) {
        val localDirectory = File(directoriesManager.getStatesDirectory(), coreName)
        val localBase = game.fileName
        val remoteBase = "${rom.fsNameNoExt}.$coreName"

        // The set of state suffixes is the union of the local and the remote ones.
        val remoteBySuffix = client
            .getStatesForRom(rom.romId)
            .mapNotNull { asset -> stateSuffix(asset.fileName, remoteBase)?.let { it to asset } }
            .toMap()
        val localSuffixes =
            localDirectory.listFiles().orEmpty()
                .mapNotNull { file -> stateSuffix(file.name, localBase)?.takeIf { file.isFile } }

        (localSuffixes.toSet() + remoteBySuffix.keys).forEach { suffix ->
            val localFile = File(localDirectory, localBase + suffix)
            val remoteAsset = remoteBySuffix[suffix]
            syncFile(client, localFile, remoteAsset, remoteAsset, remoteBase + suffix, rom.romId, coreName)
        }
    }

    /**
     * Syncs one local file with its remote counterpart: the newer one wins, and equal content is
     * detected by hash so that timestamps get aligned without any transfer.
     *
     * @param remoteAsset the remote asset this local file competes with: the newest save of the rom
     * for saves (created by any client), or the exact-name asset for states.
     * @param uploadAsset the remote asset an upload updates: always the exact-name asset, so saves
     * created by other clients are never overwritten (null means the upload creates a new one).
     */
    private suspend fun syncFile(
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
            if (localExists) uploadFile(client, localFile, remoteFileName, romId, emulator, uploadAsset?.id)
            return
        }

        val remoteUpdatedAt = RomMSaveSyncManager.parseTimestamp(remoteAsset.updatedAt) ?: return

        if (!localExists) {
            if (remoteAsset.fileSizeBytes != 0L) downloadFile(client, remoteAsset, emulator != null, localFile)
            return
        }

        val localUpdatedAt = localFile.lastModified()
        if (remoteUpdatedAt == localUpdatedAt) return

        if (remoteAsset.contentHash != null &&
            runCatching { localFile.calculateMd5() }.getOrNull().equals(remoteAsset.contentHash, true)
        ) {
            localFile.setLastModified(remoteUpdatedAt)
            return
        }

        if (remoteUpdatedAt < localUpdatedAt) {
            uploadFile(client, localFile, remoteFileName, romId, emulator, uploadAsset?.id)
        } else {
            downloadFile(client, remoteAsset, emulator != null, localFile)
        }
    }

    private suspend fun uploadFile(
        client: RomMClient,
        localFile: File,
        remoteFileName: String,
        romId: Int,
        emulator: String?,
        existingAssetId: Int?,
    ) {
        val uploaded =
            if (emulator != null) {
                client.uploadState(localFile, remoteFileName, romId, emulator, existingAssetId)
            } else {
                client.uploadSave(localFile, remoteFileName, romId, existingAssetId)
            }
        RomMSaveSyncManager.parseTimestamp(uploaded?.updatedAt)?.let { localFile.setLastModified(it) }
    }

    private suspend fun downloadFile(
        client: RomMClient,
        asset: RomMAsset,
        isState: Boolean,
        localFile: File,
    ) {
        client.downloadAsset(asset, isState, localFile)
        RomMSaveSyncManager.parseTimestamp(asset.updatedAt)?.let { localFile.setLastModified(it) }
    }

    private suspend fun findMirrorRom(game: Game): RomMRomEntity? {
        val dao = retrogradeDatabase.romMRomDao()
        val documentName = localDocumentName(appContext, Uri.parse(game.fileUri))
        return dao.findByFsName(game.fileName, game.systemId).singleSystemMatch()
            ?: dao.findByFsNameNoExt(fileNameWithoutExtension(game.fileName), game.systemId).singleSystemMatch()
            ?: documentName?.takeIf { it != game.fileName }?.let { name ->
                dao.findByFsName(name, game.systemId).singleSystemMatch()
                    ?: dao.findByFsNameNoExt(fileNameWithoutExtension(name), game.systemId).singleSystemMatch()
            }
    }

    private fun latestAsset(
        assets: List<RomMAsset>,
        fileName: String,
    ): RomMAsset? =
        assets
            .filter { it.fileName.equals(fileName, ignoreCase = true) }
            .maxByOrNull { RomMSaveSyncManager.parseTimestamp(it.updatedAt) ?: 0 }
}

/** The local name of a save file, following the same scheme as the full sync. */
internal fun Game.saveBaseName(): String = RomMatcher.localBaseName(this, isState = false)

/**
 * Splits a state file name into the suffix which follows [base], or null when the file does not
 * belong to that base. Mirrors the states manager's `<game>.state|.slotN` scheme, including metadata.
 */
internal fun stateSuffix(
    fileName: String,
    base: String,
): String? {
    if (!fileName.startsWith(base, ignoreCase = true)) return null
    val match = STATE_SUFFIX_REGEX.find(fileName) ?: return null
    if (match.range.first != base.length) return null
    return match.value
}

private val STATE_SUFFIX_REGEX = Regex("\\.(state|slot\\d+)(\\.metadata)?$", RegexOption.IGNORE_CASE)
