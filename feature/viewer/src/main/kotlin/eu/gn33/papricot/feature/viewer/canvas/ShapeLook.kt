// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.Point
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** One step of a path, in points from the page's top left. */
internal sealed interface PathStep {
    data class MoveTo(val to: Point) : PathStep

    data class LineTo(val to: Point) : PathStep

    data class CubicTo(val control1: Point, val control2: Point, val to: Point) : PathStep

    data object Close : PathStep
}

/** A path as a shape's appearance paints it: [stroked] in the annotation's color, [filled] with its interior color. */
internal class Figure(val steps: List<PathStep>, val stroked: Boolean, val filled: Boolean)

/**
 * How a shape looks once written (docs/adr/0041-shapes.md): its [figures], painted in order with lines [width] points wide,
 * butt ends and, where lines meet, [beveled] corners (a cloud) or mitered ones.
 */
internal class ShapeLook(val figures: List<Figure>, val width: Float, val beveled: Boolean)

/**
 * The look MuPDF gives a rectangle, ellipse, line, polygon or polyline annotation with [content] when it draws its
 * appearance (`pdf-appearance.c`, which matches Acrobat): the same paths, from the same arithmetic, so a shape drawn on
 * screen and its annotation drawn in the page look alike. MuPDF works in the PDF's own coordinates, whose y axis points up,
 * and a cloud's arcs turn one way in them: the paths are worked out there and turned back.
 * A kind that is not a shape looks like nothing.
 */
internal fun shapeLook(content: AnnotationContent): ShapeLook {
    val shape = ShapePainter(content.borderWidth, stroked = content.color != null, filled = content.interiorColor != null)
    when (content.kind) {
        AnnotationKind.Square, AnnotationKind.Circle -> shape.box(content)
        AnnotationKind.Line -> shape.line(content)
        AnnotationKind.Polygon, AnnotationKind.PolyLine -> shape.polygon(content)
        else -> Unit
    }
    return ShapeLook(shape.figures, content.borderWidth, shape.beveled)
}

/** A place in the PDF's own orientation: y up. */
private data class V(val x: Float, val y: Float)

private fun Point.up() = V(x, -y)

private fun V.down() = Point(x, -y)

/** The figures of one shape, in lines [width] wide, [stroked] and [filled] as its colors allow. */
private class ShapePainter(private val width: Float, private val stroked: Boolean, private val filled: Boolean) {
    val figures = ArrayList<Figure>()
    var beveled = false
    private var steps = ArrayList<PathStep>()

    fun moveTo(x: Float, y: Float) {
        steps += PathStep.MoveTo(V(x, y).down())
    }

    fun lineTo(x: Float, y: Float) {
        steps += PathStep.LineTo(V(x, y).down())
    }

    /** A Bézier curve to [end], pulled towards [first] and then [second]. */
    fun curveTo(first: V, second: V, end: V) {
        steps += PathStep.CubicTo(first.down(), second.down(), end.down())
    }

    fun close() {
        steps += PathStep.Close
    }

    /** Paints the path so far: stroked, and filled if [fill] and there is an interior color. */
    fun paint(fill: Boolean) {
        if (steps.isNotEmpty()) figures += Figure(steps, stroked, fill && filled)
        steps = ArrayList()
    }

    /** A rectangle or ellipse, its border centered on the edges of its bounds, or a cloud along them. */
    fun box(content: AnnotationContent) {
        val bounds = content.bounds
        val x = bounds.left
        val y = -bounds.bottom
        val w = max(bounds.width, 1f)
        val h = max(bounds.height, 1f)
        val ellipse = content.kind == AnnotationKind.Circle
        if (content.cloudiness > 0f) {
            val cloud = Cloud(this, width, content.cloudiness, filled)
            if (ellipse) {
                cloud.addEllipse(x, y, x + w, y + h)
            } else {
                cloud.addLine(x, y, x, y + h)
                cloud.phase = 0f
                cloud.addLine(x, y + h, x + w, y + h)
                cloud.phase = 0f
                cloud.addLine(x + w, y + h, x + w, y)
                cloud.phase = 0f
                cloud.addLine(x + w, y, x, y)
            }
            cloud.end()
        } else if (ellipse) {
            circle(w / 2, h / 2, x + w / 2, y + h / 2)
        } else {
            moveTo(x, y)
            lineTo(x + w, y)
            lineTo(x + w, y + h)
            lineTo(x, y + h)
            close()
        }
        paint(fill = true)
    }

