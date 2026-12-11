package com.omnidroid.app.shared.game

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.room.withTransaction
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.omnidroid.R
import com.omnidroid.app.shared.library.LibraryIndexScheduler
import com.omnidroid.app.tv.shared.TVHelper
import com.omnidroid.common.displayToast
import com.omnidroid.lib.library.GameSystem
import com.omnidroid.lib.library.db.RetrogradeDatabase
import com.omnidroid.lib.library.db.entity.Game
import com.omnidroid.lib.library.romm.RomMUris
import com.omnidroid.lib.savesync.romm.RomMClient
import com.omnidroid.lib.savesync.romm.RomMConfig
import com.omnidroid.lib.savesync.romm.RomMException
import com.omnidroid.lib.savesync.romm.RomMRom
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.inject.Inject

/**
 * Downloads a remote RomM game into the primary scan directory and launches it once the library
 * has been re-indexed. Opened instead of the emulator when a game with a romm:// fileUri is played.
 */
@AndroidEntryPoint
class RomMRomDownloadActivity : androidx.activity.ComponentActivity() {
    @Inject
    lateinit var retrogradeDatabase: RetrogradeDatabase

    @Inject
    lateinit var romMConfig: RomMConfig

    @Inject
    lateinit var gameLauncher: GameLauncher

    private lateinit var game: Game
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        game =
            intent.getSerializableExtra(EXTRA_GAME) as? Game
                ?: return finish()
        if (!RomMUris.isRemoteUri(game.fileUri)) return finish()

