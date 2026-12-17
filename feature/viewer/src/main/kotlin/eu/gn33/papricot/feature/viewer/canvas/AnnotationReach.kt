// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.distanceToLine
import eu.gn33.papricot.core.model.distanceToSegment
import eu.gn33.papricot.core.model.ellipseEdgeDistance
import eu.gn33.papricot.core.model.isInside

/**
 * Whether a point is on what an annotation draws (docs/adr/0044-selecting-and-erasing.md): on its lines and borders, or
 * inside a shape that is filled, not merely within its bounds.
 */
internal object AnnotationReach {
    /** Whether [content] draws within [reach] points of [point]. */
    fun reaches(content: AnnotationContent, point: Point, reach: Float): Boolean {
        val line = reach + content.borderWidth / 2
        return when (content.kind) {
            AnnotationKind.Ink -> content.ink.any { point.distanceToLine(it) <= line }
            AnnotationKind.Line -> content.line?.let { point.distanceToSegment(it.start, it.end) <= line } ?: false
            AnnotationKind.PolyLine -> point.distanceToLine(content.vertices) <= line
            AnnotationKind.Polygon -> nearPolygon(content, point, line)
            AnnotationKind.Square -> nearSquare(content, point, line)
            AnnotationKind.Circle -> nearCircle(content, point, line)
            else -> if (content.kind.hasQuads) nearQuads(content, point, reach) else inside(content.bounds, point, reach)
        }
    }

    /** On a polygon's border, or inside a filled one. */
    private fun nearPolygon(content: AnnotationContent, point: Point, line: Float): Boolean {
        val corners = content.vertices
        return point.distanceToLine(corners + corners.take(1)) <= line || (content.interiorColor != null && isInside(point, corners))
    }

    /** On a circle's border, or inside a filled one. */
    private fun nearCircle(content: AnnotationContent, point: Point, line: Float): Boolean =
        ellipseEdgeDistance(point, content.bounds) <= line || (content.interiorColor != null && insideEllipse(point, content.bounds))

    /** On text marked by [content]'s areas. */
    private fun nearQuads(content: AnnotationContent, point: Point, reach: Float): Boolean = content.quads.any { quad ->
        val corners = listOf(quad.upperLeft, quad.upperRight, quad.lowerRight, quad.lowerLeft)
        isInside(point, corners) || point.distanceToLine(corners + quad.upperLeft) <= reach
    }

    /** On a square's border, or inside a filled one. */
    private fun nearSquare(content: AnnotationContent, point: Point, line: Float): Boolean {
        val box = content.bounds
        if (!inside(box, point, line)) return false
        if (content.interiorColor != null) return true
        val inner = Rect(box.left + line, box.top + line, box.right - line, box.bottom - line)
        return inner.left >= inner.right || inner.top >= inner.bottom || !inside(inner, point, 0f)
    }

    private fun insideEllipse(point: Point, box: Rect): Boolean {
        val rx = box.width / 2
        val ry = box.height / 2
        if (rx <= 0f || ry <= 0f) return false
        val dx = (point.x - box.left - rx) / rx
        val dy = (point.y - box.top - ry) / ry
        return dx * dx + dy * dy <= 1f
    }

    private fun inside(box: Rect, point: Point, reach: Float): Boolean =
        point.x >= box.left - reach && point.x <= box.right + reach && point.y >= box.top - reach && point.y <= box.bottom + reach
}
