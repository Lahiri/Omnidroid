package com.omnidroid.lib.savesync.romm

import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

/**
 * The subset of the RomM "classic" HTTP API which is needed for saves and states sync, the
 * library listing and the rom downloads.
 *
 * All the endpoints return raw ResponseBody: responses are decoded separately with
 * kotlinx.serialization so that we don't need to register any json converter factory.
 */
interface RomMApi {
    @GET("api/users/me")
    suspend fun getCurrentUser(): Response<ResponseBody>

    /** Exchanges a single-use pairing code created from the RomM web UI for a Client API Token. */
    @POST("api/client-tokens/exchange")
    suspend fun exchangePairCode(
        @Body payload: RequestBody,
    ): Response<ResponseBody>

    @GET("api/roms")
    suspend fun getRoms(
        @Query("limit") limit: Int,
        @Query("offset") offset: Int,
        @Query("with_extra") withExtra: Boolean,
    ): Response<ResponseBody>

    /** Returns the full metadata of a rom, including the files of multi-part roms. */
    @GET("api/roms/{id}")
    suspend fun getRom(
        @Path("id") id: Int,
    ): Response<ResponseBody>

    /** Returns the rom content, as a zip for multi-part roms. Streamed: roms can be very large. */
    @Streaming
    @GET("api/roms/{id}/content")
    suspend fun downloadRomContent(
        @Path("id") id: Int,
    ): Response<ResponseBody>

    /** RomM 5 route, which requires the rom file name in the path. Streamed: roms can be very large. */
    @Streaming
    @GET("api/roms/{id}/content/{fileName}")
    suspend fun downloadRomContentByName(
        @Path("id") id: Int,
        @Path("fileName") fileName: String,
        // Comma-separated server-side file ids: selecting a single file makes the server serve
        // it raw (an X-Accel redirect); without it a multi-part rom is served as a zip manifest.
        @Query("file_ids") fileIds: String? = null,
    ): Response<ResponseBody>

    @GET("api/saves")
    suspend fun getSaves(
        @Query("rom_id") romId: Int? = null,
    ): Response<ResponseBody>

    @GET("api/states")
    suspend fun getStates(
        @Query("rom_id") romId: Int? = null,
    ): Response<ResponseBody>

    @Multipart
    @POST("api/saves")
    suspend fun createSave(
        @Part file: MultipartBody.Part,
        @Query("rom_id") romId: Int,
        @Query("overwrite") overwrite: Boolean,
    ): Response<ResponseBody>

    @Multipart
    @POST("api/states")
    suspend fun createState(
        @Part file: MultipartBody.Part,
        @Query("emulator") emulator: String,
        @Query("rom_id") romId: Int,
        @Query("overwrite") overwrite: Boolean,
    ): Response<ResponseBody>

    /** Replaces the content of an existing save; rom and emulator are kept from the original upload. */
    @Multipart
    @PUT("api/saves/{id}")
    suspend fun updateSave(
        @Path("id") id: Int,
        @Part file: MultipartBody.Part,
    ): Response<ResponseBody>

    /** Replaces the content of an existing state; rom and emulator are kept from the original upload. */
    @Multipart
    @PUT("api/states/{id}")
    suspend fun updateState(
        @Path("id") id: Int,
        @Part file: MultipartBody.Part,
    ): Response<ResponseBody>

    /** Downloads the content of a save. Streamed: states can be very large. */
    @Streaming
    @GET("api/saves/{id}/content")
    suspend fun downloadSave(
        @Path("id") id: Int,
    ): Response<ResponseBody>

    /** Downloads the content of a state. Streamed: states can be very large. */
    @Streaming
    @GET("api/states/{id}/content")
    suspend fun downloadState(
        @Path("id") id: Int,
    ): Response<ResponseBody>
}
