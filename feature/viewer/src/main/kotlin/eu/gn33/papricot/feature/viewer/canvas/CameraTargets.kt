// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import kotlin.math.max
import kotlin.math.min

/** This camera at the top of [row], as [DocumentCanvasState.goTo] shows it. */
internal fun Camera.atRow(row: Int, layout: DocumentLayout, viewport: Viewport): Camera {
    val moved = if (layout.axis == DocumentLayout.Axis.Vertical) {
        val top = if (row == 0) 0.0 else layout.rowStart(row) - layout.gap / 2.0
        copy(scrollY = top * zoom - viewport.topPadding)
    } else {
        // Paged flow: the row's slot fills the screen, seen from the top.
        copy(scrollX = layout.slotStart(row) * zoom.toDouble(), scrollY = viewport.minScrollY)
    }
    return moved.clamped(layout, viewport)
}

/**
 * This camera with [point] of [page] where the top of a page gone to is. Zoomed in, the view stays where it is across the
 * page if the point is in it, and otherwise starts at the point.
 */
internal fun Camera.atPoint(page: Int, point: Point, layout: DocumentLayout, viewport: Viewport): Camera {
    val x = (layout.left(page) + point.x.toDouble() * layout.fitZoom(page)) * zoom
    val y = (layout.top(page) + point.y.toDouble() * layout.fitZoom(page) - layout.gap / 2.0) * zoom
    val onRow = atRow(layout.rowOf(page), layout, viewport)
    val inView = x >= onRow.scrollX && x < onRow.scrollX + viewport.width
    return onRow.copy(
        scrollX = if (inView) onRow.scrollX else x - layout.margin,
        scrollY = y - viewport.topPadding
    ).clamped(layout, viewport)
}

/**
 * This camera with [area] of [page] a quarter down what the reader sees of the document. Zoomed in, the view stays where it
 * is across the page if the area is in it, and otherwise has the area in its middle.
 */
internal fun Camera.around(page: Int, area: Rect, layout: DocumentLayout, viewport: Viewport): Camera {
    val scale = layout.fitZoom(page).toDouble()
    val left = (layout.left(page) + area.left * scale) * zoom
    val right = (layout.left(page) + area.right * scale) * zoom
    val top = (layout.top(page) + area.top * scale) * zoom
    val row = layout.rowOf(page)
    val onRow = atRow(row, layout, viewport)
    val inView = left >= onRow.scrollX && right <= onRow.scrollX + viewport.width
    val x = if (inView) onRow.scrollX else (left + right - viewport.width) / 2
    // Paged flow shows only this row.
    val rowEnd = (layout.slotStart(row) + layout.slotLength(row)).toDouble() * zoom - viewport.width
    val isPaged = layout.axis == DocumentLayout.Axis.Horizontal
    return onRow.copy(
        scrollX = if (isPaged) max(onRow.scrollX, min(x, rowEnd)) else x,
        scrollY = top - viewport.topPadding - (viewport.clearBottom - viewport.topPadding) * AROUND_FROM_TOP,
    ).clamped(layout, viewport)
}

/** How far down the view an area gone to is. */
private const val AROUND_FROM_TOP = 0.25
