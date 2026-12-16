// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect

/** The shapes the shape tool draws (docs/adr/0041-shapes.md). */
enum class ShapeKind {
    Rectangle,
    Ellipse,
    Line,
    Arrow,
    Polygon,
    Polyline,
    Cloud,
    ;

    /** Whether the shape is drawn by tapping its corners, rather than by dragging from one corner or end to the other. */
    val byCorners: Boolean get() = this == Polygon || this == Polyline || this == Cloud

    /** Whether the shape is closed, so it can be filled, and its corners end where they started. */
    val closed: Boolean get() = this != Line && this != Arrow && this != Polyline

    /** The fewest corners a shape drawn by its corners has. */
    val fewestCorners: Int get() = if (closed) CLOSED_CORNERS else 2

    private companion object {
        const val CLOSED_CORNERS = 3
    }
}

/**
 * How a shape is drawn: its line in [color] (opaque RGB), [width] points wide, with [opacity] from 0 to 1; a closed shape
 * filled with [fill] (null for none), and a line ending in [lineStart] and [lineEnd].
 */
data class ShapeStyle(
    val color: Int,
    val width: Float,
    val opacity: Float,
    val fill: Int? = null,
    val lineStart: LineEnding = LineEnding.None,
    val lineEnd: LineEnding = LineEnding.None,
)

/**
 * A shape on [page] of [kind] through [points] in points from the page's top left: the two corners or ends it was dragged
 * between, or the corners it was drawn through; in [style].
 */
class DrawnShape(val page: Int, val kind: ShapeKind, val points: List<Point>, val style: ShapeStyle) {
    /**
     * The annotation that draws this shape, under [author]: a rectangle (square) or ellipse (circle) annotation whose bounds
     * its border is centered on, a line, a polygon (a cloud is one with a cloudy border) or a polyline. A line's closed
     * endings are filled with its own color. Null for a shape too small to see or with too few corners.
     */
    fun content(author: String): AnnotationContent? {
        val drawn = points.distinct()
        val enough = if (kind.byCorners) drawn.size >= kind.fewestCorners else drawn.size == 2
        if (!enough) return null
        val base = AnnotationContent(
            kind = annotationKind,
            bounds = boundsOf(drawn, style.width),
            color = style.color,
            interiorColor = if (kind.closed) style.fill else style.color,
            opacity = style.opacity,
            borderWidth = style.width,
            author = author,
        )
        return when (kind) {
            ShapeKind.Rectangle, ShapeKind.Ellipse -> boundsOf(drawn, 0f).takeIf { it.width > 0f && it.height > 0f }
                ?.let { base.copy(bounds = it) }
            ShapeKind.Line, ShapeKind.Arrow ->
                base.copy(line = LineSegment(drawn[0], drawn[1]), lineStart = style.lineStart, lineEnd = style.lineEnd)
            ShapeKind.Polyline -> base.copy(vertices = drawn, lineStart = style.lineStart, lineEnd = style.lineEnd)
            ShapeKind.Polygon -> base.copy(vertices = drawn)
            ShapeKind.Cloud -> base.copy(vertices = drawn, cloudiness = CLOUDINESS)
        }
    }

    private val annotationKind: AnnotationKind
        get() = when (kind) {
            ShapeKind.Rectangle -> AnnotationKind.Square
            ShapeKind.Ellipse -> AnnotationKind.Circle
            ShapeKind.Line, ShapeKind.Arrow -> AnnotationKind.Line
            ShapeKind.Polygon, ShapeKind.Cloud -> AnnotationKind.Polygon
            ShapeKind.Polyline -> AnnotationKind.PolyLine
        }

    companion object {
        /** A cloud's arcs, as Acrobat's cloud tool draws them. */
        const val CLOUDINESS: Float = 1f
    }
}

/** The bounds of [points], widened by half of [width]. */
private fun boundsOf(points: List<Point>, width: Float): Rect = strokeBounds(points, width)

/**
 * Drawing shapes (docs/adr/0041-shapes.md): the pointers that draw make shapes of [kind] in [style] on the page they start
 * on. Rectangles, ellipses, lines and arrows are dragged from one corner or end to the other; polygons, polylines and clouds
 * are drawn corner by corner into [draft]. A finished shape goes to [onShape].
 */
@Stable
class CanvasShaping(
    val kind: ShapeKind,
    val style: ShapeStyle,
    val draft: ShapeDraft,
    val onShape: (DrawnShape) -> Unit,
) : CanvasTool

/**
 * A shape being drawn corner by corner, across gestures: the [corners] placed so far on [page], and the one a pointer is
 * [placing]. Annotate mode keeps it, and finishes it as the tool changes.
 */
@Stable
class ShapeDraft {
    var page: Int? by mutableStateOf(null)
        private set
    val corners: MutableList<Point> = mutableStateListOf()
    var placing: Point? by mutableStateOf(null)

    /** Whether no corner is placed. */
    val isEmpty: Boolean get() = corners.isEmpty()

    /** Starts again on [page], with no corners. */
    fun startOn(page: Int) {
        clear()
        this.page = page
    }

    fun clear() {
        page = null
        corners.clear()
        placing = null
    }

    /** The shape drawn so far, with the corner being placed, as [kind] in [style]; null with no corners. */
    fun shape(kind: ShapeKind, style: ShapeStyle): DrawnShape? {
        val on = page ?: return null
        val points = corners + listOfNotNull(placing)
        return if (points.isEmpty()) null else DrawnShape(on, kind, points, style)
    }

    /** Takes the shape drawn so far away, for [onShape] if it has enough corners to be one. */
    fun finish(kind: ShapeKind, style: ShapeStyle, onShape: (DrawnShape) -> Unit) {
        placing = null
        val shape = shape(kind, style)
        clear()
        if (shape?.content("") != null) onShape(shape)
    }
}

/**
 * The shape being dragged, shown until it is finished or given up; on screen, how far a pointer moves before it drags
 * ([slop]) and how close it comes to a corner to be on it ([reach]).
 */
internal class LiveShape {
    var shape: DrawnShape? by mutableStateOf(null)
    var slop = 0f
    var reach = 0f
}
