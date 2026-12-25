// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.signing.DocumentToSign
import eu.gn33.papricot.core.storage.StampPicture
import eu.gn33.papricot.core.ui.screenMargin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Test tag of the preview of a digital signature. */
internal const val SIGNATURE_PREVIEW_TAG: String = "signature_preview"

/**
 * How the signature of [document] will look with [words] and [picture], drawn by the engine as it will be on the page and in
 * the shape of its place there, on paper.
 */
@Composable
internal fun SignaturePreview(document: DocumentToSign, words: SignatureWords, picture: StampPicture?) {
    if (document.width <= 0f || document.height <= 0f) {
        Text(
            stringResource(R.string.sign_document_hidden),
            style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = screenMargin(), vertical = 8.dp),
        )
        return
    }
    val look = words.appearance(picture, LocalResources.current)
    val description = stringResource(R.string.sign_document_preview, look.lines.joinToString())
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = screenMargin(), vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val scale = minOf(maxWidth.value / document.width, HIGHEST.value / document.height, LARGEST_SCALE)
        val zoom = with(LocalDensity.current) { scale.dp.toPx() }
        val image by produceState<ImageBitmap?>(null, document, look, zoom) {
            // While the user types, the image before stays until they pause.
            if (value != null) delay(TYPING_PAUSE_MS)
            document.preview(look, zoom)?.let { value = withContext(Dispatchers.Default) { imageOf(it) } }
        }
        Box(
            Modifier
                .size((document.width * scale).dp, (document.height * scale).dp)
                .paper()
                .testTag(SIGNATURE_PREVIEW_TAG)
                .semantics(mergeDescendants = true) {
                    contentDescription = description
                    role = Role.Image
                },
        ) {
            image?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        }
    }
}

private fun imageOf(pixels: RenderedPixels): ImageBitmap = pixels.use {
    // Tightly packed, as every engine gives them.
    require(it.rowBytes == it.width * Int.SIZE_BYTES) { "Rows of ${it.rowBytes} bytes" }
    createBitmap(it.width, it.height).apply { copyPixelsFromBuffer(it.pixels) }.asImageBitmap()
}

/** How high the preview is at most, and how many times larger than on paper. */
private val HIGHEST = 160.dp
private const val LARGEST_SCALE = 2.5f

private const val TYPING_PAUSE_MS = 150L
