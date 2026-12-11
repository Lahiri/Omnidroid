package com.omnidroid.lib.savesync.romm

import android.util.AtomicFile
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import timber.log.Timber
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Thin wrapper around the RomM HTTP API, decoding json payloads with kotlinx.serialization. */
class RomMClient(serverUrl: String, apiToken: String) {
    private val json = Json { ignoreUnknownKeys = true }

    private val okHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(apiToken))
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()

    private val api =
        Retrofit.Builder()
            .baseUrl(serverUrl)
            .client(okHttpClient)
            .build()
            .create(RomMApi::class.java)

    /** Returns null if the connection succeeds, or a human readable error message. */
    suspend fun testConnection(): String? =
        try {
            val response = api.getCurrentUser()
            try {
                when {
                    response.isSuccessful -> null
                    response.code() == 401 || response.code() == 403 -> "The server rejected the API token."
                    else -> "The server responded with error code ${response.code()}."
                }
            } finally {
                response.body()?.close()
                response.errorBody()?.close()
            }
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }

    /** Exchanges a single-use pairing code created from the RomM web UI for a Client API Token. */
    suspend fun exchangePairCode(pairCode: String): String {
        // The server ignores dashes and letter case.
        val normalizedCode = pairCode.replace("-", "").trim().uppercase(Locale.ROOT)
        val payload =
            JsonObject(mapOf("code" to JsonPrimitive(normalizedCode)))
                .toString()
                .toRequestBody("application/json".toMediaType())
        val response = execute { api.exchangePairCode(payload) }
        val body = response.body()?.string().orEmpty()
        val rawToken =
            runCatching { json.decodeFromString(RomMPairExchangeResponse.serializer(), body).rawToken }
                .getOrElse { throw RomMException("Failed to decode pairing response: ${it.message}") }
        if (!rawToken.startsWith("rmm_")) {
            throw RomMException("The server returned a token in an unexpected format")
        }
        return rawToken
    }

    /**
     * Fetches all the ROMs of the current user, handling paginated responses. With [withExtra] the
     * server also returns display name, cover and the files of multi-part roms.
     */
    suspend fun getAllRoms(withExtra: Boolean = false): List<RomMRom> {
        val roms = mutableListOf<RomMRom>()
        var offset = 0
        while (true) {
            val response = execute { api.getRoms(PAGE_SIZE, offset, withExtra) }
            val page = decode(response, RomMRomsPage.serializer(), "roms")
            roms.addAll(page.items)
            offset += page.items.size
            if (page.items.isEmpty() || offset >= page.total) break
        }
        return roms
    }

    /** Returns the full metadata of a single rom. */
    suspend fun getRom(romId: Int): RomMRom = decode(execute { api.getRom(romId) }, RomMRom.serializer(), "rom")

    /**
     * Downloads a single file of a rom through the per-file route (RomM 5; what the web UI's
     * per-file download uses). No legacy fallback: a missing route must surface as a 404.
     */
    suspend fun downloadRomFile(
        romId: Int,
        fileName: String,
        fileId: Int,
    ): Response<ResponseBody> = execute { api.downloadRomContentByName(romId, fileName, fileId.toString()) }

    /**
     * Downloads the rom content through the legacy rom-level route: the raw file for
     * single-file roms, a zip for multi-part ones. Only used for servers without the per-file
     * route: the rom-level zip is served broken by some RomM builds.
     */
    suspend fun downloadRomContent(romId: Int): Response<ResponseBody> =
        execute { api.downloadRomContent(romId) }

    suspend fun getAllSaves(): List<RomMAsset> =
        decode(execute { api.getSaves() }, listSerializer(RomMAsset.serializer()), "saves")

    suspend fun getAllStates(): List<RomMAsset> =
        decode(execute { api.getStates() }, listSerializer(RomMAsset.serializer()), "states")

    /** The saves of a single rom, for the fast per-game sync of a game session. */
    suspend fun getSavesForRom(romId: Int): List<RomMAsset> =
        decode(execute { api.getSaves(romId) }, listSerializer(RomMAsset.serializer()), "saves")

    /** The states of a single rom, for the fast per-game sync of a game session. */
    suspend fun getStatesForRom(romId: Int): List<RomMAsset> =
        decode(execute { api.getStates(romId) }, listSerializer(RomMAsset.serializer()), "states")

    /** Creates a new save, or updates existingAssetId. Returns the uploaded asset if the response can be decoded. */
    suspend fun uploadSave(
        localFile: File,
        remoteFileName: String,
        romId: Int,
        existingAssetId: Int?,
    ): RomMAsset? {
        val filePart = createFilePart(localFile, remoteFileName, SAVE_FILE_FIELD)
        val response =
            execute {
                if (existingAssetId != null) {
                    api.updateSave(existingAssetId, filePart)
                } else {
                    api.createSave(filePart, romId, true)
                }
            }
        return decodeUploadedAsset(response)
    }

    /** Creates a new state, or updates existingAssetId. Returns the uploaded asset if the response can be decoded. */
    suspend fun uploadState(
        localFile: File,
        remoteFileName: String,
        romId: Int,
        emulator: String,
        existingAssetId: Int?,
    ): RomMAsset? {
        val filePart = createFilePart(localFile, remoteFileName, STATE_FILE_FIELD)
        val response =
            execute {
                if (existingAssetId != null) {
                    api.updateState(existingAssetId, filePart)
                } else {
                    api.createState(filePart, emulator, romId, true)
                }
            }
        return decodeUploadedAsset(response)
    }

    /** Downloads the content of a save or state into localFile without buffering it in memory. */
    suspend fun downloadAsset(
        asset: RomMAsset,
        isState: Boolean,
        localFile: File,
    ) {
        val response = execute { if (isState) api.downloadState(asset.id) else api.downloadSave(asset.id) }
        localFile.parentFile?.mkdirs()
        val body = response.body() ?: throw RomMException("Empty response body while downloading ${asset.fileName}")
        body.byteStream().use { inputStream ->
            val atomicFile = AtomicFile(localFile)
            val outputStream = atomicFile.startWrite()
            try {
                inputStream.copyTo(outputStream, bufferSize = 64 * 1024)
                atomicFile.finishWrite(outputStream)
            } catch (e: Throwable) {
                atomicFile.failWrite(outputStream)
                throw e
            }
        }
    }

    private suspend fun execute(request: suspend () -> Response<ResponseBody>): Response<ResponseBody> {
        val response = request()
        if (!response.isSuccessful) {
            val errorBody = runCatching { response.errorBody()?.string()?.take(500) }.getOrNull().orEmpty()
            throw RomMException("RomM request failed with code ${response.code()}: $errorBody", response.code())
        }
        return response
    }

    private fun createFilePart(
        localFile: File,
        remoteFileName: String,
        fieldName: String,
    ): MultipartBody.Part {
        val requestBody: RequestBody = localFile.asRequestBody("application/octet-stream".toMediaType())
        return MultipartBody.Part.createFormData(fieldName, remoteFileName, requestBody)
    }

    /**
     * Some RomM versions return a list when multiple parts are uploaded; we always upload a single file.
     * The upload already succeeded at this point, so a decoding failure is not an error: the next sync
     * will simply realign the local timestamp.
     */
    private fun decodeUploadedAsset(response: Response<ResponseBody>): RomMAsset? {
        val body = response.body()?.string().orEmpty()
        return runCatching { json.decodeFromString(RomMAsset.serializer(), body) }
            .recoverCatching { json.decodeFromString(listSerializer(RomMAsset.serializer()), body).single() }
            .onFailure { Timber.w(it, "RomM: unable to decode upload response") }
            .getOrNull()
    }

    private fun <T> decode(
        response: Response<ResponseBody>,
        serializer: KSerializer<T>,
        context: String,
    ): T {
        val body = response.body()?.string()
        return try {
            json.decodeFromString(serializer, body ?: "")
        } catch (e: Exception) {
            throw RomMException("Failed to decode $context response: ${e.message}")
        }
    }

    private fun <T> listSerializer(serializer: KSerializer<T>) = ListSerializer(serializer)

    companion object {
        private const val PAGE_SIZE = 500
        private const val SAVE_FILE_FIELD = "saveFile"
        private const val STATE_FILE_FIELD = "stateFile"
    }

    private class AuthInterceptor(private val apiToken: String) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
            val request =
                chain.request().newBuilder().apply {
                    // The token is empty while pairing, which does not require authentication.
                    if (apiToken.isNotEmpty()) header("Authorization", "Bearer $apiToken")
                }.build()
            Timber.i("RomM request: %s", request.url)
            return chain.proceed(request)
        }
    }
}

class RomMException(message: String, val code: Int? = null) : Exception(message)
