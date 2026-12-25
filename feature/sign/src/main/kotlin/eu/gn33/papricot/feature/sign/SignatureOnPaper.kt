// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.storage.StampPicture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * White paper with a hairline around it, in both themes, as pages are (docs/design.md section 3.3); [chosen] paper has a frame
 * in `primary` instead.
 */
@Composable
internal fun Modifier.paper(chosen: Boolean = false): Modifier = this
    .clip(PAPER_SHAPE)
    .background(Color.White)
    .border(
        if (chosen) 3.dp else 1.dp,
        if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        PAPER_SHAPE,
    )

private val PAPER_SHAPE = RoundedCornerShape(12.dp)

/**
 * A signature's [picture] on paper, [description] for TalkBack; the paper shows until it is decoded. [onPaper] is what the
 * paper itself does, within its round corners.
 */
@Composable
internal fun SignatureOnPaper(picture: StampPicture, description: String?, modifier: Modifier = Modifier, onPaper: Modifier = Modifier) {
    val image by produceState<ImageBitmap?>(null, picture) { value = withContext(Dispatchers.Default) { small(picture) } }
    Box(modifier.paper().then(onPaper)) {
        image?.let {
            Image(
                it,
                contentDescription = description,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                contentScale = ContentScale.Fit,
            )
        }
    }
}

private fun small(picture: StampPicture): ImageBitmap? {
    val options = BitmapFactory.Options().apply {
        inSampleSize = Integer.highestOneBit((maxOf(picture.width, picture.height) / SHOWN_PIXELS).coerceAtLeast(1))
    }
    return BitmapFactory.decodeByteArray(picture.bytes, 0, picture.bytes.size, options)?.asImageBitmap()
}

private const val SHOWN_PIXELS = 700
