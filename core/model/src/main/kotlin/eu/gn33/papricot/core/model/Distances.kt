// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

import kotlin.math.hypot
import kotlin.math.sqrt

/** How far this point is from [other]. */
fun Point.distanceTo(other: Point): Float = hypot(x - other.x, y - other.y)

/** How far this point is from the segment from [start] to [end]. */
fun Point.distanceToSegment(start: Point, end: Point): Float {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val length = dx * dx + dy * dy
    if (length == 0f) return distanceTo(start)
    val along = (((x - start.x) * dx + (y - start.y) * dy) / length).coerceIn(0f, 1f)
    return distanceTo(Point(start.x + along * dx, start.y + along * dy))
}

/** How far this point is from the line through [points], one after another; a single point is a dot. Infinite for none. */
fun Point.distanceToLine(points: List<Point>): Float = when (points.size) {
    0 -> Float.POSITIVE_INFINITY
    1 -> distanceTo(points[0])
    else -> (1 until points.size).minOf { distanceToSegment(points[it - 1], points[it]) }
}

/** How close the segments from [a] to [b] and from [c] to [d] come: none if they cross. */
fun segmentDistance(a: Point, b: Point, c: Point, d: Point): Float {
    if (crosses(a, b, c, d)) return 0f
    return minOf(a.distanceToSegment(c, d), b.distanceToSegment(c, d), c.distanceToSegment(a, b), d.distanceToSegment(a, b))
}

/** How close the lines through [first] and [second] come; infinite if either has no point. */
fun lineDistance(first: List<Point>, second: List<Point>): Float {
    if (first.isEmpty() || second.isEmpty()) return Float.POSITIVE_INFINITY
    if (first.size == 1) return first[0].distanceToLine(second)
    if (second.size == 1) return second[0].distanceToLine(first)
    var nearest = Float.POSITIVE_INFINITY
    for (i in 1 until first.size) {
        for (j in 1 until second.size) {
            nearest = minOf(nearest, segmentDistance(first[i - 1], first[i], second[j - 1], second[j]))
            if (nearest == 0f) return 0f
        }
    }
    return nearest
}

/** Whether [point] is inside the polygon through [corners], by the even-odd rule. */
fun isInside(point: Point, corners: List<Point>): Boolean {
    var inside = false
    var previous = corners.lastOrNull() ?: return false
    for (corner in corners) {
        val crossesRow = (corner.y > point.y) != (previous.y > point.y)
        if (crossesRow) {
            val x = corner.x + (point.y - corner.y) * (previous.x - corner.x) / (previous.y - corner.y)
            if (point.x < x) inside = !inside
        }
        previous = corner
    }
    return inside
}

/** How far [point] is from the edge of the ellipse in [bounds], about: exact on its axes, close elsewhere. */
fun ellipseEdgeDistance(point: Point, bounds: Rect): Float {
    val rx = bounds.width / 2
    val ry = bounds.height / 2
    if (rx == 0f || ry == 0f) return point.distanceToSegment(Point(bounds.left, bounds.top), Point(bounds.right, bounds.bottom))
    val cx = bounds.left + rx
    val cy = bounds.top + ry
    val dx = point.x - cx
    val dy = point.y - cy
    val scale = sqrt((dx * dx) / (rx * rx) + (dy * dy) / (ry * ry))
    if (scale == 0f) return minOf(rx, ry)
    // The point on the edge in the same direction from the center.
    val edge = Point(cx + dx / scale, cy + dy / scale)
    return point.distanceTo(edge)
}

private fun crosses(a: Point, b: Point, c: Point, d: Point): Boolean {
    val d1 = side(c, d, a)
    val d2 = side(c, d, b)
    val d3 = side(a, b, c)
    val d4 = side(a, b, d)
    return d1 * d2 < 0f && d3 * d4 < 0f
}

private fun side(from: Point, to: Point, point: Point): Float = (to.x - from.x) * (point.y - from.y) - (to.y - from.y) * (point.x - from.x)
