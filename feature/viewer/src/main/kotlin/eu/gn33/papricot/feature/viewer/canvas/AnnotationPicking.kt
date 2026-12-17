// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.InkErasing
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.isInside

/**
 * Which annotations of a page a tap, a lasso or an eraser takes (docs/adr/0044-selecting-and-erasing.md), by what each
 * draws rather than by its bounds: a tap on an empty square's middle, or between the lines of a drawing, takes nothing.
 * Replies to notes, which are shown with their note, are never taken on their own.
 */
internal object AnnotationPicking {
    /** The annotation drawn on top within [reach] points of [point] among [annotations], in the page's order; null if none is. */
    fun at(annotations: List<Annotation>, point: Point, reach: Float): Annotation? =
        annotations.lastOrNull { it.content.inReplyTo == null && AnnotationReach.reaches(it.content, point, reach) }

    /** The annotations whose middle is inside the lasso through [corners], in the page's order. */
    fun inLasso(annotations: List<Annotation>, corners: List<Point>): List<Annotation> {
        if (corners.size < MIN_LASSO_CORNERS) return emptyList()
        return annotations.filter { it.content.inReplyTo == null && isInside(middleOf(it.content.bounds), corners) }
    }

    /** The ink among [annotations] that an eraser along [path] reaching [radius] points touches, in the page's order. */
    fun inkTouched(annotations: List<Annotation>, path: List<Point>, radius: Float): List<Annotation> = annotations.filter {
        val content = it.content
        content.kind == AnnotationKind.Ink && InkErasing.touches(content.ink, path, InkErasing.reachOf(radius, content.borderWidth))
    }

    /** The smallest box around all [contents]; null for none. */
    fun boundsOf(contents: List<AnnotationContent>): Rect? {
        if (contents.isEmpty()) return null
        return Rect(
            contents.minOf { it.bounds.left },
            contents.minOf { it.bounds.top },
            contents.maxOf { it.bounds.right },
            contents.maxOf { it.bounds.bottom },
        )
    }

    private fun middleOf(box: Rect) = Point((box.left + box.right) / 2, (box.top + box.bottom) / 2)

    private const val MIN_LASSO_CORNERS = 3
}
