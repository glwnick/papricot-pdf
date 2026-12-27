// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import eu.gn33.papricot.core.model.Rect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * A page's place on screen, in whole pixels. The page is placed as a child clipped to the screen extended by one screen
 * in every direction ([clipLeft] and so on), so a page zoomed far in never becomes a huge layout node, while at zoom 1
 * scrolling only moves pages and draws nothing again. The page itself starts at ([contentLeft], [contentTop]) within
 * that child. [pointScale] is screen pixels per point, and [viewZoom] the zoom images are rendered at for this view.
 */
internal data class PageGeometry(
    val clipLeft: Int,
    val clipTop: Int,
    val clipWidth: Int,
    val clipHeight: Int,
    val contentLeft: Int,
    val contentTop: Int,
    val pageWidth: Int,
    val pageHeight: Int,
    val pointScale: Float,
    val viewZoom: Float,
) {
    /** Where [area] of the page, in points, is within the child; only the part the child reaches, empty if that is none. */
    fun areaOf(area: Rect): IntRect {
        val left = max(0, contentLeft + (area.left * pointScale).roundToInt())
        val top = max(0, contentTop + (area.top * pointScale).roundToInt())
        val right = min(clipWidth, contentLeft + (area.right * pointScale).roundToInt())
        val bottom = min(clipHeight, contentTop + (area.bottom * pointScale).roundToInt())
        return IntRect(left, top, max(left, right), max(top, bottom))
    }

    /**
     * The whole pixels an image drawn over [area] covers, within the child ([coverAt]), not rounded to the nearest pixel as
     * in [areaOf].
     */
    fun coverOf(area: Rect): IntRect {
        val cover = area.coverAt(pointScale)
        val left = max(0, contentLeft + cover.left)
        val top = max(0, contentTop + cover.top)
        val right = min(clipWidth, contentLeft + cover.right)
        val bottom = min(clipHeight, contentTop + cover.bottom)
        return IntRect(left, top, max(left, right), max(top, bottom))
    }

    companion object {
        val NONE = PageGeometry(0, 0, 0, 0, 0, 0, 0, 0, 1f, 1f)

        /** Where [page] is; [NONE] for one that is gone, which stays composed for a moment after the [layout] lost it. */
        fun of(layout: DocumentLayout, camera: Camera, viewport: Viewport, page: Int): PageGeometry {
            if (page >= layout.pageCount) return NONE
            val left = camera.screenX(layout.left(page).toDouble()).roundToLong()
            val top = camera.screenY(layout.top(page).toDouble()).roundToLong()
            val right = camera.screenX(layout.right(page).toDouble()).roundToLong()
            val bottom = camera.screenY(layout.bottom(page).toDouble()).roundToLong()
            val clipLeft = max(left, -viewport.width.toLong())
            val clipTop = max(top, -viewport.height.toLong())
            val clipRight = max(clipLeft, min(right, 2L * viewport.width))
            val clipBottom = max(clipTop, min(bottom, 2L * viewport.height))
            return PageGeometry(
                clipLeft = clipLeft.toInt(),
                clipTop = clipTop.toInt(),
                clipWidth = (clipRight - clipLeft).toInt(),
                clipHeight = (clipBottom - clipTop).toInt(),
                contentLeft = (left - clipLeft).toInt(),
                contentTop = (top - clipTop).toInt(),
                pageWidth = (right - left).toInt(),
                pageHeight = (bottom - top).toInt(),
                pointScale = layout.fitZoom(page) * camera.zoom,
                viewZoom = RenderPlanner.viewZoom(layout, page, camera),
            )
        }
    }
}

/**
 * The whole pixels an image drawn over this area of a page, in points, covers on an image of the page at [scale] pixels
 * per point: MuPDF widens an upright image to whole pixels on every side, so the edges are rounded outward.
 */
internal fun Rect.coverAt(scale: Float): IntRect =
    IntRect(
        floor(left * scale + EDGE_SLACK).toInt(),
        floor(top * scale + EDGE_SLACK).toInt(),
        ceil(right * scale - EDGE_SLACK).toInt(),
        ceil(bottom * scale - EDGE_SLACK).toInt(),
    )

/** How far past a pixel edge an image edge must reach to cover that pixel, for rounding errors in points. */
private const val EDGE_SLACK = 0.01f

/** Places each page where the camera of [state] shows it, with room around it for its shadow. */
internal fun pagePlacement(state: DocumentCanvasState) = MeasurePolicy { measurables, constraints ->
    val current = state.layout
    val camera = state.camera
    val room = PAPER_SHADOW_ROOM.roundToPx()
    val placed = if (current == null) {
        emptyList()
    } else {
        measurables.map { measurable ->
            val geometry = PageGeometry.of(current, camera, state.viewport, measurable.layoutId as Int)
            measurable.measure(Constraints.fixed(geometry.clipWidth + 2 * room, geometry.clipHeight + 2 * room)) to geometry
        }
    }
    layout(constraints.maxWidth, constraints.maxHeight) {
        placed.forEach { (placeable, geometry) -> placeable.place(geometry.clipLeft - room, geometry.clipTop - room) }
    }
}
