package com.omnidroid.lib.library.romm

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.omnidroid.lib.library.db.entity.RomMRomEntity
import java.util.Locale

internal fun fileNameWithoutExtension(fileName: String) = fileName.substringBeforeLast('.')

internal fun localDocumentName(
    context: Context,
    uri: Uri,
): String? =
    when (uri.scheme) {
        "file" -> uri.lastPathSegment
        "content" -> DocumentFile.fromSingleUri(context, uri)?.name
        else -> null
    }

internal fun localFileNames(
    scannedName: String,
    sourceName: String?,
): Set<String> =
    listOfNotNull(scannedName, sourceName).flatMap { name ->
        val normalized = name.lowercase(Locale.ROOT)
        listOf(normalized, fileNameWithoutExtension(normalized))
    }.toSet()

/** A mirror match is only accepted when all the candidates belong to the same system. */
internal fun List<RomMRomEntity>.singleSystemMatch(): RomMRomEntity? {
    val first = firstOrNull() ?: return null
    return first.takeIf { all { match -> match.systemId == first.systemId } }
}