        setContentView(buildContentView())
        displayConfirmation()
    }

    private fun displayConfirmation() {
        MaterialAlertDialogBuilder(this)
            .setTitle(game.displayName)
            .setMessage(getString(R.string.romm_download_confirm, game.displayName))
            .setPositiveButton(R.string.ok) { _, _ -> startDownload() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun startDownload() {
        statusText.isVisible = true
        progressBar.isVisible = true

        lifecycleScope.launch {
            try {
                performDownload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "RomM rom download failed")
                displayToast(getString(R.string.romm_download_failed, e.message ?: e.javaClass.simpleName))
                finish()
            }
        }
    }

    private suspend fun performDownload() {
        if (!romMConfig.isConfigured()) throw RomMException("RomM is not configured")
        val client = RomMClient(romMConfig.getServerUrl(), romMConfig.getApiToken())
        val romId = RomMUris.romId(game.fileUri) ?: throw RomMException("Invalid romm uri")
        val rom = client.getRom(romId)
        val directory = resolveTargetDirectory(game.systemId) ?: throw RomMException(getString(R.string.romm_download_no_folder))

        withContext(Dispatchers.IO) {
            val pending = mutableListOf<PendingFile>()

            try {
                // Each file is downloaded through the per-file route, which is what the RomM web
                // UI's per-file download uses. The rom-level zip download is served broken (a tiny
                // corrupt archive) by some RomM builds, so it is only a fallback for servers
                // without the per-file route.
                if (!downloadFilesIndividually(client, romId, rom, directory, pending)) {
                    downloadRomLevelContent(client, romId, rom, directory, pending)
                }

                finalizeFiles(directory, pending)
            } catch (e: Throwable) {
                withContext(NonCancellable) { pending.filterNot { it.finalized }.forEach { it.temp.delete() } }
                throw e
            }
        }

        // The rom is downloaded as a plain local file: the library is re-indexed so the game
        // becomes an ordinary local entry.
        setStatusText(getString(R.string.romm_download_indexing))
        LibraryIndexScheduler.scheduleLibrarySync(applicationContext)

        val scannedFileUri =
            withContext(Dispatchers.IO) {
                findScannedFileUri(directory, rom.files.mapNotNull { it.fileName }, rom.fsName)
            }

        val scannedGame =
            if (scannedFileUri == null) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    withTimeoutOrNull(RESCAN_TIMEOUT_MS) {
                        retrogradeDatabase.gameDao().selectByFileUriAsFlow(scannedFileUri)
                            .filterNotNull()
                            .first()
                    }
                }
            }

        if (scannedGame == null) {
            displayToast(getString(R.string.romm_download_complete))
            finish()
            return
        }

        // The virtual entry is replaced by the scanned local game, keeping the data the user
        // attached to it while it was not local, and the data of a local copy which the download
        // just replaced.
        val mergedGame =
            scannedGame.copy(
                lastPlayedAt = game.lastPlayedAt ?: scannedGame.lastPlayedAt,
                isFavorite = scannedGame.isFavorite || game.isFavorite,
                customName = game.customName ?: scannedGame.customName,
                customCoverPath = game.customCoverPath ?: scannedGame.customCoverPath,
                customCoverOrigin =
                    if (game.customCoverPath != null) game.customCoverOrigin else scannedGame.customCoverOrigin,
            )
        withContext(Dispatchers.IO) {
            retrogradeDatabase.withTransaction {
                retrogradeDatabase.gameDao().update(mergedGame)
                retrogradeDatabase.gameDao().delete(listOf(game))
            }
        }

        gameLauncher.launchGameAsync(this, mergedGame, true, TVHelper.isTV(applicationContext))
        finish()
    }

    /**
     * A rom file which is fully written with a temporary name and only renamed at the end: an
     * interrupted download never leaves a truncated rom behind, which the scanner would index as
     * a playable local game.
     */
    private class PendingFile(
        val temp: DocumentFile,
        val fileName: String,
    ) {
        var finalized = false
    }

    private suspend fun writeTempFile(
        directory: DocumentFile,
        fileName: String,
        input: InputStream,
        size: Long,
    ): PendingFile =
        withContext(Dispatchers.IO) {
            val tempName = ".${UUID.randomUUID()}.rommtmp"
            val temp =
                directory.createFile(MIME, tempName)
                    ?: throw RomMException("Cannot create file $fileName")

            try {
                val outputStream =
                    contentResolver.openOutputStream(temp.uri, "wt")
                        ?: contentResolver.openOutputStream(temp.uri, "w")
                        ?: throw RomMException("Cannot write file $fileName")

                outputStream.use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    var lastPercent = -1L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        copied += read
                        if (size > 0) {
                            val percent = (copied * 100 / size).coerceIn(0L, 100L)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                setProgress(percent)
                            }
                        }
                    }
                    out.flush()
                }

                PendingFile(temp, fileName)
            } catch (e: Throwable) {
                // The file is not in the caller's pending list yet: it cleans up after itself.
                withContext(NonCancellable) { temp.delete() }
                throw e
            }
        }

    private suspend fun finalizeFiles(
        directory: DocumentFile,
        files: List<PendingFile>,
    ): Unit =
        withContext(Dispatchers.IO + NonCancellable) {
            val backups = mutableListOf<Pair<DocumentFile, String>>()
            val committed = mutableListOf<PendingFile>()
            try {
                files.forEach { pending ->
                    val existing = directory.findFile(pending.fileName)
                    if (existing != null) {
                        val backupName = ".${UUID.randomUUID()}.rommbak"
                        if (!existing.isFile || !existing.renameTo(backupName)) {
                            throw RomMException("Cannot preserve existing file ${pending.fileName}")
                        }
                        backups.add(existing to pending.fileName)
                    }
                    if (!pending.temp.renameTo(pending.fileName)) {
                        throw RomMException("Cannot finalize file ${pending.fileName}")
                    }
                    pending.finalized = true
                    committed.add(pending)
                }
            } catch (e: Exception) {
                var rollbackFailed = false
                committed.asReversed().forEach { if (!it.temp.delete()) rollbackFailed = true }
                backups.asReversed().forEach { (backup, name) ->
                    if (!backup.renameTo(name)) rollbackFailed = true
                }
                if (rollbackFailed) {
                    Timber.e(e, "RomM: download rollback failed")
                    throw RomMException("Download failed; some files could not be restored. Check for .rommbak files.")
                }
                throw e
            }
            backups.forEach { (backup, _) ->
                if (!backup.delete()) Timber.w("RomM: could not remove download backup %s", backup.uri)
            }
        }

    /**
     * Downloads every file of the rom through the per-file route, selecting each file with its
     * server-side id (file_ids): a single selected file is served raw through the web server,
     * while the unfiltered multi-part response is a zip manifest which requires an nginx module
     * that not every RomM install has. Returns false when the selection is not possible (no file
     * ids in the listing) or the server does not have the route (a 404 before anything is staged).
     */
    private suspend fun downloadFilesIndividually(
        client: RomMClient,
        romId: Int,
        rom: RomMRom,
        directory: DocumentFile,
        pending: MutableList<PendingFile>,
    ): Boolean {
        val files = rom.files.filter { !it.fileName.isNullOrBlank() }
        if (files.isEmpty() || files.any { it.id == null }) return false

        files.forEachIndexed { index, romFile ->
            val fileName = romFile.fileName!!.substringAfterLast('/')
            try {
                val body =
                    client.downloadRomFile(romId, fileName, romFile.id!!).body()
                        ?: throw RomMException("Empty download response")
                body.use {
                    setStatusText(getString(R.string.romm_download_progress))
                    if (pending.any { existing -> existing.fileName.equals(fileName, ignoreCase = true) }) {
                        throw RomMException("Duplicate file in download: $fileName")
                    }
                    pending.add(writeTempFile(directory, fileName, it.byteStream(), it.contentLength()))
                }
            } catch (e: RomMException) {
                if (e.code == 404 && index == 0 && pending.isEmpty()) return false
                throw e
            }
        }
        return true
    }

    /** Legacy rom-level download: the raw file, or a zip for multi-part roms, detected by magic bytes. */
    private suspend fun downloadRomLevelContent(
        client: RomMClient,
        romId: Int,
        rom: RomMRom,
        directory: DocumentFile,
        pending: MutableList<PendingFile>,
    ) {
        val body =
            client.downloadRomContent(romId).body()
                ?: throw RomMException("Empty download response")
        body.use {
            setStatusText(getString(R.string.romm_download_progress))
            val input = BufferedInputStream(it.byteStream(), 64 * 1024)
            input.mark(2)
            val isZip = input.read() == 'P'.code && input.read() == 'K'.code
            input.reset()
            if (isZip) {
                // The server returns multi-part roms as a zip, which is extracted in the
                // platform folder, so the scanner can group the files into a single game.
                ZipInputStream(input).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val entryName = entry.name.substringAfterLast('/')
                        if (!entry.isDirectory && entryName.isNotEmpty()) {
                            if (pending.any { existing -> existing.fileName.equals(entryName, ignoreCase = true) }) {
                                throw RomMException("Duplicate file in download: $entryName")
                            }
                            pending.add(writeTempFile(directory, entryName, zip, entry.size))
                        }
                    }
                }
            } else {
                pending.add(writeTempFile(directory, rom.fsName, input, it.contentLength()))
            }
        }
    }

    private fun findScannedFileUri(
        directory: DocumentFile,
        romFiles: List<String>,
        primaryFileName: String,
    ): String? {
        // Multi-part roms are scanned with the cue/m3u sheet as their primary file.
        val normalizedFiles = romFiles.map { it.substringAfterLast('/') }
        val primary = normalizedFiles.firstOrNull { it.endsWith(".cue", true) || it.endsWith(".m3u", true) }
        val fileName = if (normalizedFiles.size > 1) primary ?: normalizedFiles.first() else primaryFileName
        return directory.findFile(fileName)?.uri?.toString()
    }

    /**
     * The platform folder inside the primary scan directory. Subfolders follow the Omnidroid
     * SystemID naming convention, which the scanner's folder hints accept.
     */
    private suspend fun resolveTargetDirectory(systemId: String): DocumentFile? =
        withContext(Dispatchers.IO) {
            val scanDirectory = retrogradeDatabase.scanDirectoryDao().selectPrimary()
                ?: return@withContext null

            val root =
                DocumentFile.fromTreeUri(this@RomMRomDownloadActivity, Uri.parse(scanDirectory.treeUri))
                    ?: return@withContext null

            if (contentResolver.persistedUriPermissions.none {
                    it.uri.toString() == scanDirectory.treeUri && it.isWritePermission
                }
            ) {
                throw RomMException(getString(R.string.romm_download_folder_read_only))
            }

            val systemFolderName = GameSystem.findById(systemId).id.dbname
            root.findFile(systemFolderName)?.takeIf { it.isDirectory }
                ?: root.createDirectory(systemFolderName)
                ?: return@withContext null
        }

    private suspend fun setStatusText(text: String) =
        withContext(Dispatchers.Main) {
            statusText.text = text
        }

    private suspend fun setProgress(percent: Long) =
        withContext(Dispatchers.Main) {
            progressBar.isIndeterminate = false
            progressBar.progress = percent.toInt()
        }

    private fun buildContentView(): View {
        val padding = (resources.displayMetrics.density * 24).toInt()

        statusText =
            TextView(this).apply {
                text = getString(R.string.romm_download_progress)
                gravity = Gravity.CENTER
                isVisible = false
            }

        progressBar =
            ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
                isVisible = false
                layoutParams =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
            }

        val layout =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(padding, padding, padding, padding)
                addView(progressBar)
                addView(statusText)
            }

        return FrameLayout(this).apply { addView(layout) }
    }

    companion object {
        private const val EXTRA_GAME = "game"
        private const val MIME = "application/octet-stream"
        private const val RESCAN_TIMEOUT_MS = 5 * 60 * 1000L

        fun start(
            activity: Activity,
            game: Game,
        ) {
            activity.startActivity(
                Intent(activity, RomMRomDownloadActivity::class.java).putExtra(EXTRA_GAME, game),
            )
        }
    }
}
