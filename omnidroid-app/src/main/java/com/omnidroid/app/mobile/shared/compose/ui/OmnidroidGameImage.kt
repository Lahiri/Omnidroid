package com.omnidroid.app.mobile.shared.compose.ui

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.size.Size
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import com.omnidroid.app.shared.covers.CoverUtils
import com.omnidroid.lib.library.db.entity.Game
import com.omnidroid.lib.library.romm.RomMUris

@Composable
fun OmnidroidGameImage(
    modifier: Modifier = Modifier,
    game: Game,
    aspectRatio: Float? = LibraryGameCardAspectRatio,
    contentScale: ContentScale = ContentScale.Crop,
    decodeWidth: Dp = 160.dp,
    // Null when the title is already shown next to the cover, so TalkBack doesn't read it twice.
    contentDescription: String? = game.displayName,
    onAspectRatio: ((Float) -> Unit)? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val decodePx = density.run { decodeWidth.roundToPx() }
    val fallbackDrawable =
        remember(game) {
            CoverUtils.getFallbackDrawable(game)
        }

    val fallbackPainter = rememberDrawablePainter(drawable = fallbackDrawable)

    // Remote RomM games are desaturated (fallback included), to distinguish them from the
    // locally available ones.
    val desaturationFilter =
        remember(game.id) {
            if (RomMUris.isRemoteUri(game.fileUri)) {
                ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
            } else {
                null
            }
        }
    val request =
        remember(game.id, game.coverFrontUrl, game.customCoverPath, decodePx) {
            CoverUtils.coverRequest(
                context,
                game,
                size = Size(decodePx, (decodePx / (aspectRatio ?: LibraryGameCardAspectRatio)).toInt()),
            )
        }

    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        modifier =
            modifier
                .then(
                    if (aspectRatio != null) {
                        Modifier.aspectRatio(aspectRatio)
                    } else {
                        Modifier
                    },
                ),
        fallback = fallbackPainter,
        error = fallbackPainter,
        contentScale = contentScale,
        colorFilter = desaturationFilter,
        onSuccess = { state ->
            val size = state.painter.intrinsicSize
            if (size.width > 0f && size.height > 0f) {
                onAspectRatio?.invoke(size.width / size.height)
            }
        },
        onError = {
            val size = fallbackPainter.intrinsicSize
            if (size.width > 0f && size.height > 0f) {
                onAspectRatio?.invoke(size.width / size.height)
            } else {
                onAspectRatio?.invoke(1f)
            }
        },
    )
}
