// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.geometry.Offset
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import kotlin.math.max
import kotlin.math.min

/** Where [area] of [page], in points, is on screen, in pixels from the canvas's top left; null if that is not known. */
internal fun DocumentCanvasState.placeOf(page: Int, area: Rect): Rect? {
    val layout = layout?.takeIf { page < it.pageCount } ?: return null
    val scale = layout.fitZoom(page).toDouble()
    return Rect(
        camera.screenX(layout.left(page) + area.left * scale).toFloat(),
        camera.screenY(layout.top(page) + area.top * scale).toFloat(),
        camera.screenX(layout.left(page) + area.right * scale).toFloat(),
        camera.screenY(layout.top(page) + area.bottom * scale).toFloat(),
    )
}

/** Where [point] of [page], in points, is on screen, in pixels from the canvas's top left; null if that is not known. */
internal fun DocumentCanvasState.screenPlaceOf(page: Int, point: Point): Offset? =
    placeOf(page, Rect(point.x, point.y, point.x, point.y))?.let { Offset(it.left, it.top) }

/** The page at [place] on screen, or the one nearest to it, and the point there, in points from its top left; it may be outside. */
internal fun DocumentCanvasState.pagePointAt(place: Offset): Pair<Int, Point>? {
    val layout = layout ?: return null
    val x = (camera.scrollX + place.x) / camera.zoom
    val y = (camera.scrollY + place.y) / camera.zoom
    val page = layout.pageAt(x, y)
    val scale = layout.fitZoom(page)
    return page to Point(((x - layout.left(page)) / scale).toFloat(), ((y - layout.top(page)) / scale).toFloat())
}

/** Screen pixels per point of [page]; of a page that is gone, as of one not laid out yet. */
internal fun DocumentCanvasState.pointScale(page: Int): Float =
    (layout?.takeIf { page < it.pageCount }?.fitZoom(page) ?: 1f) * camera.zoom

/** Scrolls by ([dx], [dy]) screen pixels, in paged flow without leaving the row on screen; returns how far it moved. */
internal fun DocumentCanvasState.scrollWithinRow(dx: Float, dy: Float): Offset {
    val layout = layout ?: return Offset.Zero
    if (layout.axis == DocumentLayout.Axis.Vertical) return scrollBy(dx, dy)
    val row = layout.rowOf(currentPage)
    val start = layout.slotStart(row) * camera.zoom.toDouble()
    val end = max(start, start + layout.slotLength(row) * camera.zoom.toDouble() - viewport.width)
    return scrollBy(((camera.scrollX + dx).coerceIn(start, end) - camera.scrollX).toFloat(), dy)
}

/** Whether any of [area] of [page] is on screen. */
internal fun DocumentCanvasState.shows(page: Int, area: Rect): Boolean {
    val place = placeOf(page, area) ?: return false
    return place.right > 0 && place.left < viewport.width && place.bottom > 0 && place.top < viewport.height
}

/** Whether all of [area] of [page] is on screen and clear of what covers its edges. */
internal fun DocumentCanvasState.showsWhole(page: Int, area: Rect): Boolean {
    val place = placeOf(page, area) ?: return false
    val acrossIsIn = place.left >= 0 && place.right <= viewport.width
    return acrossIsIn && place.top >= viewport.topPadding && place.bottom <= viewport.clearBottom
}

/** The share of the screen that [area] of [page] covers, from 0 to 1. */
internal fun DocumentCanvasState.coverOf(page: Int, area: Rect): Float {
    val place = placeOf(page, area) ?: return 0f
    val width = max(0f, min(place.right, viewport.width.toFloat()) - max(place.left, 0f))
    val height = max(0f, min(place.bottom, viewport.height.toFloat()) - max(place.top, 0f))
    return width * height / max(1f, viewport.width.toFloat() * viewport.height)
}

/**
 * Scrolls no further than it takes to show [area] of [page] between the bars with [room] pixels around it; where it does not
 * fit, its start.
 */
internal fun DocumentCanvasState.bringIntoView(page: Int, area: Rect, room: Float) {
    val place = placeOf(page, area) ?: return
    val dx = distance(place.left - room, place.right + room, 0f, viewport.width.toFloat())
    val bottom = viewport.clearBottom.toFloat()
    val dy = distance(place.top - room, place.bottom + room, viewport.topPadding.toFloat(), bottom)
    if (dx == 0f && dy == 0f) return
    stopAnimation()
    scrollBy(dx, dy)
}

/** How far to scroll to bring [start] to [end] between [from] and [to]. */
private fun distance(start: Float, end: Float, from: Float, to: Float): Float {
    val inView = start >= from && end <= to
    val fillsView = start <= from && end >= to
    return when {
        inView || fillsView -> 0f
        start > from && end - start <= to - from -> end - to
        else -> start - from
    }
}
