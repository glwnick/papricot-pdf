// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One image of a page the canvas can draw: the whole page at its base zoom (column and row [BASE]), or the tile at
 * [column] and [row] of the page's [TILE_SIZE] grid at [zoom] pixels per point, or the whole page as a thumbnail
 * (column and row [THUMBNAIL], ADR 0020).
 */
data class PageImageKey(val page: Int, val zoom: Float, val column: Int, val row: Int) {
    val isBase: Boolean get() = column == BASE
    val isThumbnail: Boolean get() = column == THUMBNAIL

    companion object {
        const val BASE: Int = -1
        const val THUMBNAIL: Int = -2

        fun base(page: Int, zoom: Float): PageImageKey = PageImageKey(page, zoom, BASE, BASE)

        fun thumbnail(page: Int, zoom: Float): PageImageKey = PageImageKey(page, zoom, THUMBNAIL, THUMBNAIL)
    }
}

/**
 * What the canvas shows, as far as rendering is concerned: the [camera] over a [viewport]. [settled] is false while the
 * zoom is changing; [direction] is the latest scroll direction (1 towards the end of the document, -1 towards the start).
 */
data class RenderView(val camera: Camera, val viewport: Viewport, val settled: Boolean = true, val direction: Int = 1)

/** An image the canvas wants, and the render request that produces it, if the page has the [pageSize] it was planned with. */
class PlannedImage(val key: PageImageKey, val request: RenderRequest, val pageSize: PageSize) {
    /** Memory the image takes once decoded: 4 bytes per pixel. */
    val bytes: Long get() = request.region.pixelCount * BYTES_PER_PIXEL

    override fun toString(): String = "PlannedImage($key, ${request.region})"
}

/**
 * The images the current view needs, most important first. The first [requiredCount] are the base images of the
 * visible pages: the view is complete once they are drawn. [EMPTY], for a canvas not laid out yet, is never complete.
 * Thumbnails are planned the same way: the first [requiredCount] are on screen.
 */
class RenderPlan(val images: List<PlannedImage>, val requiredCount: Int, val hasView: Boolean = true) {
    val required: List<PlannedImage> get() = images.subList(0, requiredCount)

    companion object {
        val EMPTY = RenderPlan(emptyList(), 0, hasView = false)
    }
}

/**
 * Decides what to render for a view (ADR 0009).
 *
 * Every page has a base image: the whole page at the zoom that fits it to the layout width, which is pixel for pixel
 * what zoom 1 shows. It is capped at [BASE_MAX_PIXELS], so a large screen or a huge page gets a coarser base.
 * When the view needs more detail than the base has, or less (so text is not shrunk from a larger image), the
 * visible part of the page is rendered as [TILE_SIZE] tiles at exactly the zoom on screen; while a pinch is still
 * changing the zoom, no tiles are planned, and the base and earlier tiles are scaled instead.
 *
 * Priorities: base images of visible pages (nearest the center of the screen first), then visible tiles (nearest the
 * center first), then base images of the pages within one screen above and below (in the scroll direction first),
 * then tiles within half a screen around the view.
 */
object RenderPlanner {
    const val TILE_SIZE: Int = 512

    /** 4 megapixels (16 MiB): more than a phone-width page, less than a full tablet-width page at full detail. */
    const val BASE_MAX_PIXELS: Long = 4L * 1024 * 1024

    /** Base images planned ahead of the view, beyond the visible pages. */
    const val PREFETCH_PAGES: Int = 4

    private const val BASE_ZOOM_STEP = 0.999f

    /** How much the zoom on screen may differ from an image's zoom before it no longer counts as sharp. */
    private const val SHARP_TOLERANCE = 0.01f

    fun baseZoom(layout: DocumentLayout, page: Int): Float {
        val size = layout.size(page)
        var zoom =
            minOf(layout.fitZoom(page), sqrt(BASE_MAX_PIXELS / (size.width.toDouble() * size.height)).toFloat(), RenderRequest.MAX_ZOOM)
        // Rounding the page up to whole pixels may add a row and a column.
        while (size.pixelWidth(zoom).toLong() * size.pixelHeight(zoom) > BASE_MAX_PIXELS) zoom *= BASE_ZOOM_STEP
        return zoom
    }

    /** The zoom, in pixels per point, at which [page] appears on screen under [camera]. */
    fun viewZoom(layout: DocumentLayout, page: Int, camera: Camera): Float =
        min(layout.fitZoom(page) * camera.zoom, RenderRequest.MAX_ZOOM)

    /** Whether an image rendered at [imageZoom] shows the page sharply at [viewZoom]. */
    fun isSharp(imageZoom: Float, viewZoom: Float): Boolean = abs(viewZoom / imageZoom - 1f) <= SHARP_TOLERANCE

