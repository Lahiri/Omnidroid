package com.omnidroid.lib.savesync.romm

import android.content.Context
import android.net.Uri
import com.omnidroid.lib.library.db.entity.Game
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipInputStream

/**
 * Matches local games to remote RomM ROMs, first by file name and then by hashes. Multi-part ROMs
 * (cue/bin, m3u) don't have rom-level hashes on the server, so the hashes of their individual
 * files are used as an additional fallback.
 */
class RomMatcher(
    private val appContext: Context,
    remoteRoms: List<RomMRom>,
    games: List<Game>,
) {
    private val romsById = remoteRoms.associateBy { it.id }
    private val romsByFileName = remoteRoms.associateBy { it.fsName.lowercase(Locale.ROOT) }
    private val romsByFileNameNoExt = remoteRoms.associateBy { it.fsNameNoExt.lowercase(Locale.ROOT) }
    private val romsByHash =
        remoteRoms
            .flatMap { rom -> listOfNotNull(rom.sha1Hash, rom.md5Hash, rom.crcHash).map { it.lowercase(Locale.ROOT) to rom } }
            .toMap()
    private val romsByFileHash =
        remoteRoms
            .flatMap { rom ->
                rom.files.flatMap { file ->
                    listOfNotNull(file.sha1Hash, file.md5Hash, file.crcHash).map { it.lowercase(Locale.ROOT) to rom }
                }
            }
            .toMap()

    private val gamesByStateName = games.associateBy { localBaseName(it, isState = true) }
    private val gamesBySaveName = games.associateBy { localBaseName(it, isState = false) }

    private val romsByGameId = mutableMapOf<Int, RomMRom?>()

    private val gamesByRomIdFromName by lazy {
        games.mapNotNull { game -> matchByName(game)?.let { it.id to game } }.toMap()
    }

    // Hashing requires reading whole rom files, so it's done only if name matching is not enough.
    private val gamesByRomIdFromHash by lazy {
        games.mapNotNull { game -> findRomForGame(game)?.let { it.id to game } }.toMap()
    }

    fun getRomById(id: Int): RomMRom? = romsById[id]

    fun findGameForLocalFile(
        baseName: String,
        isState: Boolean,
    ): Game? = if (isState) gamesByStateName[baseName] else gamesBySaveName[baseName]

    fun findGameForRom(romId: Int): Game? = gamesByRomIdFromName[romId] ?: gamesByRomIdFromHash[romId]

    fun findRomForGame(game: Game): RomMRom? {
        if (game.id !in romsByGameId) {
            romsByGameId[game.id] = matchByName(game) ?: matchByHash(game)
        }
        return romsByGameId[game.id]
    }

    private fun matchByName(game: Game): RomMRom? {
        val name = game.fileName.lowercase(Locale.ROOT)
        return romsByFileName[name] ?: romsByFileNameNoExt[name.substringBeforeLast(".")]
    }

    private fun matchByHash(game: Game): RomMRom? {
        if (romsByHash.isEmpty() && romsByFileHash.isEmpty()) return null
        val (crc32, md5, sha1) = calculateGameHashes(game) ?: return null
        return romsByHash[sha1] ?: romsByHash[md5] ?: romsByHash[crc32]
            ?: romsByFileHash[sha1] ?: romsByFileHash[md5] ?: romsByFileHash[crc32]
    }

    /** Computes crc32/md5/sha1 of a game file, or of its first entry for zip files. */
    private fun calculateGameHashes(game: Game): Triple<String, String, String>? {
        return runCatching {
            appContext.contentResolver.openInputStream(Uri.parse(game.fileUri))?.use { inputStream ->
                if (game.fileName.endsWith(".zip", ignoreCase = true)) {
                    ZipInputStream(inputStream).use { zipStream ->
                        zipStream.nextEntry ?: throw RomMException("Empty zip file ${game.fileName}")
                        calculateHashesForStream(zipStream)
                    }
                } else {
                    calculateHashesForStream(inputStream)
                }
            }
        }.getOrNull()
    }

    private fun calculateHashesForStream(stream: InputStream): Triple<String, String, String> {
        val crc32 = CRC32()
        val md5Digest = MessageDigest.getInstance("MD5")
        val sha1Digest = MessageDigest.getInstance("SHA-1")
        val buffer = ByteArray(64 * 1024)

        var bytesRead: Int
        while (stream.read(buffer).also { bytesRead = it } != -1) {
            crc32.update(buffer, 0, bytesRead)
            md5Digest.update(buffer, 0, bytesRead)
            sha1Digest.update(buffer, 0, bytesRead)
        }

        val crc = "%08x".format(crc32.value)
        val md5 = md5Digest.digest().joinToString("") { "%02x".format(it) }
        val sha1 = sha1Digest.digest().joinToString("") { "%02x".format(it) }
        return Triple(crc, md5, sha1)
    }

    companion object {
        /**
         * Mirrors the naming scheme of the saves manager (<game>.srm) and the states manager
         * (<game.ext>.state/.slotN).
         */
        internal fun localBaseName(
            game: Game,
            isState: Boolean,
        ): String = if (isState) game.fileName else game.fileName.substringBeforeLast(".")
    }
}
