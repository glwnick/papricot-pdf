// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The shape of a finished stroke as an ink annotation keeps it (docs/adr/0040-ink.md): its [line], the points other
 * readers draw it through, and its [outline], the closed shapes it covers, which is how it looks.
 */
class InkShape(val line: List<Point>, val outline: List<List<Point>>) {
    /** The area the stroke covers: its outline's, or for a stroke without one, its line's widened by half of [width]. */
    fun bounds(width: Float): Rect {
        val points = outline.flatten()
        if (points.isEmpty()) return strokeBounds(line, width)
        return Rect(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
    }

    companion object {
        /**
         * Points closer than this, in points of the page, to the line through their neighbours add nothing a reader sees:
         * a twentieth of a pixel at 3.5 times a phone's zoom of 100 %.
         */
        const val TOLERANCE = 0.01f

        /**
         * [line] and [outline] made as small as they can be without a visible change, and an outline left out if the
         * annotation would still have more than [AnnotationContent.MAX_POINTS] points: readers then draw the line.
         */
        fun of(line: List<Point>, outline: List<List<Point>>, maxPoints: Int = AnnotationContent.MAX_POINTS): InkShape {
            val kept = simplified(line, TOLERANCE).take(maxPoints)
            val shapes = outline.map { simplified(it, TOLERANCE) }.filter { it.size >= MIN_CORNERS }
            val fits = kept.size + shapes.sumOf { it.size } <= maxPoints
            return InkShape(kept, if (fits) shapes else emptyList())
        }

        /** A shape needs at least three corners to have an inside. */
        private const val MIN_CORNERS = 3
    }
}

/**
 * The ink annotation [this] stroke makes, by [author]: lines [StrokeStyle.width] wide through its line for readers that
 * draw ink again, and its outline as the way it looks.
 */
fun Stroke.content(author: String): AnnotationContent = AnnotationContent(
    kind = AnnotationKind.Ink,
    bounds = shape.bounds(style.width),
    color = style.color,
    opacity = style.opacity,
    borderWidth = style.width,
    author = author,
    ink = listOf(shape.line),
    outline = shape.outline,
)

/**
 * [points] without those within [tolerance] of the line between the points kept around them (Ramer, Douglas and Peucker),
 * the first and last always kept.
 */
fun simplified(points: List<Point>, tolerance: Float): List<Point> {
    if (points.size <= 2) return points
    val keep = BooleanArray(points.size)
    keep[0] = true
    keep[points.lastIndex] = true
    // Spans still to look at, as pairs of indices; a stack, not recursion, so a long stroke never runs the stack out.
    val spans = ArrayDeque<Pair<Int, Int>>()
    spans.addLast(0 to points.lastIndex)
    while (spans.isNotEmpty()) {
        val (first, last) = spans.removeLast()
        var farthest = -1
        var distance = tolerance
        for (index in first + 1 until last) {
            val away = distanceToSegment(points[index], points[first], points[last])
            if (away > distance) {
                distance = away
                farthest = index
            }
        }
        if (farthest >= 0) {
            keep[farthest] = true
            spans.addLast(first to farthest)
            spans.addLast(farthest to last)
        }
    }
    return points.filterIndexed { index, _ -> keep[index] }
}

/** How far [point] is from the segment from [start] to [end]. */
private fun distanceToSegment(point: Point, start: Point, end: Point): Float {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val length = dx * dx + dy * dy
    val along = if (length == 0f) 0f else ((point.x - start.x) * dx + (point.y - start.y) * dy) / length
    return when {
        along <= 0f -> hypot(point.x - start.x, point.y - start.y)
        along >= 1f -> hypot(point.x - end.x, point.y - end.y)
        else -> abs((point.x - start.x) * dy - (point.y - start.y) * dx) / sqrt(length)
    }
}
