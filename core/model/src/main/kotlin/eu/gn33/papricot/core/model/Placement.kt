// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

/**
 * Moves, and resizes, what lies in the box [from] so that the box becomes [to]: every point keeps its place relative to
 * the box's edges (docs/adr/0044-selecting-and-erasing.md). A box without width or height is moved along that side, not
 * stretched.
 */
data class Placement(val from: Rect, val to: Rect) {
    private val scaleX = if (from.width > 0f) to.width / from.width else 1f
    private val scaleY = if (from.height > 0f) to.height / from.height else 1f

    /** Whether the box changes size, not only place. */
    val resizes: Boolean get() = to.width != from.width || to.height != from.height

    fun map(point: Point): Point = Point(to.left + (point.x - from.left) * scaleX, to.top + (point.y - from.top) * scaleY)

    fun map(rect: Rect): Rect = Rect(
        to.left + (rect.left - from.left) * scaleX,
        to.top + (rect.top - from.top) * scaleY,
        to.left + (rect.right - from.left) * scaleX,
        to.top + (rect.bottom - from.top) * scaleY,
    )

    /** The same move without resizing: what lies at [from]'s top left goes to [to]'s. */
    fun moveOnly(): Placement = Placement(from, Rect(to.left, to.top, to.left + from.width, to.top + from.height))

    companion object {
        /** Moving by [dx] and [dy] points, from anywhere. */
        fun by(dx: Float, dy: Float): Placement = Placement(Rect(0f, 0f, 0f, 0f), Rect(dx, dy, dx, dy))
    }
}

/**
 * Whether annotations of this kind can be moved: all but those that mark text, which belong where their text is, and areas
 * marked for redaction, which belong where they were marked.
 */
val AnnotationKind.canMove: Boolean get() = !hasQuads

/** Whether annotations of this kind can be resized: those that can move, except notes, which are drawn at one size. */
val AnnotationKind.canResize: Boolean get() = canMove && this != AnnotationKind.Text

/**
 * This content moved, and resized, by [placement]: its bounds and every point it is drawn through (ink, its outline,
 * vertices, line, callout). Widths and sizes of text stay as they are. A note is only moved, its top left going where
 * [placement] takes it. Its kind must [canMove].
 */
fun AnnotationContent.placed(placement: Placement): AnnotationContent {
    require(kind.canMove) { "Annotations of kind $kind cannot be moved" }
    val by = if (kind.canResize) placement else placement.moveOnlyAt(bounds)
    return copy(
        bounds = by.map(bounds),
        ink = ink.map { stroke -> stroke.map(by::map) },
        outline = outline.map { shape -> shape.map(by::map) },
        vertices = vertices.map(by::map),
        line = line?.let { LineSegment(by.map(it.start), by.map(it.end)) },
        callout = callout?.let(by::map),
    )
}

/** Moving what is at [bounds]' top left to where this placement takes that point, without resizing. */
private fun Placement.moveOnlyAt(bounds: Rect): Placement {
    val corner = Point(bounds.left, bounds.top)
    val moved = map(corner)
    return Placement.by(moved.x - corner.x, moved.y - corner.y)
}

/**
 * Whether annotations of this kind can be given another color and opacity: those drawn from what they say, as the app
 * makes them, not stamps, attachments and the like, which are drawn as their app drew them.
 */
val AnnotationKind.canRestyle: Boolean get() = this in RESTYLED

private val RESTYLED = setOf(
    AnnotationKind.Text,
    AnnotationKind.FreeText,
    AnnotationKind.Line,
    AnnotationKind.Square,
    AnnotationKind.Circle,
    AnnotationKind.Polygon,
    AnnotationKind.PolyLine,
    AnnotationKind.Highlight,
    AnnotationKind.Underline,
    AnnotationKind.Squiggly,
    AnnotationKind.StrikeOut,
    AnnotationKind.Ink,
    AnnotationKind.PageText,
)