    fun line(content: AnnotationContent) {
        val segment = content.line ?: return
        val a = segment.start.up()
        val b = segment.end.up()
        moveTo(a.x, a.y)
        lineTo(b.x, b.y)
        paint(fill = false)
        if (a != b) {
            ending(a, b.x - a.x, b.y - a.y, content.lineStart)
            ending(b, a.x - b.x, a.y - b.y, content.lineEnd)
        }
    }

    fun polygon(content: AnnotationContent) {
        val vertices = content.vertices.map { it.up() }
        if (vertices.isEmpty()) return
        val closed = content.kind == AnnotationKind.Polygon
        val ordered = if (clockwise(vertices)) vertices else vertices.asReversed()
        if (closed && content.cloudiness > 0f) {
            val cloud = Cloud(this, width, content.cloudiness, filled)
            for (index in 1 until ordered.size) {
                cloud.addLine(ordered[index - 1].x, ordered[index - 1].y, ordered[index].x, ordered[index].y)
            }
            cloud.addLine(ordered.last().x, ordered.last().y, ordered.first().x, ordered.first().y)
            cloud.end()
        } else {
            ordered.forEachIndexed { index, vertex -> if (index == 0) moveTo(vertex.x, vertex.y) else lineTo(vertex.x, vertex.y) }
            if (closed) close()
        }
        paint(fill = closed)
        if (!closed && vertices.size >= 2) {
            val (first, second) = vertices[0] to vertices[1]
            if (first != second) ending(first, second.x - first.x, second.y - first.y, content.lineStart)
            val (last, before) = vertices[vertices.size - 1] to vertices[vertices.size - 2]
            if (last != before) ending(last, before.x - last.x, before.y - last.y, content.lineEnd)
        }
    }

    /**
     * MuPDF's `polygon_winding`: whether to go round [vertices] in their order rather than backwards, which decides the side
     * a cloud's arcs bulge to. It sums the area across the middle line, as Acrobat seems to.
     */
    private fun clockwise(vertices: List<V>): Boolean {
        val middle = vertices.sumOf { it.y.toDouble() }.toFloat() / vertices.size
        val left = vertices.minOf { it.x }
        var area = 0f
        for (index in 1 until vertices.size) {
            val q = vertices[index - 1]
            val r = vertices[index]
            // The line crosses the middle line: one end above it and the other below.
            if ((r.y - middle) * (middle - q.y) > 0f) {
                val side = if (r.y > middle) 1 else -1
                val x = r.x + (q.x - r.x) * (r.y - middle) / (r.y - q.y)
                area += (x - left) * side
            }
        }
        return area < 0f
    }

    /** The shape a line ends in at [at], the line going on in direction ([dx], [dy]) (`pdf_write_line_cap_appearance`). */
    private fun ending(at: V, dx: Float, dy: Float, ending: LineEnding) {
        val (x, y) = at
        val length = hypot(dx, dy)
        val ux = dx / length
        val uy = dy / length
        val r = max(ENDING_MIN, width * ENDING_SIZE)
        when (ending) {
            LineEnding.None -> return
            LineEnding.Square -> {
                moveTo(x - r, y - r)
                lineTo(x + r, y - r)
                lineTo(x + r, y + r)
                lineTo(x - r, y + r)
                close()
            }
            LineEnding.Circle -> circle(r, r, x, y)
            LineEnding.Diamond -> {
                moveTo(x, y + r)
                lineTo(x + r, y)
                lineTo(x, y - r)
                lineTo(x - r, y)
                close()
            }
            LineEnding.OpenArrow, LineEnding.ClosedArrow -> arrow(at, dx, dy, ending == LineEnding.ClosedArrow)
            LineEnding.ReversedOpenArrow, LineEnding.ReversedClosedArrow ->
                arrow(at, -dx, -dy, ending == LineEnding.ReversedClosedArrow)
            LineEnding.Butt -> {
                moveTo(x - uy * r, y + ux * r)
                lineTo(x + uy * r, y - ux * r)
            }
            LineEnding.Slash -> {
                val slash = max(SLASH_MIN, width * SLASH_SIZE)
                val angle = atan2(dy, dx) - SLASH_ANGLE
                val (vx, vy) = rotate(angle, 0f, slash)
                moveTo(x + vx, y + vy)
                lineTo(x - vx, y - vy)
            }
        }
        paint(fill = ending in CLOSED_ENDINGS)
    }

