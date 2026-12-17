// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

import kotlin.math.ceil

/**
 * What is left of ink's lines once an eraser has gone along [path], reaching [radius] points to either side
 * (docs/adr/0044-selecting-and-erasing.md): each line loses the parts within the eraser's reach and falls into the pieces
 * between, which end where the eraser's reach does. A line the eraser did not reach stays as it is, point for point.
 */
object InkErasing {
    /** How finely a line is followed past the eraser, in points: far finer than an eraser is wide. */
    private const val STEP = 0.25f

    /** Halvings that find where a line enters or leaves the eraser's reach, to a thousandth of [STEP]. */
    private const val REFINEMENTS = 10
    private const val HALF = 0.5f

    /** The pieces left of [lines]; the same lines, the same objects, if the eraser reached none of them. */
    fun erased(lines: List<List<Point>>, path: List<Point>, radius: Float): List<List<Point>> {
        require(radius > 0f && radius.isFinite()) { "An eraser needs a reach: $radius" }
        if (path.isEmpty()) return lines
        val reach = Reach(path, radius)
        if (lines.none { reach.touches(it) }) return lines
        return lines.flatMap { line -> if (reach.touches(line)) piecesOf(line, reach) else listOf(line) }
    }

    /**
     * How far from a line drawn [width] points wide an eraser reaching [radius] points takes it: to where it touches the
     * line's ink, half the width to either side of the line.
     */
    fun reachOf(radius: Float, width: Float): Float = radius + width.coerceAtLeast(0f) / 2

    /** Whether the eraser along [path] with [radius] reaches any of [lines]. */
    fun touches(lines: List<List<Point>>, path: List<Point>, radius: Float): Boolean {
        if (path.isEmpty()) return false
        val reach = Reach(path, radius)
        return lines.any { reach.touches(it) }
    }

    private fun piecesOf(line: List<Point>, reach: Reach): List<List<Point>> {
        if (line.size == 1) return if (reach.covers(line[0])) emptyList() else listOf(line)
        val pieces = Pieces(line[0], reach.covers(line[0]))
        for (index in 1 until line.size) {
            val start = line[index - 1]
            val end = line[index]
            val steps = if (reach.nears(start, end)) ceil(start.distanceTo(end) / STEP).toInt().coerceAtLeast(1) else 1
            var previous = start
            for (step in 1..steps) {
                val point = if (step == steps) end else lerp(start, end, step.toFloat() / steps)
                val covered = reach.covers(point)
                if (covered != pieces.covered) pieces.cross(edgeBetween(previous, point, reach, outsideFirst = covered), covered)
                previous = point
            }
            pieces.reach(end)
        }
        return pieces.done()
    }

    /** The pieces of a line left outside the eraser's reach, collected along it from its first point. */
    private class Pieces(first: Point, firstCovered: Boolean) {
        private val kept = mutableListOf<List<Point>>()
        private var piece: MutableList<Point>? = if (firstCovered) null else mutableListOf(first)

        /** Whether the line is within the reach where it has got to. */
        var covered: Boolean = firstCovered
            private set

        /** The line crosses the reach's edge at [edge], going in if [into]. */
        fun cross(edge: Point, into: Boolean) {
            covered = into
            if (into) {
                piece?.let {
                    it += edge
                    keep(it)
                }
                piece = null
            } else {
                piece = mutableListOf(edge)
            }
        }

        /** The line reaches one of its own points, [point]. */
        fun reach(point: Point) {
            if (!covered) piece?.add(point)
        }

        fun done(): List<List<Point>> {
            piece?.let(::keep)
            piece = null
            return kept
        }

        private fun keep(piece: List<Point>) {
            if (piece.size >= 2) kept += piece
        }
    }

    /** Where the line from [from] to [to] crosses the edge of the eraser's reach, [from] being outside if [outsideFirst]. */
    private fun edgeBetween(from: Point, to: Point, reach: Reach, outsideFirst: Boolean): Point {
        var outside = if (outsideFirst) from else to
        var inside = if (outsideFirst) to else from
        repeat(REFINEMENTS) {
            val middle = lerp(outside, inside, HALF)
            if (reach.covers(middle)) inside = middle else outside = middle
        }
        return outside
    }

    private fun lerp(from: Point, to: Point, t: Float) = Point(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t)

    /** The area an eraser along [path] covers, [radius] to either side. */
    private class Reach(private val path: List<Point>, private val radius: Float) {
        private val area = Rect(
            path.minOf { it.x } - radius,
            path.minOf { it.y } - radius,
            path.maxOf { it.x } + radius,
            path.maxOf { it.y } + radius,
        )

        fun covers(point: Point): Boolean = point.x >= area.left && point.x <= area.right && point.y >= area.top &&
            point.y <= area.bottom && point.distanceToLine(path) <= radius

        /** Whether the segment from [start] to [end] may come within reach: its box meets the reach's. */
        fun nears(start: Point, end: Point): Boolean = minOf(start.x, end.x) <= area.right && maxOf(start.x, end.x) >= area.left &&
            minOf(start.y, end.y) <= area.bottom && maxOf(start.y, end.y) >= area.top

        fun touches(line: List<Point>): Boolean = when (line.size) {
            0 -> false
            1 -> covers(line[0])
            else -> (1 until line.size).any { nears(line[it - 1], line[it]) } && lineDistance(line, path) <= radius
        }
    }
}
