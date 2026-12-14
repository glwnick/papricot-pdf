// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import kotlin.math.abs

/** Compares annotations as the session has them with the same annotations read back from a written file. */
internal object WrittenAnnotations {
    /** How far a number may move when MuPDF writes it into the file and reads it back. */
    private const val TOLERANCE = 0.01f

    /** Whether [expected] and [written] are equal but for the rounding of numbers written into the file. */
    fun alike(expected: AnnotationContent, written: AnnotationContent): Boolean =
        expected.sameValues(written) && expected.sameShape(written)

    private fun AnnotationContent.sameValues(other: AnnotationContent): Boolean =
        kind == other.kind && color == other.color && interiorColor == other.interiorColor &&
            text == other.text && author == other.author && inReplyTo == other.inReplyTo &&
            near(opacity, other.opacity) && near(borderWidth, other.borderWidth)

    private fun AnnotationContent.sameShape(other: AnnotationContent): Boolean =
        bounds.isLike(other.bounds) && listsLike(quads, other.quads) { a, b -> a.isLike(b) } &&
            listsLike(ink, other.ink) { a, b -> listsLike(a, b) { p, q -> p.isLike(q) } } &&
            listsLike(vertices, other.vertices) { a, b -> a.isLike(b) } && linesLike(line, other.line)

    private fun <T> listsLike(a: List<T>, b: List<T>, like: (T, T) -> Boolean) = a.size == b.size && a.indices.all { like(a[it], b[it]) }

    private fun linesLike(a: LineSegment?, b: LineSegment?) =
        if (a == null || b == null) a == b else a.start.isLike(b.start) && a.end.isLike(b.end)

    private fun near(a: Float, b: Float) = abs(a - b) <= TOLERANCE

    private fun Point.isLike(other: Point) = near(x, other.x) && near(y, other.y)

    private fun Quad.isLike(other: Quad) =
        upperLeft.isLike(other.upperLeft) && upperRight.isLike(other.upperRight) &&
            lowerLeft.isLike(other.lowerLeft) && lowerRight.isLike(other.lowerRight)

    private fun Rect.isLike(other: Rect) =
        near(left, other.left) && near(top, other.top) && near(right, other.right) && near(bottom, other.bottom)
}
