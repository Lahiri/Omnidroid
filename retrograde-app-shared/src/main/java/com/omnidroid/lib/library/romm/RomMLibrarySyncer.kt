package com.omnidroid.lib.library.romm

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.omnidroid.lib.library.SystemID
import com.omnidroid.lib.library.db.RetrogradeDatabase
import com.omnidroid.lib.library.db.entity.Game
import com.omnidroid.lib.library.db.entity.RomMRomEntity
import com.omnidroid.lib.savesync.romm.RomMClient
import com.omnidroid.lib.savesync.romm.RomMConfig
import com.omnidroid.lib.savesync.romm.RomMRom
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.util.Locale

/**
 * Synchronizes the roms of the connected RomM server into the local library, as virtual games
 * with a romm:// fileUri which are downloaded on demand when opened. No-op when no server is
 * configured, so users without the integration are unaffected.
 */
class RomMLibrarySyncer(
    private val appContext: Context,
    private val romMConfig: RomMConfig,
    private val retrogradeDatabase: RetrogradeDatabase,
) {
    private val mutex = Mutex()

    /** [enabledSystemIds] holds the Omnidroid systems the user selected; empty means all of them. */
    suspend fun syncLibrary(
        enabledSystemIds: Set<SystemID>,
        isActive: suspend () -> Boolean,
    ) = mutex.withLock {
        if (!isActive()) return@withLock

        val client = RomMClient(romMConfig.getServerUrl(), romMConfig.getApiToken())

        // Each rom carries the slugs of its platform, in both RomM conventions. Platforms which
        // are not supported by Omnidroid cores, or not selected, are ignored.
        val romsBySystem =
            client.getAllRoms(withExtra = true)
                .mapNotNull { rom ->
                    RomMPlatformMapper.mapToSystem(rom.platformSlug, rom.platformFsSlug)
                        ?.takeIf { enabledSystemIds.isEmpty() || it in enabledSystemIds }
                        ?.let { rom to it }
                }

        if (!isActive()) return@withLock
        updateMirror(romsBySystem)
        syncVirtualGames(romsBySystem)

        romMConfig.setLastLibrarySyncError(null)
        romMConfig.setLastLibrarySyncTimestamp(System.currentTimeMillis())
        Timber.i("RomM library sync completed with %d roms", romsBySystem.size)
    }

    /**
     * Virtual entries are a view of the server library: they are removed when the library sync is
     * disabled or the RomM server is disconnected, together with the stale mirror data. Downloaded
     * copies are ordinary local games and are never touched.
     */
    suspend fun removeRemoteGames(shouldRemove: suspend () -> Boolean) =
        mutex.withLock {
            if (!shouldRemove()) return@withLock
            retrogradeDatabase.withTransaction {
                retrogradeDatabase.gameDao().deleteRemoteGames()
                retrogradeDatabase.romMRomDao().deleteAll()
            }
            Timber.i("RomM remote games removed")
        }

    /** The whole mirror is rewritten at each sync: the server listing is its exact content. */
    private suspend fun updateMirror(romsBySystem: List<Pair<RomMRom, SystemID>>) {
        val entries = romsBySystem.map { (rom, system) -> rom.toEntity(system) }
        retrogradeDatabase.withTransaction {
            retrogradeDatabase.romMRomDao().deleteAll()
            retrogradeDatabase.romMRomDao().upsertAll(entries)
        }
    }

    private suspend fun syncVirtualGames(romsBySystem: List<Pair<RomMRom, SystemID>>) {
        val gameDao = retrogradeDatabase.gameDao()
        val romIds = romsBySystem.map { it.first.id }.toSet()

        // A local game with the same file name is the same rom: no virtual entry is created for it.
        val localGamesByKey = localGamesByKey(availableOnly = true)
        // A game whose file was deleted from the disk (the scanner marks it unavailable) reverts
        // to its remote entry: the dead row is replaced by the virtual one, which inherits its
        // user data — the reverse of the download merge.
        val deadGamesByKey = localGamesByKey(availableOnly = false)

        val existingRemoteGames =
            gameDao.selectRemoteGames().mapNotNull { game ->
                RomMUris.romId(game.fileUri)?.let { it to game }
            }.toMap()

        val now = System.currentTimeMillis()
        val toInsert = mutableListOf<Game>()
        val toUpdate = mutableListOf<Game>()
        val locallyAvailableRomIds = mutableSetOf<Int>()
        val replacedDeadGames = mutableListOf<Game>()

        for ((rom, system) in romsBySystem) {
            val localGame = matchLocalRom(rom, system, localGamesByKey)
            if (localGame != null) {
                locallyAvailableRomIds.add(rom.id)
                reconcileMetadata(rom, localGame)?.let { toUpdate.add(it) }
                continue
            }

            val game = rom.toVirtualGame(system, now)
            val existing = existingRemoteGames[rom.id]
            val deadGame = matchLocalRom(rom, system, deadGamesByKey)
            if (deadGame != null) replacedDeadGames.add(deadGame)

            if (existing == null) {
                toInsert.add(deadGame?.let { game.withUserDataOf(it) } ?: game)
            } else {
                var merged = existing.withUserDataOf(deadGame)
                if (
                    merged.fileName != game.fileName ||
                    merged.title != game.title ||
                    merged.systemId != game.systemId ||
                    merged.coverFrontUrl != game.coverFrontUrl
                ) {
                    // Preserve user data and any other columns attached to the remote entry.
                    merged =
                        merged.copy(
                            fileName = game.fileName,
                            title = game.title,
                            systemId = game.systemId,
                            coverFrontUrl = game.coverFrontUrl,
                            lastIndexedAt = now,
                        )
                }
                if (merged != existing) toUpdate.add(merged)
            }
        }

        // Virtual entries of roms which are gone from the server, are no longer selected, or have
        // been downloaded locally, are removed. Downloaded copies are ordinary local games and are
        // never touched.
        val toDelete =
            existingRemoteGames
                .filterKeys { it !in romIds || it in locallyAvailableRomIds }
                .values.toList()

        retrogradeDatabase.withTransaction {
            gameDao.insert(toInsert)
            gameDao.update(toUpdate)
            gameDao.delete(toDelete)
            gameDao.delete(replacedDeadGames)
        }
    }

    /**
     * The scanner never re-reads the metadata of games which are already in the database, and the
     * RomM identity is preferred over the built-in catalog when a server rom matches the local
     * file: the display name and cover are kept in sync with the server. User customizations
     * (custom name, custom cover) take precedence at display time and are never overwritten.
     */
    /**
     * Local games by (system, file name) key. The scanner indexes zipped roms with the name inside
     * the archive, so the document name is keyed too; data files identify local multi-part roms.
     */
    private suspend fun localGamesByKey(availableOnly: Boolean): Map<Pair<String, String>, Game> =
        buildMap {
            val localGames =
                retrogradeDatabase.gameDao().selectAll()
                    .filterNot { RomMUris.isRemoteUri(it.fileUri) }
                    .filter { it.isAvailable == availableOnly }
            val localGamesById = localGames.associateBy { it.id }
            localGames.forEach { game ->
                val sourceName = localDocumentName(appContext, Uri.parse(game.fileUri))
                localFileNames(game.fileName, sourceName).forEach { put(game.systemId to it, game) }
            }
            retrogradeDatabase.dataFileDao().selectAll().forEach { dataFile ->
                localGamesById[dataFile.gameId]?.let { game ->
                    put(
                        game.systemId to fileNameWithoutExtension(dataFile.fileName).lowercase(Locale.ROOT),
                        game,
                    )
                }
            }
        }

    private fun matchLocalRom(
        rom: RomMRom,
        system: SystemID,
        gamesByKey: Map<Pair<String, String>, Game>,
    ): Game? =
        gamesByKey[system.dbname to rom.fsName.lowercase(Locale.ROOT)]
            ?: gamesByKey[system.dbname to rom.fsNameNoExt.lowercase(Locale.ROOT)]

    /** Inherits the user data of [other] (a dead local row): remote values win only when set. */
    private fun Game.withUserDataOf(other: Game?): Game =
        if (other == null) {
            this
        } else {
            copy(
                lastPlayedAt = other.lastPlayedAt ?: lastPlayedAt,
                isFavorite = isFavorite || other.isFavorite,
                customName = other.customName ?: customName,
                customCoverPath = other.customCoverPath ?: customCoverPath,
                customCoverOrigin = if (other.customCoverPath != null) other.customCoverOrigin else customCoverOrigin,
            )
        }

    private fun reconcileMetadata(
        rom: RomMRom,
        localGame: Game,
    ): Game? {
        val name = rom.name ?: localGame.title
        val coverUrl = rom.smallCoverUrl(romMConfig.getServerUrl()) ?: localGame.coverFrontUrl
        if (name == localGame.title && coverUrl == localGame.coverFrontUrl) return null
        return localGame.copy(title = name, coverFrontUrl = coverUrl)
    }

    private fun RomMRom.toEntity(system: SystemID) =
        RomMRomEntity(
            romId = id,
            systemId = system.dbname,
            fsName = fsName,
            fsNameNoExt = fsNameNoExt,
            name = name,
            coverUrl = smallCoverUrl(romMConfig.getServerUrl()),
            crcHash = crcHash,
        )

    private fun RomMRom.toVirtualGame(
        system: SystemID,
        lastIndexedAt: Long,
    ) = Game(
        fileName = fsName,
        fileUri = RomMUris.remoteUri(id),
        title = name ?: fsNameNoExt,
        systemId = system.dbname,
        developer = null,
        coverFrontUrl = smallCoverUrl(romMConfig.getServerUrl()),
        lastIndexedAt = lastIndexedAt,
    )
}
