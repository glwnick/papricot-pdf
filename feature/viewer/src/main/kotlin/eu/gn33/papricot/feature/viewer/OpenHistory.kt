// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.storage.DocumentHistory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/** Turns a rendered page into the bytes of a thumbnail file. JVM tests use a fake: encoding needs Android. */
fun interface ThumbnailEncoder {
    fun encode(pixels: RenderedPixels): ByteArray

    companion object {
        /** JPEG (docs/adr/0017-recents.md): pages are opaque, and Android's lossy WebP constant needs Android 11. */
        val Jpeg = ThumbnailEncoder { pixels ->
            val bitmap = createBitmap(pixels.width, pixels.height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.copyPixelsFromBuffer(BitmapPageImageFactory.readable(pixels.pixels))
                ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }

        /** Small images need a higher quality than photos to keep text edges clean. */
        private const val JPEG_QUALITY = 85
    }
}

/**
 * Tells the [history] about a document the viewer opened (docs/adr/0017-recents.md): the open, then a thumbnail of
 * page 1 rendered through the same session, only if the history keeps the document (not with history off or incognito).
 * Storing runs on [io], encoding on [images]. A page too damaged to render, or an engine that stopped, leaves the
 * document without a thumbnail; the viewer reports such problems itself.
 */
internal class OpenHistory(
    private val history: DocumentHistory,
    private val encoder: ThumbnailEncoder,
    private val io: CoroutineDispatcher,
    private val images: CoroutineDispatcher,
) {
    /**
     * Records [uri], named [name]; with [thumbnail] false (a document that needed a password), nothing of its content, and what was
     * kept of that before goes.
     */
    suspend fun record(uri: String, name: String, session: DocumentSession, thumbnail: Boolean) {
        val kept = withContext(io) { history.record(uri, name) }
        if (!thumbnail) withContext(io) { history.storeThumbnail(uri, null) }
        if (!kept || !thumbnail || session.pageCount == 0) return
        val encoded = try {
            firstPage(session)
        } catch (expected: DocumentDamagedException) {
            null
        } catch (expected: EngineDiedException) {
            null
        } catch (e: IllegalStateException) {
            // The document was closed under a render that was already on its way; anything else is a bug.
            if (currentCoroutineContext().isActive) throw e
            null
        }
        if (encoded != null) withContext(io) { history.storeThumbnail(uri, encoded) }
    }

    /** Records [document], just opened from [uri], and then has its place and edits kept, now that the history knows it. */
    suspend fun recordOpen(uri: String, document: ShownDocument, ready: OpenOutcome.Ready, places: PlaceMemory, thumbnail: Boolean) {
        document.changes.learnFile()
        record(uri, ready.name, ready.session, thumbnail)
        // A place kept before may have been lost on the history; edits can be kept only now (docs/adr/0037-unsaved-edits.md).
        places.has(ready.place)
        document.changes.keeper.offer(edited = document.changes.everEdited)
    }

    /** Whether [uri], once recorded, will not open from the recent documents later ([DocumentHistory.isLent]). */
    suspend fun isLent(uri: String): Boolean = withContext(io) { history.isLent(uri) }

    private suspend fun firstPage(session: DocumentSession): ByteArray {
        val page = PageIndex(0)
        val size = session.pageSize(page)
        val zoom = min(history.thumbnailSize / max(size.width, size.height), RenderRequest.MAX_ZOOM)
        val pixels = session.render(RenderRequest.wholePage(page, size, zoom))
        return try {
            withContext(images) { encoder.encode(pixels) }
        } finally {
            pixels.close()
        }
    }
}
