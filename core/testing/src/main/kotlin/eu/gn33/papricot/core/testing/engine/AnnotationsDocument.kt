// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import java.time.Instant

/**
 * What `annotations.pdf` contains (written by `tools/fixtures/make_annotations.py`), so [DocumentEngineContract] can check
 * that an engine reads annotations made by other apps, and the [FakeDocument] twin the fake engine opens.
 *
 * Page 1 (A4): [PAGE_ONE], one annotation of each common kind, without appearance streams; the file also has a link, a
 * pop-up window, an unsigned signature field and a hidden note there, which are not reported. The signature field is the document's
 * one ([SIGNATURE_FIELDS]). Page 2 has its media box away from the origin and holds [PAGE_TWO].
 */
object AnnotationsDocument {
    const val ASSET: String = "papricot-fixtures/annotations.pdf"

    const val DANA: String = "Dana Levi"

    const val SIGNATURE_FIELDS: Int = 1

    /**
     * The file's rectangle is (100, 142) to (250, 242) in page coordinates; the square's 2-point border is drawn inside
     * it, so the square itself, the line its border is centered on, runs 1 point in.
     */
    val SQUARE: Annotation = Annotation(
        id = AnnotationId(10),
        content = AnnotationContent(
            kind = AnnotationKind.Square,
            bounds = Rect(101f, 143f, 249f, 241f),
            color = 0xFF0000,
            interiorColor = 0x0000FF,
            opacity = 0.5f,
            borderWidth = 2f,
            text = "A square",
            author = DANA,
        ),
        created = Instant.parse("2026-11-30T08:00:00Z"),
        modified = Instant.parse("2026-12-01T12:00:00Z"),
    )

    val HIGHLIGHT: Annotation = Annotation(
        id = AnnotationId(11),
        content = AnnotationContent(
            kind = AnnotationKind.Highlight,
            bounds = Rect(72f, 72f, 200f, 92f),
            color = 0xFFFF00,
            borderWidth = 0f,
            author = DANA,
            quads = listOf(Quad.of(Rect(72f, 72f, 200f, 92f))),
        ),
    )

    val INK: Annotation = Annotation(
        id = AnnotationId(12),
        content = AnnotationContent(
            kind = AnnotationKind.Ink,
            bounds = Rect(300f, 342f, 400f, 442f),
            color = 0x008000,
            borderWidth = 3f,
            ink = listOf(listOf(Point(310f, 432f), Point(350f, 352f), Point(390f, 432f))),
        ),
    )

    val NOTE: Annotation = Annotation(
        id = AnnotationId(13),
        content = AnnotationContent(
            kind = AnnotationKind.Text,
            bounds = Rect(450f, 122f, 470f, 142f),
            color = 0xFFCC00,
            borderWidth = 0f,
            text = "A note",
            author = DANA,
            icon = NoteIcon.Comment,
        ),
    )

    /** Answers [NOTE], in Hebrew, in its look. */
    val REPLY: Annotation = Annotation(
        id = AnnotationId(15),
        content = AnnotationContent(
            kind = AnnotationKind.Text,
            bounds = Rect(450f, 122f, 470f, 142f),
            color = 0xFFCC00,
            borderWidth = 0f,
            icon = NoteIcon.Comment,
            text = "Answer: כן",
            author = "Sam",
            inReplyTo = NOTE.id,
        ),
    )

    /** Accepts [NOTE]: a review status, hidden on the page. */
    val STATUS: Annotation = Annotation(
        id = AnnotationId(22),
        content = AnnotationContent(
            kind = AnnotationKind.Text,
            bounds = Rect(450f, 122f, 470f, 142f),
            borderWidth = 0f,
            text = "Accepted set by Sam",
            author = "Sam",
            inReplyTo = NOTE.id,
            state = NoteState.Accepted,
        ),
    )

    val TEXT_BOX: Annotation = Annotation(
        id = AnnotationId(17),
        content = AnnotationContent(
            kind = AnnotationKind.FreeText,
            bounds = Rect(100f, 502f, 300f, 542f),
            color = 0x000000,
            text = "Text box",
            fontSize = 12f,
        ),
    )

    val LINE: Annotation = Annotation(
        id = AnnotationId(18),
        content = AnnotationContent(
            kind = AnnotationKind.Line,
            bounds = Rect(100f, 642f, 300f, 742f),
            color = 0x000000,
            line = LineSegment(Point(110f, 732f), Point(290f, 652f)),
        ),
    )

    val POLYGON: Annotation = Annotation(
        id = AnnotationId(19),
        content = AnnotationContent(
            kind = AnnotationKind.Polygon,
            bounds = Rect(350f, 592f, 500f, 742f),
            color = 0x0000FF,
            vertices = listOf(Point(360f, 732f), Point(490f, 732f), Point(425f, 602f)),
        ),
    )

    /** The annotations of page 1, in the order the file lists them. */
    val PAGE_ONE: List<Annotation> = listOf(SQUARE, HIGHLIGHT, INK, NOTE, REPLY, TEXT_BOX, LINE, POLYGON, STATUS)

    /** The square on page 2, whose media box starts at (100, 100); its 1-point border is drawn inside its rectangle. */
    val PAGE_TWO: List<Annotation> = listOf(
        Annotation(
            id = AnnotationId(20),
            content = AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(100.5f, 42.5f, 199.5f, 141.5f), color = 0x000000),
        ),
    )

    /** A [FakeDocument] with the same content as `annotations.pdf`. */
    val fake: FakeDocument = FakeDocument(
        pages = listOf(FakePage(annotations = PAGE_ONE), FakePage(annotations = PAGE_TWO)),
        signatureCount = SIGNATURE_FIELDS,
        signedCount = 0,
    )
}
