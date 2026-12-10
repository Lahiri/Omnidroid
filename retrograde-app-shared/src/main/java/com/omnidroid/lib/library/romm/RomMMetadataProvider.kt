package com.omnidroid.lib.library.romm

import com.omnidroid.lib.library.db.RetrogradeDatabase
import com.omnidroid.lib.library.metadata.ArcadeResolution
import com.omnidroid.lib.library.metadata.GameMetadata
import com.omnidroid.lib.library.metadata.GameMetadataProvider
import com.omnidroid.lib.library.scan.MetadataKey
import com.omnidroid.lib.savesync.romm.RomMConfig
import timber.log.Timber

/**
 * A metadata provider which delegates to the built-in catalog and applies the RomM identity on
 * top of it when the mirror table knows the rom (prefer-RomM). It is inactive when no RomM server
 * is configured, which for users without the integration is a cheap preferences read.
 */
class RomMMetadataProvider(
    private val romMConfig: RomMConfig,
    private val retrogradeDatabase: RetrogradeDatabase,
    private val delegate: GameMetadataProvider,
) : GameMetadataProvider {
    override val databaseVersion: Int
        get() = delegate.databaseVersion

    override suspend fun sliceStamps(): Map<String, String> = delegate.sliceStamps()

    override suspend fun describe(
        systemId: String,
        fallbackTitle: String,
        key: MetadataKey?,
        fileSize: Long,
    ): GameMetadata {
        val local = delegate.describe(systemId, fallbackTitle, key, fileSize)
        if (!romMConfig.isConfigured()) return local

        val romm = findRomMMetadata(fallbackTitle, systemId) ?: return local
        return GameMetadata(
            name = romm.name ?: local.name ?: fallbackTitle,
            system = local.system ?: romm.systemId,
            romName = local.romName,
            developer = local.developer,
            thumbnail = romm.coverUrl ?: local.thumbnail,
            rawTitle = local.rawTitle,
            matchMethod = local.matchMethod,
            thumbnailIndexed = local.thumbnailIndexed,
        )
    }

    override suspend fun resolveArcade(
        setName: String,
        memberCrcs: List<String>,
    ): ArcadeResolution? = delegate.resolveArcade(setName, memberCrcs)

    override suspend fun findCartridge(crc: String): GameMetadata? = delegate.findCartridge(crc)

    override suspend fun catalogSeed(
        systemId: String,
        lookupKey: String,
    ): String? = delegate.catalogSeed(systemId, lookupKey)

    /**
     * The scan-time lookup is by extensionless file name, scoped to the detected system; the
     * scanner's CRC key is a partial hash, which cannot be compared against the server's full
     * crc_hash (full hashes are only computed by save sync's RomMatcher, when they are needed).
     */
    private suspend fun findRomMMetadata(
        fallbackTitle: String,
        systemId: String,
    ) = runCatching {
        retrogradeDatabase.romMRomDao()
            .findByFsNameNoExt(fallbackTitle, systemId)
            .singleSystemMatch()
    }.onFailure {
        Timber.e(it, "RomM: metadata lookup failed")
    }.getOrNull()
}