    private fun arrow(at: V, dx: Float, dy: Float, closed: Boolean) {
        val r = max(1f, width)
        val angle = atan2(dy, dx)
        val a = rotate(angle, ARROW_LENGTH * r, ARROW_HALF_WIDTH * r)
        val b = rotate(angle, ARROW_LENGTH * r, -ARROW_HALF_WIDTH * r)
        moveTo(at.x + a.x, at.y + a.y)
        lineTo(at.x, at.y)
        lineTo(at.x + b.x, at.y + b.y)
        if (closed) close()
    }

    /** MuPDF's `draw_circle`: an ellipse of four Bézier curves, from its top. */
    fun circle(rx: Float, ry: Float, cx: Float, cy: Float) {
        val mx = rx * CIRCLE_MAGIC
        val my = ry * CIRCLE_MAGIC
        moveTo(cx, cy + ry)
        curveTo(V(cx + mx, cy + ry), V(cx + rx, cy + my), V(cx + rx, cy))
        curveTo(V(cx + rx, cy - my), V(cx + mx, cy - ry), V(cx, cy - ry))
        curveTo(V(cx - mx, cy - ry), V(cx - rx, cy - my), V(cx - rx, cy))
        curveTo(V(cx - rx, cy + my), V(cx - mx, cy + ry), V(cx, cy + ry))
    }

    private fun rotate(angle: Float, x: Float, y: Float): V {
        val c = cos(angle)
        val s = sin(angle)
        return V(x * c - y * s, x * s + y * c)
    }
}

/**
 * A border drawn as a cloud, as MuPDF's `start_cloud`, `add_cloud`, `add_cloud_line`, `add_cloud_circle` and `end_cloud`
 * draw it: arcs [radius] wide every [spacing] along the border, with a short tail inward where each meets the next; filled,
 * one path round; not, an arc at a time.
 */
private class Cloud(private val painter: ShapePainter, border: Float, intensity: Float, private val fill: Boolean) {
    private val spacing = intensity * SPACING_PER_INTENSITY + border * SPACING_PER_BORDER
    private val radius = intensity * RADIUS_PER_INTENSITY + border * RADIUS_PER_BORDER
    var phase = 0f

    /** The first two arc centers and the last three: the last ones make each arc, the first ones the last arcs. */
    private val centers = ArrayList<V>(CENTERS_KEPT)
    private var first = true

    init {
        painter.beveled = true
    }

    fun addLine(x0: Float, y0: Float, x1: Float, y1: Float) {
        val dx = x1 - x0
        val dy = y1 - y0
        val total = hypot(dx, dy)
        var used = 0f
        if (phase == 0f) add(x0, y0)
        while (total - used > spacing - phase) {
            used += spacing - phase
            val t = used / total
            add(x0 + dx * t, y0 + dy * t)
            phase = 0f
        }
        phase += total - used
    }

    fun addEllipse(x0: Float, y0: Float, x1: Float, y1: Float) {
        val cx = (x0 + x1) / 2
        val cy = (y0 + y1) / 2
        val rx = (x1 - x0) / 2
        val ry = (y1 - y0) / 2
        val step = -PI.toFloat() * 2 / ELLIPSE_SEGMENTS
        for (i in 1..ELLIPSE_SEGMENTS) {
            addLine(cx + cos((i - 1) * step) * rx, cy + sin((i - 1) * step) * ry, cx + cos(i * step) * rx, cy + sin(i * step) * ry)
        }
    }

    private fun add(x: Float, y: Float) {
        // The first ones, to join the last arcs to at the end, and the last ones.
        if (centers.size == CENTERS_KEPT) {
            val _ = centers.removeAt(FIRST_CENTERS_KEPT)
        }
        centers += V(x, y)
        if (centers.size >= ARC_CENTERS) {
            val (before, center, after) = centers.takeLast(ARC_CENTERS)
            emit(before, center, after)
        }
    }

    /** Joins the last arcs to the first ones. */
    fun end() {
        val c = centers
        when (c.size) {
            0 -> Unit
            1 -> painter.circle(radius, radius, c[0].x, c[0].y)
            2 -> {
                emit(c[0], c[1], c[0])
                emit(c[1], c[0], c[1])
            }
            else -> {
                val n = c.size
                emit(c[n - 2], c[n - 1], c[0])
                emit(c[n - 1], c[0], c[1])
            }
        }
    }

