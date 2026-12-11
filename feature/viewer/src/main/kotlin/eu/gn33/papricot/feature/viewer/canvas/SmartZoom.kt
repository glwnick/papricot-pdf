// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * Where a double tap zooms (ADR 0016): to the column of text under the finger, found from the page's text blocks.
 * Plain Kotlin, so the choice is tested on the JVM; the canvas turns the column into a zoom and a camera.
 */
object SmartZoom {
    /** A tap this close to a block (in points) still counts as on it: between lines, or just beside a short one. */
    const val TAP_SLOP: Float = 8f

    /**
     * Blocks belong to one column when they overlap horizontally by at least this share of the wider one: a footnote
     * joins the column it sits in, but a heading across two columns joins neither.
     */
    const val SAME_COLUMN: Float = 0.5f

    /**
     * The left and right edge, in points, of the column of text at [tap] (in points from the page's top left) on a page
     * with [blocks]: the block under the tap, widened by every block that shares its column. Null if no block is at the
     * tap, so the canvas zooms around the finger instead.
     */
    fun columnAt(blocks: List<Rect>, tap: Point): ClosedFloatingPointRange<Float>? {
        val tapped = blocks.filter { tap in it.grown(TAP_SLOP) }.minByOrNull { distance(it, tap) } ?: return null
        val column = blocks.filter { sharesColumn(it, tapped) }
        val left = column.minOf { it.left }
        val right = column.maxOf { it.right }
        return left..right
    }

    private fun sharesColumn(block: Rect, tapped: Rect): Boolean {
        val overlap = min(block.right, tapped.right) - max(block.left, tapped.left)
        return overlap >= SAME_COLUMN * max(block.right - block.left, tapped.right - tapped.left)
    }

    private fun distance(block: Rect, tap: Point): Float {
        val dx = max(0f, max(block.left - tap.x, tap.x - block.right))
        val dy = max(0f, max(block.top - tap.y, tap.y - block.bottom))
        return dx + dy
    }

    private fun Rect.grown(by: Float): Rect = Rect(left - by, top - by, right + by, bottom + by)
}
