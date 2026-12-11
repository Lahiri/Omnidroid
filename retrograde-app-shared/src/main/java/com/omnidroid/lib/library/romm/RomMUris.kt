package com.omnidroid.lib.library.romm

import com.omnidroid.lib.savesync.romm.RomMRom

/**
 * Covers served by RomM itself (path_cover_small, path_cover_s on RomM 4) are preferred: they work
 * for manually uploaded images too, and keep the device from contacting external metadata sources
 * directly. The url_cover fallback points at the external source (usually IGDB): the smaller
 * variant is enough for Omnidroid's square grid.
 */
fun RomMRom.smallCoverUrl(serverUrl: String): String? {
    val path = pathCoverSmall?.takeIf { it.isNotBlank() } ?: pathCoverS?.takeIf { it.isNotBlank() }
    if (path != null) {
        return serverUrl.trimEnd('/') + "/" + path.trimStart('/')
    }
    return urlCover?.takeIf { it.isNotBlank() }?.replace("/t_original/", "/t_cover_big/")
}

/** Helpers for the pseudo fileUri scheme which identifies remote RomM games in the games table. */
object RomMUris {
    private const val SCHEME = "romm://"

    fun remoteUri(romId: Int): String = "$SCHEME$romId"

    fun isRemoteUri(fileUri: String): Boolean = fileUri.startsWith(SCHEME)

    fun romId(fileUri: String): Int? =
        if (isRemoteUri(fileUri)) fileUri.removePrefix(SCHEME).toIntOrNull() else null
}