    /** What [view] needs; pages for which [skip] is true (damaged ones) get nothing. */
    fun plan(layout: DocumentLayout, view: RenderView, skip: (Int) -> Boolean = { false }): RenderPlan {
        val camera = view.camera
        val viewport = view.viewport
        val settled = view.settled
        val direction = view.direction
        if (viewport.isEmpty) return RenderPlan.EMPTY
        val area = Area(camera.visibleLeft(), camera.visibleTop(), camera.visibleRight(viewport), camera.visibleBottom(viewport))
        val visible = layout.pagesIn(area).filterNot(skip).sortedBy { layout.distance(it, area) }

        val images = ArrayList<PlannedImage>()
        visible.forEach { images += base(layout, it) }
        val requiredCount = images.size

        if (settled) visible.forEach { images += tiles(layout, it, camera, area) }

        // One screen before and after the view along the layout's axis.
        val ahead = layout.pagesIn(area.grownAlong(layout.axis, 1.0))
            .filter { it !in visible && !skip(it) }
            .sortedWith(compareBy({ if ((it - (visible.firstOrNull() ?: 0)) * direction > 0) 0 else 1 }, { layout.distance(it, area) }))
            .take(PREFETCH_PAGES)
        ahead.forEach { images += base(layout, it) }

        if (settled) {
            // Half a screen around the view in every direction.
            val margin = area.grownAlong(DocumentLayout.Axis.Vertical, HALF).grownAlong(DocumentLayout.Axis.Horizontal, HALF)
            val seen = images.mapTo(HashSet()) { it.key }
            layout.pagesIn(margin).filterNot(skip).forEach { page ->
                tiles(layout, page, camera, margin).filterTo(images) { it.key !in seen }
            }
        }
        return RenderPlan(images, requiredCount)
    }

    private fun base(layout: DocumentLayout, page: Int): PlannedImage {
        val zoom = baseZoom(layout, page)
        val size = layout.size(page)
        return PlannedImage(PageImageKey.base(page, zoom), RenderRequest.wholePage(PageIndex(page), size, zoom), size)
    }

    /** Tiles of [page] that overlap [area], nearest its center first; none if the base is sharp at this zoom. */
    private fun tiles(layout: DocumentLayout, page: Int, camera: Camera, area: Area): List<PlannedImage> {
        val zoom = viewZoom(layout, page, camera)
        if (isSharp(baseZoom(layout, page), zoom)) return emptyList()
        val size = layout.size(page)
        // Layout pixels to page pixels at this zoom.
        val scale = zoom / layout.fitZoom(page).toDouble()
        val pageTop = layout.top(page).toDouble()
        val pageLeft = layout.left(page).toDouble()
        val pixelWidth = min(size.pixelWidth(zoom).toLong(), ceil(layout.width(page) * scale).toLong())
        val pixelHeight = min(size.pixelHeight(zoom).toLong(), ceil(layout.height(page) * scale).toLong())
        val left = max(0.0, (area.left - pageLeft) * scale)
        val top = max(0.0, (area.top - pageTop) * scale)
        val right = min(pixelWidth.toDouble(), (area.right - pageLeft) * scale)
        val bottom = min(pixelHeight.toDouble(), (area.bottom - pageTop) * scale)
        if (right <= left || bottom <= top) return emptyList()

        val centerX = (left + right) / 2
        val centerY = (top + bottom) / 2
        val tiles = ArrayList<PlannedImage>()
        for (row in floor(top / TILE_SIZE).toInt()..ceil(bottom / TILE_SIZE).toInt() - 1) {
            for (column in floor(left / TILE_SIZE).toInt()..ceil(right / TILE_SIZE).toInt() - 1) {
                val x = column.toLong() * TILE_SIZE
                val y = row.toLong() * TILE_SIZE
                val region =
                    PixelRegion(
                        x.toInt(),
                        y.toInt(),
                        min(TILE_SIZE.toLong(), pixelWidth - x).toInt(),
                        min(TILE_SIZE.toLong(), pixelHeight - y).toInt()
                    )
                tiles += PlannedImage(PageImageKey(page, zoom, column, row), RenderRequest(PageIndex(page), zoom, region), size)
            }
        }
        return tiles.sortedBy { tile ->
            val region = tile.request.region
            abs(region.left + region.width / 2.0 - centerX) + abs(region.top + region.height / 2.0 - centerY)
        }
    }

    private const val HALF = 0.5

    private fun DocumentLayout.pagesIn(area: Area): List<Int> = pagesIn(area.left, area.top, area.right, area.bottom)

    /** How far [page]'s center is from the center of [area], in layout pixels (Manhattan distance). */
    private fun DocumentLayout.distance(page: Int, area: Area): Double {
        val dx = left(page) + width(page) / 2.0 - (area.left + area.right) / 2
        val dy = top(page) + height(page) / 2.0 - (area.top + area.bottom) / 2
        return abs(dx) + abs(dy)
    }

    private class Area(val left: Double, val top: Double, val right: Double, val bottom: Double) {
        /** This area grown by [screens] of its own size before and after it along [axis]. */
        fun grownAlong(axis: DocumentLayout.Axis, screens: Double): Area = if (axis == DocumentLayout.Axis.Vertical) {
            val grow = (bottom - top) * screens
            Area(left, top - grow, right, bottom + grow)
        } else {
            val grow = (right - left) * screens
            Area(left - grow, top, right + grow, bottom)
        }
    }
}

internal const val BYTES_PER_PIXEL = 4L
