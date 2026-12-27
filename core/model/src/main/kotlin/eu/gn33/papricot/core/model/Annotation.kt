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

    /**
     * Text added to the page itself (docs/adr/0079-text-on-pages.md): no annotation to a reader, but handled as one until the
     * document is saved, which makes it part of the page.
     */
    PageText,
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

    /**
     * Whether annotations of this kind end their line in shapes such as arrows ([AnnotationContent.lineStart]): lines,
     * connected lines, and text boxes at the point their callout line points to.
     */
    val hasLineEndings: Boolean get() = this == Line || this == PolyLine || this == FreeText

    /** Whether annotations of this kind can draw their border as a cloud ([AnnotationContent.cloudiness]). */
    val canBeCloudy: Boolean get() = this == Square || this == Circle || this == Polygon

    private companion object {
        val BORDERED = setOf(Circle, FreeText, Ink, Line, Polygon, PolyLine, Square)
        val FILLED = setOf(Circle, FreeText, Line, PolyLine, Polygon, Square)
    }
}

/** The icons a note is drawn as on its page, by the names the PDF format gives them (`/Name`). */
enum class NoteIcon {
    Comment,
    Key,
    Note,
    Help,
    NewParagraph,
    Paragraph,
    Insert,
}

/**
 * A status a note is given by a reply that says only that (`/State`): one of review, [None] taking it back, or, for the
 * one who reads it, [Marked] or [Unmarked] (`/StateModel /Marked`). Such a reply is hidden on the page.
 */
enum class NoteState {
    None,
    Accepted,
    Rejected,
    Cancelled,
    Completed,
    Marked,
    Unmarked,
    ;

    /** Whether this status is one of review, which everyone sees, rather than a reader's own mark. */
    val isReview: Boolean get() = this != Marked && this != Unmarked
}

/** A straight line between two points, as a line annotation draws it. */
data class LineSegment(val start: Point, val end: Point)

