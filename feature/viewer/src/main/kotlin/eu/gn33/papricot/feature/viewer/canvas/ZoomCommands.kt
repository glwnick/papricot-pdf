// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.geometry.Offset
import eu.gn33.papricot.core.model.Point
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.min

/**
 * A double tap at [focus], in screen pixels (ADR 0016): zoomed in, it goes back to zoom 1; otherwise it zooms to the
 * column of text under the finger, from [textBlocks], so the column fills the screen's width less the margins, keeping
 * the tapped line where it is; without a column, or when that would barely zoom, it zooms to 250% around the finger.
 */
fun DocumentCanvasState.doubleTap(scope: CoroutineScope, focus: Offset, textBlocks: TextBlocksSource?) =
    animateCamera(scope) { start -> doubleTapTarget(start, focus, textBlocks) }

private suspend fun DocumentCanvasState.doubleTapTarget(start: Camera, focus: Offset, textBlocks: TextBlocksSource?): Camera? {
    val layout = layout ?: return null
    val zoomedIn = start.zoom > Camera.MIN_ZOOM + ZOOM_EPSILON
    if (zoomedIn) return start.zoomedBy(Camera.MIN_ZOOM / start.zoom, focus.x, focus.y, layout, viewport)
    val fallback = { start.zoomedBy(Camera.DOUBLE_TAP_ZOOM / start.zoom, focus.x, focus.y, layout, viewport) }
    return columnCamera(layout, start, focus, textBlocks) ?: fallback()
}

/** Zooms in or out by [factor] around the middle of the space between the bars, as the zoom commands and keys do. */
fun DocumentCanvasState.zoomStep(scope: CoroutineScope, factor: Float) = animateCamera(scope) { start ->
    val layout = layout ?: return@animateCamera null
    val middleY = (viewport.topPadding + viewport.height - viewport.bottomPadding) / 2f
    start.zoomedBy(factor, viewport.width / 2f, middleY, layout, viewport)
}

/** Back to zoom 1 around the middle of the screen, as Ctrl with 0 does. */
fun DocumentCanvasState.resetZoom(scope: CoroutineScope) = animateCamera(scope) { start ->
    val layout = layout ?: return@animateCamera null
    start.zoomedBy(Camera.MIN_ZOOM / start.zoom, viewport.width / 2f, viewport.height / 2f, layout, viewport)
}

/** The camera that fits the column of text under [focus], or null to fall back. */
private suspend fun DocumentCanvasState.columnCamera(
    layout: DocumentLayout,
    start: Camera,
    focus: Offset,
    textBlocks: TextBlocksSource?,
): Camera? {
    val x = (start.scrollX + focus.x) / start.zoom
    val y = (start.scrollY + focus.y) / start.zoom
    val page = layout.pageAt(x, y)
    val tap = layout.pointOn(page, x, y)
    // The blocks usually arrive in a few milliseconds; a slow page falls back rather than keep the reader waiting.
    val blocks = if (tap == null) null else withTimeoutOrNull(BLOCKS_WAIT_MS) { textBlocks?.blocksOf(page) }
    val column = if (tap == null || blocks == null) null else SmartZoom.columnAt(blocks, tap)
    val pointScale = layout.fitZoom(page)
    val columnWidth = column?.let { (it.endInclusive - it.start) * pointScale } ?: return null
    val columnLeft = layout.left(page) + column.start * pointScale
    val zoom = min(Camera.MAX_ZOOM, (viewport.width - 2 * layout.margin) / columnWidth)
    val scrollX = (columnLeft + columnWidth / 2) * zoom - viewport.width / 2.0
    return if (zoom < MIN_SMART_ZOOM) null else Camera(zoom, scrollX, y * zoom - focus.y)
}

/** Layout point ([x], [y]) in points from [page]'s top left, or null if it is not on the page. */
private fun DocumentLayout.pointOn(page: Int, x: Double, y: Double): Point? {
    val onPage = x >= left(page) && x < right(page) && y >= top(page) && y < bottom(page)
    return if (onPage) Point(((x - left(page)) / fitZoom(page)).toFloat(), ((y - top(page)) / fitZoom(page)).toFloat()) else null
}

private const val ZOOM_EPSILON = 0.01f

/** A column so wide that fitting it would zoom less than this falls back to 250%: zooming in should be worth it. */
private const val MIN_SMART_ZOOM = 1.2f

/** How long a double tap waits for a page's text blocks before zooming around the finger instead. */
private const val BLOCKS_WAIT_MS = 150L
