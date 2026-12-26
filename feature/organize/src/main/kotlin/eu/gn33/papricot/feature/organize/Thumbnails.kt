// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.storage.PictureWriter
import eu.gn33.papricot.core.ui.BitmapIcon
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import eu.gn33.papricot.core.ui.R as UiR

/** Small versions of the pictures on the list, read with [pictures], a few at a time, as each takes the memory of a large one. */
internal class Thumbnails(private val pictures: PictureWriter, work: CoroutineDispatcher) {
    private val work = work.limitedParallelism(AT_ONCE)

    /** The picture at [uri], at most [side] pixels across and down; null if it cannot be read. */
    suspend fun of(uri: Uri, side: Int): ImageBitmap? = withContext(work) { pictures.thumbnail(uri, side)?.asImageBitmap() }

    private companion object {
        const val AT_ONCE = 2
    }
}

/** What a row begins with: the picture itself, or a sign for its kind until that is read, and for a PDF. */
@Composable
internal fun FileSign(isPicture: Boolean, uri: Uri, thumbnails: Thumbnails, modifier: Modifier = Modifier) {
    val pixels = with(LocalDensity.current) { SIDE.roundToPx() }
    val image by produceState<ImageBitmap?>(null, isPicture, uri, pixels) { value = if (isPicture) thumbnails.of(uri, pixels) else null }
    Box(modifier.size(SIDE), contentAlignment = Alignment.Center) {
        val shown = image
        if (shown == null) {
            BitmapIcon(
                if (isPicture) UiR.drawable.ic_image_24 else UiR.drawable.ic_picture_as_pdf_24,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            // The name beside it says the same to those who do not see it.
            Image(
                shown,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().clip(MaterialTheme.shapes.extraSmall),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

private val SIDE = 40.dp
