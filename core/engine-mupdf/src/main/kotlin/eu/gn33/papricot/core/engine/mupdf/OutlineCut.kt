// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import android.graphics.Path
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.distanceTo
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Cuts an eraser's reach out of ink's outline (docs/adr/0044-selecting-and-erasing.md): the shapes, filled by the nonzero
 * rule as [InkAppearance] fills them, less the area within a radius of the eraser's path, through Android's path
 * operations, as closed shapes again.
 */
internal object OutlineCut {
    /** How far the shapes left may stray from the exact cut, in points: less than a pixel at any zoom the viewer shows. */
    private const val TOLERANCE = 0.02f

    /** [outline] less the area within [radius] of [path]; empty if nothing is left. */
    fun cut(outline: List<List<Point>>, path: List<Point>, radius: Float): List<List<Point>> {
        val shapes = Path().apply { fillType = Path.FillType.WINDING }
        for (shape in outline) {
            if (shape.size < MIN_CORNERS) continue
            shapes.moveTo(shape[0].x, shape[0].y)
            for (point in shape.drop(1)) shapes.lineTo(point.x, point.y)
            shapes.close()
        }
        val reach = reachOf(path, radius)
        if (!shapes.op(reach, Path.Op.DIFFERENCE)) return outline
        return contoursOf(shapes).filter { it.size >= MIN_CORNERS }
    }

    /** The area within [radius] of [path]: a circle at each point and a band along each step, all filled together. */
    private fun reachOf(path: List<Point>, radius: Float): Path {
        val reach = Path().apply { fillType = Path.FillType.WINDING }
        val kept = mutableListOf<Point>()
        // Points closer than a quarter of the reach to the last kept add nothing the circles and bands miss.
        for (point in path) if (kept.isEmpty() || kept.last().distanceTo(point) >= radius * LEAST_STEP) kept += point
        if (kept.last() != path.last()) kept += path.last()
        for (point in kept) reach.addCircle(point.x, point.y, radius, Path.Direction.CW)
        for (index in 1 until kept.size) {
            val from = kept[index - 1]
            val to = kept[index]
            val angle = atan2(to.y - from.y, to.x - from.x)
            // A step across, half as wide as the eraser on either side.
            val dx = -sin(angle) * radius
            val dy = cos(angle) * radius
            reach.moveTo(from.x + dx, from.y + dy)
            reach.lineTo(to.x + dx, to.y + dy)
            reach.lineTo(to.x - dx, to.y - dy)
            reach.lineTo(from.x - dx, from.y - dy)
            reach.close()
        }
        return reach
    }

    /**
     * The closed shapes of [path] as points: [Path.approximate] gives each point with how far along the whole path it is,
     * and a shape begins where that does not grow.
     */
    private fun contoursOf(path: Path): List<List<Point>> {
        val values = path.approximate(TOLERANCE)
        val contours = mutableListOf<List<Point>>()
        var contour = mutableListOf<Point>()
        var previous = Float.NaN
        for (index in values.indices step VALUES_PER_POINT) {
            val along = values[index]
            val point = Point(values[index + 1], values[index + 2])
            if (along == previous && contour.isNotEmpty() && contour.last() != point) {
                contours += contour
                contour = mutableListOf()
            }
            if (contour.isEmpty() || contour.last() != point) contour += point
            previous = along
        }
        if (contour.isNotEmpty()) contours += contour
        // A closed shape ends where it began; the fill closes it again.
        return contours.map { shape -> if (shape.size > 1 && shape.first() == shape.last()) shape.dropLast(1) else shape }
    }

    private const val MIN_CORNERS = 3

    /** The least step along the eraser's path worth a circle of its own, as a share of the reach. */
    private const val LEAST_STEP = 0.25f
    private const val VALUES_PER_POINT = 3
}
