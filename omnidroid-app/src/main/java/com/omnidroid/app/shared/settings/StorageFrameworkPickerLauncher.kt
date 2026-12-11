package com.omnidroid.app.shared.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.omnidroid.R
import com.omnidroid.app.shared.library.LibraryIndexScheduler
import com.omnidroid.app.tv.folderpicker.TVFolderPickerLauncher
import com.omnidroid.app.tv.shared.TVHelper
import com.omnidroid.app.utils.android.displayErrorDialog
import com.omnidroid.lib.android.RetrogradeActivity
import com.omnidroid.lib.preferences.SharedPreferencesHelper
import com.omnidroid.lib.storage.DirectoriesManager
import dagger.hilt.android.AndroidEntryPoint
import timber.log.Timber
import javax.inject.Inject

@AndroidEntryPoint
class StorageFrameworkPickerLauncher : RetrogradeActivity() {
    @Inject
    lateinit var directoriesManager: DirectoriesManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (savedInstanceState == null) {
            val intent =
                Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    this.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    // Write access is needed to save RomM downloads into the library folder.
                    this.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    this.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    this.addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                    this.putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                }
            try {
                startActivityForResult(intent, REQUEST_CODE_PICK_FOLDER)
            } catch (e: Exception) {
                showStorageAccessFrameworkNotSupportedDialog()
            }
        }
    }

    private fun showStorageAccessFrameworkNotSupportedDialog() {
        val message = getString(R.string.dialog_saf_not_found, directoriesManager.getInternalRomsDirectory())
        val actionLabel = getString(R.string.ok)
        displayErrorDialog(message, actionLabel) { finish() }
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        resultData: Intent?,
    ) {
        super.onActivityResult(requestCode, resultCode, resultData)

        if (requestCode == REQUEST_CODE_PICK_FOLDER && resultCode == Activity.RESULT_OK) {
            val sharedPreferences = SharedPreferencesHelper.getLegacySharedPreferences(this)
            val preferenceKey = getString(com.omnidroid.lib.R.string.pref_key_extenral_folder)

            val currentValue: String? = sharedPreferences.getString(preferenceKey, null)
            val newValue = resultData?.data

            if (newValue != null) {
                // The permissions are refreshed even when the folder is unchanged: re-selecting
                // the same folder is the way to heal grants taken by older app versions (e.g.
                // read-only, taken before RomM downloads needed write access).
                updatePersistableUris(newValue)

                if (newValue.toString() != currentValue) {
                    sharedPreferences.edit().apply {
                        this.putString(preferenceKey, newValue.toString())
                        this.apply()
                    }
                }
            }

            startLibraryIndexWork()
        }
        finish()
    }

    private fun updatePersistableUris(uri: Uri) {
        val savePrefs = SharedPreferencesHelper.getSaveStoragePreferences(this)
        val customSavesKey = getString(com.omnidroid.lib.R.string.pref_key_custom_saves_folder)
        val customSavesUriString = savePrefs.getString(customSavesKey, null)

        contentResolver.persistedUriPermissions
            .filter { it.isReadPermission || it.isWritePermission }
            .filter { it.uri != uri && it.uri.toString() != customSavesUriString }
            .forEach {
                runCatching {
                    var releaseFlags = 0
                    if (it.isReadPermission) releaseFlags = releaseFlags or Intent.FLAG_GRANT_READ_URI_PERMISSION
                    if (it.isWritePermission) releaseFlags = releaseFlags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    if (releaseFlags != 0) {
                        contentResolver.releasePersistableUriPermission(it.uri, releaseFlags)
                    }
                }
            }

        // Write is needed to save RomM downloads; providers which cannot offer it (e.g. some OTG
        // roots) keep the stock read-only behavior, and the RomM download fails with its
        // "select the folder again" error.
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (e: SecurityException) {
            Timber.w(e, "Write permission not offered for the roms folder")
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun startLibraryIndexWork() {
        LibraryIndexScheduler.scheduleLibrarySync(applicationContext)
    }

    companion object {
        private const val REQUEST_CODE_PICK_FOLDER = 1

        fun pickFolder(context: Context) {
            if (!TVHelper.isSAFSupported(context)) {
                TVFolderPickerLauncher.pickFolder(context)
                return
            }
            context.startActivity(Intent(context, StorageFrameworkPickerLauncher::class.java))
        }
    }
}
