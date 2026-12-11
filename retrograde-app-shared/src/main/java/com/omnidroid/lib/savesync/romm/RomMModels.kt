package com.omnidroid.lib.savesync.romm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class RomMRom(
    val id: Int,
    @SerialName("platform_id") val platformId: Int,
    @SerialName("platform_slug") val platformSlug: String? = null,
    @SerialName("platform_fs_slug") val platformFsSlug: String? = null,
    @SerialName("fs_name") val fsName: String,
    @SerialName("fs_name_no_ext") val fsNameNoExt: String,
    val name: String? = null,
    @SerialName("url_cover") val urlCover: String? = null,
    // Covers served by RomM itself, which also cover manually uploaded images. The two names
    // cover RomM 5 and RomM 4.
    @SerialName("path_cover_small") val pathCoverSmall: String? = null,
    @SerialName("path_cover_s") val pathCoverS: String? = null,
    @SerialName("crc_hash") val crcHash: String? = null,
    @SerialName("md5_hash") val md5Hash: String? = null,
    @SerialName("sha1_hash") val sha1Hash: String? = null,
    // The individual files of multi-part ROMs (cue/bin, m3u), with their own hashes. Absent in the
    // simplified roms listing of some RomM versions, in which case per-file matching is skipped.
    val files: List<RomMRomFile> = emptyList(),
)

@Serializable
data class RomMRomFile(
    // The server-side file id, used to select single files for download (file_ids query param).
    val id: Int? = null,
    @SerialName("file_name") val fileName: String? = null,
    @SerialName("crc_hash") val crcHash: String? = null,
    @SerialName("md5_hash") val md5Hash: String? = null,
    @SerialName("sha1_hash") val sha1Hash: String? = null,
)

@Serializable
data class RomMRomsPage(
    val items: List<RomMRom> = emptyList(),
    val total: Int = 0,
    val limit: Int = 0,
    val offset: Int = 0,
)

/** The response of the pairing code exchange, which returns the full Client API Token. */
@Serializable
data class RomMPairExchangeResponse(
    @SerialName("raw_token") val rawToken: String,
)

/** A save or a state asset. Both schemas share the same subset of fields. */
@Serializable
data class RomMAsset(
    val id: Int,
    @SerialName("rom_id") val romId: Int,
    @SerialName("file_name") val fileName: String,
    @SerialName("file_size_bytes") val fileSizeBytes: Long? = null,
    val emulator: String? = null,
    @SerialName("content_hash") val contentHash: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)
