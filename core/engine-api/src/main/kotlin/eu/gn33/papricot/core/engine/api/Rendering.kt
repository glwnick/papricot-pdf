// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import java.nio.ByteBuffer

/**
 * A rectangle of pixels on a page rendered at some zoom; (0, 0) is the page's top-left pixel.
 * The page covers `PageSize.pixelWidth(zoom)` by `PageSize.pixelHeight(zoom)` pixels.
 */
data class PixelRegion(val left: Int, val top: Int, val width: Int, val height: Int) {
    init {
        require(left >= 0 && top >= 0) { "Region must start inside the page: $this" }
        require(width > 0 && height > 0) { "Region must not be empty: $this" }
    }

    val right: Int get() = left + width
    val bottom: Int get() = top + height
    val pixelCount: Long get() = width.toLong() * height
}

/**
 * Render [region] of [page] at [zoom] pixels per point (1 is 72 dpi).
 * The region must lie inside the rendered page; engines reject it otherwise.
 */
data class RenderRequest(val page: PageIndex, val zoom: Float, val region: PixelRegion) {
    init {
        require(zoom.isFinite() && zoom > 0f && zoom <= MAX_ZOOM) { "Zoom must be in (0, $MAX_ZOOM]: $zoom" }
        require(region.pixelCount <= MAX_PIXELS) { "Region is larger than $MAX_PIXELS pixels: $region" }
    }

    /** True if [region] lies inside a page of [size] rendered at [zoom]. */
    fun fitsInside(size: PageSize): Boolean = region.right <= size.pixelWidth(zoom) && region.bottom <= size.pixelHeight(zoom)

    companion object {
        /** 6400%, the highest zoom the viewer offers. */
        const val MAX_ZOOM: Float = 64f

        /** 16.7 megapixels (64 MiB of pixels); larger areas are rendered as several tiles. */
        const val MAX_PIXELS: Long = 4096L * 4096L

        /** The whole of a page of [size] at [zoom]. */
        fun wholePage(page: PageIndex, size: PageSize, zoom: Float): RenderRequest =
            RenderRequest(page, zoom, PixelRegion(0, 0, size.pixelWidth(zoom), size.pixelHeight(zoom)))
    }
}

/**
 * Pixels produced by [DocumentSession.render].
 *
 * Format: 4 bytes per pixel in the order R, G, B, A, with premultiplied alpha.
 * This is the memory layout of Android's `Bitmap.Config.ARGB_8888`, so `Bitmap.copyPixelsFromBuffer` takes it as is.
 * The memory may be shared with the engine process; close the result as soon as the pixels are copied.
 */
interface RenderedPixels : AutoCloseable {
    val width: Int
    val height: Int

    /** Bytes per row; at least `width * 4`. */
    val rowBytes: Int

    /**
     * A new read-only view of the pixels on every access, positioned at 0 with `rowBytes * height` bytes remaining.
     * Throws [IllegalStateException] after [close].
     */
    val pixels: ByteBuffer

    /** Releases the memory. Idempotent. */
    override fun close()
}
