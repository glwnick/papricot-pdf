// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

import kotlin.math.ceil

/*
 * Page coordinates are PDF points (1/72 inch) on the page as displayed: after the page rotation and crop box are applied,
 * with the origin at the top-left corner and y growing downwards.
 */

/** A point in page coordinates. */
data class Point(val x: Float, val y: Float)

/** An axis-aligned rectangle in page coordinates. */
data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init {
        require(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()) { "Rect must be finite: $this" }
        require(right >= left && bottom >= top) { "Rect must not be inverted: $this" }
    }

    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val isEmpty: Boolean get() = width == 0f || height == 0f

    /** True if [point] lies inside this rectangle; the right and bottom edges are exclusive. */
    operator fun contains(point: Point): Boolean = point.x >= left && point.x < right && point.y >= top && point.y < bottom

    /** True if [other] lies completely inside this rectangle. */
    operator fun contains(other: Rect): Boolean =
        other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom
}

/**
 * Four corners of a possibly rotated rectangle, such as a run of text on a rotated line.
 * Corner names follow the text direction: upper-left, upper-right, lower-left, lower-right.
 */
data class Quad(val upperLeft: Point, val upperRight: Point, val lowerLeft: Point, val lowerRight: Point) {
    /** Smallest axis-aligned rectangle containing all four corners. */
    val bounds: Rect
        get() {
            val xs = floatArrayOf(upperLeft.x, upperRight.x, lowerLeft.x, lowerRight.x)
            val ys = floatArrayOf(upperLeft.y, upperRight.y, lowerLeft.y, lowerRight.y)
            return Rect(xs.min(), ys.min(), xs.max(), ys.max())
        }

    /** The same area, read in the other direction. */
    fun reversed(): Quad = Quad(upperLeft = upperRight, upperRight = upperLeft, lowerLeft = lowerRight, lowerRight = lowerLeft)

    /** The right edge alone, where reading it ends, as an area without width. */
    val end: Quad get() = Quad(upperLeft = upperRight, upperRight = upperRight, lowerLeft = lowerRight, lowerRight = lowerRight)

    companion object {
        fun of(rect: Rect): Quad = Quad(
            upperLeft = Point(rect.left, rect.top),
            upperRight = Point(rect.right, rect.top),
            lowerLeft = Point(rect.left, rect.bottom),
            lowerRight = Point(rect.right, rect.bottom),
        )
    }
}

/** Size of a page as displayed, in points. */
data class PageSize(val width: Float, val height: Float) {
    init {
        require(width.isFinite() && width > 0f && height.isFinite() && height > 0f) { "Page size must be positive: $this" }
    }

    /**
     * Width in pixels when rendered at [zoom] pixels per point.
     * Rounds up like MuPDF's `fz_irect_from_rect`, so a partly covered pixel column belongs to the page.
     */
    fun pixelWidth(zoom: Float): Int = ceil(width * zoom).toInt()

    /** Height in pixels when rendered at [zoom] pixels per point; see [pixelWidth]. */
    fun pixelHeight(zoom: Float): Int = ceil(height * zoom).toInt()

    companion object {
        /** A page size from numbers that may be unusable (written in a file, or sent by another process); null if so. */
        fun orNull(width: Float, height: Float): PageSize? = if (isUsable(width) && isUsable(height)) PageSize(width, height) else null

        private fun isUsable(length: Float): Boolean = length.isFinite() && length > 0f
    }
}