    private fun emit(a: V, b: V, c: V) {
        val th0 = intersect(a, b, 0)
        var th1 = intersect(b, c, 1)
        while (th1 > th0) th1 -= PI.toFloat() * 2
        arc(b, th0, th1, move = first || !fill)
        arcSegment(b, th1, th1 - PI.toFloat() / TAIL_PARTS, move = false)
        if (fill) arcSegment(b, th1 - PI.toFloat() / TAIL_PARTS, th1, move = false)
        first = false
    }

    /** MuPDF's `intersect_cloud`: the angle at which circles round [p0] and [p1] meet, seen from one of them. */
    private fun intersect(p0: V, p1: V, side: Int): Float {
        val dx = p1.x - p0.x
        val dy = p1.y - p0.y
        val d = sqrt(dx * dx + dy * dy)
        if (d >= radius + radius || d <= 0f) return 0f
        val a = d / 2
        val h = sqrt(radius * radius - a * a)
        val x2 = (p0.x + p1.x) / 2
        val y2 = (p0.y + p1.y) / 2
        val x3 = x2 - h * (p1.y - p0.y) / d
        val y3 = y2 + h * (p1.x - p0.x) / d
        return if (side == 0) atan2(y3 - p1.y, x3 - p1.x) else atan2(y3 - p0.y, x3 - p0.x)
    }

    private fun arc(center: V, th0: Float, th1: Float, move: Boolean) {
        val d = th0 - th1
        if (d > PI.toFloat() / QUARTER_TURN_PARTS) {
            arc(center, th0, th0 - d / 2, move)
            arc(center, th0 - d / 2, th1, move = false)
        } else {
            arcSegment(center, th0, th1, move)
        }
    }

    /** MuPDF's `draw_arc_seg`: one Bézier curve along the circle round [center] from angle [th0] to [th1]. */
    private fun arcSegment(center: V, th0: Float, th1: Float, move: Boolean) {
        val (xc, yc) = center
        val x1 = xc + radius * cos(th0)
        val y1 = yc + radius * sin(th0)
        val x4 = xc + radius * cos(th1)
        val y4 = yc + radius * sin(th1)
        val ax = x1 - xc
        val ay = y1 - yc
        val bx = x4 - xc
        val by = y4 - yc
        val q1 = ax * ax + ay * ay
        val q2 = q1 + ax * bx + ay * by
        val k2 = (BEZIER_ARC * (sqrt(2 * q1 * q2) - q2) / (ax * by - ay * bx)).takeIf { it.isFinite() } ?: 0f
        if (move) painter.moveTo(x1, y1)
        painter.curveTo(V(xc + ax - k2 * ay, yc + ay + k2 * ax), V(xc + bx + k2 * by, yc + by - k2 * bx), V(x4, y4))
    }
}

/** MuPDF's constant for a quarter circle as a Bézier curve. */
private const val CIRCLE_MAGIC = 0.551915f

/** Squares, circles and diamonds at the end of a line are 3 times its width across from the middle, at least 3 points. */
private const val ENDING_SIZE = 3f
private const val ENDING_MIN = 3f
private const val SLASH_SIZE = 5f
private const val SLASH_MIN = 5f
private val SLASH_ANGLE = (30 * PI / 180).toFloat()
private const val ARROW_LENGTH = 8.8f
private const val ARROW_HALF_WIDTH = 4.5f
private val CLOSED_ENDINGS = setOf(
    LineEnding.Square,
    LineEnding.Circle,
    LineEnding.Diamond,
    LineEnding.ClosedArrow,
    LineEnding.ReversedClosedArrow,
)

/** A cloud's arcs, as MuPDF measured them from Acrobat. */
private const val SPACING_PER_INTENSITY = 6.666667f
private const val SPACING_PER_BORDER = 0.8333333f
private const val RADIUS_PER_INTENSITY = 4f
private const val RADIUS_PER_BORDER = 0.5f
private const val CENTERS_KEPT = 5
private const val FIRST_CENTERS_KEPT = 2

/** An arc is drawn round a center, between where its neighbors' circles cross it. */
private const val ARC_CENTERS = 3
private const val ELLIPSE_SEGMENTS = 32
private const val TAIL_PARTS = 8f
private const val QUARTER_TURN_PARTS = 4f
private const val BEZIER_ARC = 4f / 3f