/** The shapes a line can end in, by the names the PDF format gives them; a reversed arrow points back along the line. */
enum class LineEnding {
    None,
    Square,
    Circle,
    Diamond,
    OpenArrow,
    ClosedArrow,
    Butt,
    ReversedOpenArrow,
    ReversedClosedArrow,
    Slash,
}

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
 * - [lineStart] and [lineEnd]: the shapes the line of kinds that have them ([AnnotationKind.hasLineEndings]) ends in, at
 *   its first point and its last; closed ones are filled with [interiorColor]. A text box's callout line has only a start,
 *   at the point it points to.
 * - [cloudiness]: for kinds that can have one ([AnnotationKind.canBeCloudy]), a border drawn as a cloud, with arcs the
 *   larger the higher it is, from 0 (a plain border) to [MAX_CLOUDINESS].
 * - [outline] for freehand strokes whose width changes along them: closed shapes, in page coordinates, that the engine
 *   fills in the annotation's color and opacity as the way it looks, in place of lines [borderWidth] wide through [ink]
 *   (docs/adr/0040-ink.md). Only for making or changing an annotation: an engine never reports it, as a file keeps it
 *   only as a drawing, and readers that draw the annotation again draw it through [ink].
 *
 * - For a text box ([AnnotationKind.FreeText]): [text] is what it says, in [color] (black for none), [fontSize] points high (0 for
 *   [DEFAULT_FONT_SIZE]), on [interiorColor], in a border [borderWidth] wide in [color]; [callout], when there is one, the
 *   point a line from the box points to, which ends in [lineStart]. An engine fits the box to its text from [bounds]: as
 *   high as its lines from the top, and as wide as its longest line but at most as [bounds], on the side its text starts
 *   (the left, or the right for text that starts right to left), and reports the box without its callout line.
 *
 * - For a note ([AnnotationKind.Text]): [text] is what it says, and [icon] the icon it is drawn as, in [color], at the
 *   top left of [bounds]. A reply ([inReplyTo]) is a note too; one with a [state] gives the note it answers that status
 *   and is hidden on the page. Other kinds have neither.
 *
 * - For text on the page itself ([AnnotationKind.PageText]): [text] in [color] (black for none), [fontSize] points high,
 *   written as [textStyle] says. An engine fits the box to the text as it does a text box's, but keeping the side, or the
 *   middle, its lines stand at. It has no author, no opacity and nothing besides.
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
    val lineStart: LineEnding = LineEnding.None,
    val lineEnd: LineEnding = LineEnding.None,
    val cloudiness: Float = 0f,
    val outline: List<List<Point>> = emptyList(),
    val fontSize: Float = 0f,
    val callout: Point? = null,
    val icon: NoteIcon = NoteIcon.Note,
    val state: NoteState? = null,
    val textStyle: PageTextStyle? = null,
) {
    init {
        require(opacity in 0f..1f) { "Opacity must be in 0..1: $opacity" }
        require(borderWidth.isFinite() && borderWidth >= 0f) { "Border width must not be negative: $borderWidth" }
        require(color == null || color in 0..RGB_MAX) { "Color must be 0xRRGGBB: $color" }
        require(interiorColor == null || interiorColor in 0..RGB_MAX) { "Interior color must be 0xRRGGBB: $interiorColor" }
        require(text.length + author.length <= MAX_TEXT) { "Text and author are longer than $MAX_TEXT characters" }
        require(pointCount <= MAX_POINTS) { "More than $MAX_POINTS points" }
        require(cloudiness in 0f..MAX_CLOUDINESS) { "Cloudiness must be in 0..$MAX_CLOUDINESS: $cloudiness" }
        require(fontSize.isFinite() && fontSize in 0f..MAX_FONT_SIZE) { "Font size must be in 0..$MAX_FONT_SIZE: $fontSize" }
    }

    /** How many points the annotation's shape has. */
    val pointCount: Int
        get() = quads.size * CORNERS_PER_QUAD + ink.sumOf { it.size } + outline.sumOf { it.size } + vertices.size +
            (if (line == null) 0 else 2) + (if (callout == null) 0 else 1)

    /** This content with only what its kind has, and without its [outline]: what an engine reports of it. */
    fun normalized(): AnnotationContent = copy(
        outline = emptyList(),
        interiorColor = interiorColor.takeIf { kind.hasInterior },
        borderWidth = if (kind.hasBorder) borderWidth else 0f,
        quads = if (kind.hasQuads) quads else emptyList(),
        ink = if (kind == AnnotationKind.Ink) ink else emptyList(),
        vertices = if (kind.hasVertices) vertices else emptyList(),
        line = line.takeIf { kind == AnnotationKind.Line },
        lineStart = if (kind.hasLineEndings) lineStart else LineEnding.None,
        lineEnd = if (kind.hasLineEndings) lineEnd else LineEnding.None,
        cloudiness = if (kind.canBeCloudy) cloudiness else 0f,
    ).withTextBoxNormalized().withNoteNormalized().withPageTextNormalized()

    /** A note has its icon, and a reply its status; other kinds have neither. */
    private fun withNoteNormalized(): AnnotationContent = copy(
        icon = if (kind == AnnotationKind.Text) icon else NoteIcon.Note,
        state = state.takeIf { kind == AnnotationKind.Text && inReplyTo != null },
    )

    /**
     * A text box's text has a color, black unless another is given, and a size, [DEFAULT_FONT_SIZE] unless another is;
     * only a callout's line has an end, where it points. Other kinds have none of these.
     */
    private fun withTextBoxNormalized(): AnnotationContent = if (kind == AnnotationKind.FreeText) {
        withTextLook().copy(
            lineStart = if (callout == null) LineEnding.None else lineStart,
            lineEnd = LineEnding.None,
        )
    } else {
        copy(fontSize = if (kind == AnnotationKind.PageText) fontSize else 0f, callout = null)
    }

    private fun withTextLook() = copy(color = color ?: TEXT_BLACK, fontSize = fontSize.takeIf { it > 0f } ?: DEFAULT_FONT_SIZE)

    /** Text on the page is all this says, and has a style; other kinds have none. */
    private fun withPageTextNormalized(): AnnotationContent = if (kind == AnnotationKind.PageText) {
        withTextLook().copy(opacity = 1f, author = "", inReplyTo = null, textStyle = textStyle ?: PageTextStyle())
    } else {
        copy(textStyle = null)
    }

    companion object {
        private const val RGB_MAX = 0xFFFFFF
        private const val TEXT_BLACK = 0x000000
        private const val CORNERS_PER_QUAD = 4

        /**
         * The most characters of text and author together, and the most points, an annotation has. Far more than any app
         * makes; an engine does not report a larger one, which keeps every annotation small enough to pass between
         * processes whole.
         */
        const val MAX_TEXT: Int = 100_000
        const val MAX_POINTS: Int = 50_000

        /** The cloudiest border, as the PDF format sets it. */
        const val MAX_CLOUDINESS: Float = 2f

        /** A text box's text size when none is given, as the PDF format's readers take it, and the largest kept. */
        const val DEFAULT_FONT_SIZE: Float = 12f
        const val MAX_FONT_SIZE: Float = 1_000f
    }
}

/** An annotation in a document: its [content], and when it was made and last changed, if the file says. */
data class Annotation(
    val id: AnnotationId,
    val content: AnnotationContent,
    val created: Instant? = null,
    val modified: Instant? = null,
)
