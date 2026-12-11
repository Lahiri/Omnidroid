package com.omnidroid.app.mobile.feature.settings.savesync

import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.zxing.integration.android.IntentIntegrator
import com.omnidroid.R
import com.omnidroid.app.shared.covers.CoverUtils
import com.omnidroid.app.shared.romm.RomMLibrarySyncWatcher
import com.omnidroid.lib.savesync.romm.RomMClient
import com.omnidroid.lib.savesync.romm.RomMConfig
import com.omnidroid.lib.savesync.romm.RomMException
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject

/** Allows the user to configure the connection to a self-hosted RomM instance. */
@AndroidEntryPoint
class ActivateRomMActivity : ComponentActivity() {
    @Inject
    lateinit var romMLibrarySyncWatcher: RomMLibrarySyncWatcher

    @Inject
    lateinit var romMConfig: RomMConfig

    private lateinit var serverUrlInput: EditText
    private lateinit var apiTokenInput: EditText
    private lateinit var pairCodeInput: EditText
    private lateinit var pairModeButton: Button
    private lateinit var scanButton: Button
    private lateinit var connectButton: Button
    private lateinit var disconnectButton: Button
    private lateinit var statusText: TextView

    private var isPairingMode = false

    private val qrScanner =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val contents = IntentIntegrator.parseActivityResult(result.resultCode, result.data)?.contents
            if (!contents.isNullOrBlank()) {
                handleScanResult(contents)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())

