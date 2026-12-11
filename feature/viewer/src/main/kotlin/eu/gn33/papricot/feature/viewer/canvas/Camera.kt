// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import kotlin.math.max
import kotlin.math.min

/**
 * The canvas on screen, in pixels. [topPadding] and [bottomPadding] are the parts of the top and bottom edges that bars
 * may cover (the status bar and the viewer's top bar, the navigation bar): the start and end of the document can scroll
 * clear of them, and pages scroll on under them. They stay the same whether the bars are shown or not, so showing or
 * hiding a bar never moves the document. [bottomCover] is what else covers the document above the bottom padding for now,
 * such as the keyboard: its end can scroll clear of that too, and nothing else changes.
 */
data class Viewport(
    val width: Int,
    val height: Int,
    val topPadding: Int = 0,
    val bottomPadding: Int = 0,
    val bottomCover: Int = 0,
) {
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    /** Where what covers the bottom edge begins; from [topPadding] to here, the reader sees the document. */
    val clearBottom: Int get() = height - bottomPadding - bottomCover

    /** The scroll offset at the start of the document: the first page clears the top bars. */
    val minScrollY: Double get() = (-topPadding).toDouble()
}

/**
 * Which part of the document is on screen. The document is drawn [zoom] times its layout size, so the layout point
 * (x, y) appears at screen pixel (x * zoom - scrollX, y * zoom - scrollY).
 *
 * Scroll offsets are doubles: a 5,000-page document zoomed in is more pixels tall than a float can count exactly.
 */
data class Camera(val zoom: Float = MIN_ZOOM, val scrollX: Double = 0.0, val scrollY: Double = 0.0) {
    /** The visible part of the document, in layout pixels. */
    fun visibleLeft(): Double = scrollX / zoom

    fun visibleTop(): Double = scrollY / zoom

    fun visibleRight(viewport: Viewport): Double = (scrollX + viewport.width) / zoom

    fun visibleBottom(viewport: Viewport): Double = (scrollY + viewport.height) / zoom

    fun screenX(layoutX: Double): Double = layoutX * zoom - scrollX

    fun screenY(layoutY: Double): Double = layoutY * zoom - scrollY

    /**
     * The nearest camera that shows only the document: zoom within [MIN_ZOOM] and [MAX_ZOOM], no scrolling past the
     * ends (with the viewport's paddings), and a document narrower than the screen centered.
     */
    fun clamped(layout: DocumentLayout, viewport: Viewport): Camera {
        val zoom = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val contentWidth = layout.width.toDouble() * zoom
        val x = if (contentWidth <= viewport.width) {
            (contentWidth - viewport.width) / 2
        } else {
            scrollX.coerceIn(0.0, contentWidth - viewport.width)
        }
        val minY = viewport.minScrollY
        val maxY = max(minY, layout.height.toDouble() * zoom - viewport.clearBottom)
        return Camera(zoom, x, scrollY.coerceIn(minY, maxY))
    }

    fun scrolledBy(dx: Double, dy: Double, layout: DocumentLayout, viewport: Viewport): Camera =
        copy(scrollX = scrollX + dx, scrollY = scrollY + dy).clamped(layout, viewport)

    /**
     * Zoomed by [factor] around screen point ([focusX], [focusY]), which stays over the same spot of the document
     * unless clamping moves it.
     */
    fun zoomedBy(factor: Float, focusX: Float, focusY: Float, layout: DocumentLayout, viewport: Viewport): Camera {
        val target = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val layoutX = (scrollX + focusX) / zoom
        val layoutY = (scrollY + focusY) / zoom
        return Camera(target, layoutX * target - focusX, layoutY * target - focusY).clamped(layout, viewport)
    }

    /**
     * What this camera shows, in terms that survive a new layout (another screen width, page sizes now known, or
     * another mode): the row at the leading edge along the layout's axis (just below the top padding, where a reader
     * sees the top of the screen, or at the left edge in paged flow), and the position across it.
     */
    fun anchor(layout: DocumentLayout, viewport: Viewport): CameraAnchor {
        val vertical = layout.axis == DocumentLayout.Axis.Vertical
        val along = if (vertical) (scrollY + viewport.topPadding) / zoom else scrollX / zoom
        val row = layout.rowAt(along)
        val offset = ((along - layout.slotStart(row)) / layout.slotLength(row)).coerceIn(0.0, 1.0)
        return if (vertical) {
            CameraAnchor(layout.pagesOf(row).first, offset, centerX = (scrollX + viewport.width / 2.0) / zoom / layout.width, zoom = zoom)
        } else {
            CameraAnchor(layout.pagesOf(row).first, offset, topY = (scrollY + viewport.topPadding) / zoom / layout.height, zoom = zoom)
        }
    }

    companion object {
        /** Zoom 1 fits the page width to the screen (up to the reading width); the canvas zooms in from there. */
        const val MIN_ZOOM: Float = 1f
        const val MAX_ZOOM: Float = 16f

        /** Where a double tap zooms to, and back. */
        const val DOUBLE_TAP_ZOOM: Float = 2.5f
    }
}

/**
 * A camera position independent of the layout: the row of [page] at the leading edge along the layout's axis, [offset]
 * of the way into the row's slot (see [DocumentLayout.slotStart]), the position across the axis, and [zoom].
 * Across the axis, continuous flow uses [centerX], the horizontal center as a share of the document's width, and paged
 * flow [topY], the line below the top padding as a share of its height; each keeps its default in the other flow, so
 * changing the flow starts a page centered and from its top.
 */
data class CameraAnchor(
    val page: Int,
    val offset: Double,
    val centerX: Double = 0.5,
    val topY: Double = 0.0,
    val zoom: Float = Camera.MIN_ZOOM
) {
    fun camera(layout: DocumentLayout, viewport: Viewport): Camera {
        val row = layout.rowOf(min(page, layout.pageCount - 1))
        val along = layout.slotStart(row) + offset * layout.slotLength(row)
        val camera = if (layout.axis == DocumentLayout.Axis.Vertical) {
            Camera(zoom, centerX * layout.width * zoom - viewport.width / 2.0, along * zoom - viewport.topPadding)
        } else {
            Camera(zoom, along * zoom, topY * layout.height * zoom - viewport.topPadding)
        }
        return camera.clamped(layout, viewport)
    }

    /** As a saved state can hold it, in [SAVED_SIZE] values. */
    internal fun saved(): List<Any> = listOf(page, offset, centerX, topY, zoom)

    companion object {
        val START = CameraAnchor(page = 0, offset = 0.0)

        internal const val SAVED_SIZE = 5

        /** The anchor [saved] starts with. */
        internal fun restored(saved: List<Any>): CameraAnchor {
            val values = saved.iterator()
            return CameraAnchor(
                page = values.next() as Int,
                offset = values.next() as Double,
                centerX = values.next() as Double,
                topY = values.next() as Double,
                zoom = values.next() as Float,
            )
        }
    }
}
