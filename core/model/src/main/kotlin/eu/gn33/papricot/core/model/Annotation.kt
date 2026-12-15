// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

import java.time.Instant

/**
 * Identifies an annotation within its document for as long as the document is open: the number of the object that holds
 * it in the file. An annotation that an undo brings back has its old id again.
 */
@JvmInline
value class AnnotationId(val value: Int) {
    init {
        require(value > 0) { "An annotation id is a positive object number: $value" }
    }

    override fun toString(): String = "AnnotationId($value)"
}

/**
 * The kinds of annotation a reader sees and works with, by the names the PDF format gives them.
 * Links, form fields and pop-up windows are annotations in the file format too, but not marks a reader makes, so they
 * are never reported as annotations; a kind the app does not know is [Other].
 */
enum class AnnotationKind {
    /** A sticky note. */
    Text,

    /** A text box, with or without a callout line. */
    FreeText,
    Line,

    /** A rectangle. */
    Square,

    /** An ellipse. */
    Circle,
    Polygon,
    PolyLine,
    Highlight,
    Underline,
    Squiggly,
    StrikeOut,
    Stamp,
    Caret,

    /** Freehand drawing. */
    Ink,

    /** An area marked for redaction, not yet applied. */
    Redact,
    FileAttachment,
    Other,
    ;

    /** Whether annotations of this kind mark runs of text through quad points. */
    val marksText: Boolean get() = this == Highlight || this == Underline || this == Squiggly || this == StrikeOut

    /** Whether annotations of this kind have quad points: those that mark text, and areas marked for redaction. */
    val hasQuads: Boolean get() = marksText || this == Redact

    /** Whether annotations of this kind draw a border, whose width the file sets. */
    val hasBorder: Boolean get() = this in BORDERED

    /** Whether annotations of this kind can be filled with an interior color. */
    val hasInterior: Boolean get() = this in FILLED

    /** Whether annotations of this kind are drawn through a list of points ([AnnotationContent.vertices]). */
    val hasVertices: Boolean get() = this == Polygon || this == PolyLine

    private companion object {
        val BORDERED = setOf(Circle, FreeText, Ink, Line, Polygon, PolyLine, Square)
        val FILLED = setOf(Circle, Line, PolyLine, Polygon, Square)
    }
}

/** A straight line between two points, as a line annotation draws it. */
data class LineSegment(val start: Point, val end: Point)

/**
 * What an annotation shows and says. The engine reports it for annotations that are in the document, and takes it to make
 * or change one.
 *
 * - [bounds]: the area the annotation covers on the page. When making one whose shape comes from its points ([quads],
 *   [ink], [vertices], [line]), the engine works the area out itself and reports it back.
 * - [color]: its stroke or text color as opaque RGB (`0xRRGGBB`); null for none. [interiorColor] fills the kinds that
 *   have an interior ([AnnotationKind.hasInterior]); other kinds have none.
 * - [opacity] from 0 (invisible) to 1; [borderWidth] in points, 0 for kinds without a border ([AnnotationKind.hasBorder]).
 * - [text]: what the annotation says (a note's text, a comment on a highlight); [author], as the file names it.
 * - [inReplyTo]: the annotation this one answers, in a thread of comments.
 * - [quads] for kinds that have them ([AnnotationKind.hasQuads]), [ink] for freehand strokes, [vertices] for polygons
 *   and polylines ([AnnotationKind.hasVertices]), [line] for lines; empty or null for every other kind.
 * - [outline] for freehand strokes whose width changes along them: closed shapes, in page coordinates, that the engine
 *   fills in the annotation's color and opacity as the way it looks, in place of lines [borderWidth] wide through [ink]
 *   (docs/adr/0040-ink.md). Only for making or changing an annotation: an engine never reports it, as a file keeps it
 *   only as a drawing, and readers that draw the annotation again draw it through [ink].
 *
 * At most [MAX_TEXT] characters of text and author and [MAX_POINTS] points.
 * An engine reports, and keeps, only what the kind has: a border width or interior color given for a kind without one is
 * dropped.
 */
data class AnnotationContent(
    val kind: AnnotationKind,
    val bounds: Rect,
    val color: Int? = null,
    val interiorColor: Int? = null,
    val opacity: Float = 1f,
    val borderWidth: Float = 1f,
    val text: String = "",
    val author: String = "",
    val inReplyTo: AnnotationId? = null,
    val quads: List<Quad> = emptyList(),
    val ink: List<List<Point>> = emptyList(),
    val vertices: List<Point> = emptyList(),
    val line: LineSegment? = null,
    val outline: List<List<Point>> = emptyList(),
) {
    init {
        require(opacity in 0f..1f) { "Opacity must be in 0..1: $opacity" }
        require(borderWidth.isFinite() && borderWidth >= 0f) { "Border width must not be negative: $borderWidth" }
        require(color == null || color in 0..RGB_MAX) { "Color must be 0xRRGGBB: $color" }
        require(interiorColor == null || interiorColor in 0..RGB_MAX) { "Interior color must be 0xRRGGBB: $interiorColor" }
        require(text.length + author.length <= MAX_TEXT) { "Text and author are longer than $MAX_TEXT characters" }
        require(pointCount <= MAX_POINTS) { "More than $MAX_POINTS points" }
    }

    /** How many points the annotation's shape has. */
    val pointCount: Int
        get() = quads.size * CORNERS_PER_QUAD + ink.sumOf { it.size } + outline.sumOf { it.size } + vertices.size +
            if (line == null) 0 else 2

    /** This content with only what its kind has, and without its [outline]: what an engine reports of it. */
    fun normalized(): AnnotationContent = copy(
        outline = emptyList(),
        interiorColor = interiorColor.takeIf { kind.hasInterior },
        borderWidth = if (kind.hasBorder) borderWidth else 0f,
        quads = if (kind.hasQuads) quads else emptyList(),
        ink = if (kind == AnnotationKind.Ink) ink else emptyList(),
        vertices = if (kind.hasVertices) vertices else emptyList(),
        line = line.takeIf { kind == AnnotationKind.Line },
    )

    companion object {
        private const val RGB_MAX = 0xFFFFFF
        private const val CORNERS_PER_QUAD = 4

        /**
         * The most characters of text and author together, and the most points, an annotation has. Far more than any app
         * makes; an engine does not report a larger one, which keeps every annotation small enough to pass between
         * processes whole.
         */
        const val MAX_TEXT: Int = 100_000
        const val MAX_POINTS: Int = 50_000
    }
}

/** An annotation in a document: its [content], and when it was made and last changed, if the file says. */
data class Annotation(
    val id: AnnotationId,
    val content: AnnotationContent,
    val created: Instant? = null,
    val modified: Instant? = null,
)
