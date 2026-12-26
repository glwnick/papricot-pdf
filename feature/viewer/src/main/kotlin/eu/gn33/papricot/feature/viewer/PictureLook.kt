// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.PictureEncoder
import eu.gn33.papricot.core.storage.PictureFormat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** What pictures of pages are like: their [format], and how many pixels an inch of the page has. */
internal data class PictureLook(val format: PictureFormat, val dpi: Int) {
    /** Pixels per point for a page of [size], as [dpi] says, or fewer if the picture had more across or down than it can. */
    fun zoom(size: PageSize): Float = minOf(dpi / POINTS_PER_INCH, (PictureFormat.MAX_SIDE - 1) / maxOf(size.width, size.height))

    companion object {
        const val POINTS_PER_INCH = 72f
    }
}

/**
 * Draws [page] as the reader sees it, with its annotations, into the picture [file] (docs/adr/0072-pdf-to-pictures.md), a strip
 * at a time, so a page of any size takes the same memory. Not on the main thread. Throws as [DocumentSession.render] does, and
 * [java.io.IOException] if the file cannot be written.
 */
internal suspend fun DocumentSession.draw(page: PageIndex, look: PictureLook, file: File) {
    val size = pageSize(page)
    val zoom = look.zoom(size)
    val width = size.pixelWidth(zoom)
    val height = size.pixelHeight(zoom)
    val rows = maxOf(1, STRIP_PIXELS / width)
    file.outputStream().buffered().use { out ->
        look.format.encoder(out, width, height, zoom * PictureLook.POINTS_PER_INCH).use { picture ->
            val strips = (0 until height step rows).map { top -> PixelRegion(0, top, width, minOf(rows, height - top)) }
            strips.forEach { add(RenderRequest(page, zoom, it), picture) }
            picture.finish()
        }
    }
}

private suspend fun DocumentSession.add(strip: RenderRequest, picture: PictureEncoder) {
    currentCoroutineContext().ensureActive()
    render(strip).use { picture.add(it.pixels, it.rowBytes, it.height) }
}

/** 16 MB of pixels at a time. */
private const val STRIP_PIXELS = 4_000_000