        if (romMConfig.isConfigured()) {
            displayDisconnectScreen()
        } else {
            displayConnectScreen()
        }
    }

    private fun displayConnectScreen() {
        serverUrlInput.setText(romMConfig.getServerUrl())
        apiTokenInput.setText(romMConfig.getApiToken())

        statusText.text = getString(R.string.romm_configure_help)
        disconnectButton.visibility = View.GONE
        pairModeButton.visibility = View.VISIBLE
        connectButton.visibility = View.VISIBLE
        connectButton.setOnClickListener { handleConnect() }
        setPairingMode(false)
    }

    private fun displayDisconnectScreen() {
        serverUrlInput.visibility = View.GONE
        apiTokenInput.visibility = View.GONE
        pairCodeInput.visibility = View.GONE
        pairModeButton.visibility = View.GONE
        scanButton.visibility = View.GONE
        connectButton.visibility = View.GONE

        statusText.text = getString(R.string.romm_connected_summary, romMConfig.getServerUrl())
        disconnectButton.visibility = View.VISIBLE
        disconnectButton.setOnClickListener { handleDisconnect() }
    }

    private fun setPairingMode(enabled: Boolean) {
        isPairingMode = enabled
        apiTokenInput.visibility = if (enabled) View.GONE else View.VISIBLE
        pairCodeInput.visibility = if (enabled) View.VISIBLE else View.GONE
        val canScan = enabled && packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        scanButton.visibility = if (canScan) View.VISIBLE else View.GONE
        connectButton.text = getString(if (enabled) R.string.romm_pair else R.string.romm_connect)
        pairModeButton.text =
            getString(if (enabled) R.string.romm_pair_with_token else R.string.romm_pair_with_code)
        if (enabled) {
            statusText.text = getString(R.string.romm_pair_help)
        } else {
            statusText.text = getString(R.string.romm_configure_help)
        }
    }

    private fun handleConnect() {
        if (isPairingMode) {
            handlePairConnect()
        } else {
            handleTokenConnect()
        }
    }

    private fun handleTokenConnect() {
        val serverUrl = serverUrlInput.text.toString()
        val apiToken = apiTokenInput.text.toString()

        if (serverUrl.isBlank() || apiToken.isBlank()) {
            Toast.makeText(this, R.string.romm_missing_config, Toast.LENGTH_SHORT).show()
            return
        }

        connectButton.isEnabled = false
        statusText.text = getString(R.string.romm_connecting)

        lifecycleScope.launch {
            val error = performConnectionTest(serverUrl, apiToken)
            handleConnectionResult(error) { romMConfig.saveConfig(serverUrl, apiToken) }
        }
    }

    private fun handlePairConnect() {
        val serverUrl = serverUrlInput.text.toString()
        val pairCode = pairCodeInput.text.toString()

        if (serverUrl.isBlank() || pairCode.isBlank()) {
            Toast.makeText(this, R.string.romm_missing_config, Toast.LENGTH_SHORT).show()
            return
        }

        connectButton.isEnabled = false
        statusText.text = getString(R.string.romm_connecting)

        lifecycleScope.launch {
            val error: String? =
                withContext(Dispatchers.IO) {
                    try {
                        val apiToken =
                            RomMClient(
                                RomMConfig.normalizeServerUrl(serverUrl),
                                "",
                            ).exchangePairCode(pairCode)
                        performConnectionTest(serverUrl, apiToken)?.let { return@withContext it }
                        romMConfig.saveConfig(serverUrl, apiToken)
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        friendlyError(e)
                    }
                }
            handleConnectionResult(error)
        }
    }

    private suspend fun performConnectionTest(
        serverUrl: String,
        apiToken: String,
    ): String? {
        return withContext(Dispatchers.IO) {
            try {
                RomMClient(RomMConfig.normalizeServerUrl(serverUrl), apiToken).testConnection()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                friendlyError(e)
            }
        }
    }

    private fun friendlyError(e: Exception): String {
        return if (e is RomMException && e.code == 404) {
            getString(R.string.romm_pair_invalid_code)
        } else {
            e.message ?: e.javaClass.simpleName
        }
    }

    private fun handleConnectionResult(
        error: String?,
        onSuccess: (() -> Unit)? = null,
    ) {
        if (error == null) {
            onSuccess?.invoke()
            CoverUtils.setAllowedRomMServer(romMConfig.getServerUrl().ifBlank { null })
            Toast.makeText(this, R.string.romm_connection_success, Toast.LENGTH_SHORT).show()
            finish()
        } else {
            statusText.text = getString(R.string.romm_connection_failed, error)
            connectButton.isEnabled = true
        }
    }

    /** Handles the content of a scanned QR code, which can be a pair URL or a bare pairing code. */
    private fun handleScanResult(contents: String) {
        // The RomM web UI encodes the pairing code in a <server-url>/pair?code=XXXX-XXXX URL.
        val pairUrlIndex = contents.lowercase(Locale.ROOT).indexOf("/pair?")
        if (pairUrlIndex > 0) {
            val serverUrl = contents.substring(0, pairUrlIndex)
            val pairCode = Uri.parse(contents).getQueryParameter("code")
            if (pairCode.isNullOrBlank()) {
                displayInvalidScanMessage()
                return
            }
            serverUrlInput.setText(serverUrl)
            pairCodeInput.setText(pairCode)
            handleConnect()
        } else if (isBarePairCode(contents)) {
            pairCodeInput.setText(contents)
        } else {
            displayInvalidScanMessage()
        }
    }

    private fun isBarePairCode(contents: String): Boolean {
        return PAIR_CODE_REGEX.matches(contents.replace("-", "").trim().uppercase(Locale.ROOT))
    }

    private fun displayInvalidScanMessage() {
        Toast.makeText(this, R.string.romm_scan_invalid, Toast.LENGTH_SHORT).show()
    }

    private fun startQrScan() {
        val intent =
            IntentIntegrator(this)
                .apply {
                    setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                    setBeepEnabled(false)
                    setPrompt("")
                }
                .createScanIntent()
        qrScanner.launch(intent)
    }

    private fun handleDisconnect() {
        romMConfig.clearConfig()
        CoverUtils.setAllowedRomMServer(null)
        romMLibrarySyncWatcher.removeRemoteGames()
        Toast.makeText(this, R.string.romm_disconnected, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun buildLayout(): View {
        val density = resources.displayMetrics.density
        val padding = (24 * density).toInt()

        serverUrlInput =
            EditText(this).apply {
                hint = getString(R.string.romm_server_url_hint)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                setSingleLine(true)
            }

        apiTokenInput =
            EditText(this).apply {
                hint = getString(R.string.romm_api_token_hint)
                inputType =
                    InputType.TYPE_CLASS_TEXT or
                        InputType.TYPE_TEXT_VARIATION_PASSWORD
                setSingleLine(true)
            }

        pairCodeInput =
            EditText(this).apply {
                hint = getString(R.string.romm_pair_code_hint)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                setSingleLine(true)
                visibility = View.GONE
            }

        pairModeButton =
            Button(this).apply {
                setOnClickListener { setPairingMode(!isPairingMode) }
            }

        scanButton =
            Button(this).apply {
                text = getString(R.string.romm_scan)
                setOnClickListener { startQrScan() }
                visibility = View.GONE
            }

        connectButton =
            Button(this).apply {
                text = getString(R.string.romm_connect)
            }

        disconnectButton =
            Button(this).apply {
                text = getString(R.string.romm_disconnect)
            }

        statusText =
            TextView(this).apply {
                setPadding(0, padding / 2, 0, 0)
            }

        val title =
            TextView(this).apply {
                text = getString(R.string.romm_configure_title)
                textSize = 20f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 0, 0, padding / 2)
            }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padding * 2, padding, padding * 2, padding)
            addView(title)
            addView(serverUrlInput)
            addView(apiTokenInput)
            addView(pairCodeInput)
            addView(connectButton)
            addView(pairModeButton)
            addView(scanButton)
            addView(disconnectButton)
            addView(statusText)
        }
    }

    companion object {
        private val PAIR_CODE_REGEX = Regex("[A-Z0-9]{8}")
    }
}
