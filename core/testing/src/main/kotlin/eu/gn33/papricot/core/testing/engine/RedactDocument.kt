// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.PendingRedactions
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.WidgetId

/**
 * The content of `redact.pdf`, which `tools/fixtures/make_redact.py` writes: marks on the first three of its four pages, and under
 * them, in every way a page can show something, a text that starts with [MARK]; what lies beside starts with [KEPT].
 */
object RedactDocument {
    const val ASSET: String = "papricot-fixtures/redact.pdf"

    const val MARK: String = "Secret"
    const val KEPT: String = "Kept"

    /** On page 4 a form of page 2 shows this again, without a mark. */
    const val SHARED: String = "Shared-form"

    val PENDING: PendingRedactions = PendingRedactions(marks = 17, pages = 3, titles = 2)

    /** What is left of each page's words. */
    val WORDS: List<Set<String>> = listOf(
        setOf("$KEPT-before", "$KEPT-after", "$KEPT-turned", "$KEPT-scan", "$KEPT-spoken", "$KEPT-named"),
        setOf("$KEPT-page-two", "$KEPT-form", "$KEPT-own", "$KEPT-inner", "$KEPT-itself", "$KEPT-spread"),
        setOf("$KEPT-page-three"),
        setOf("$KEPT-page-four", "$KEPT-form", SHARED),
    )

    /** The drawing on page 3 that goes around the marks, though its bounds hold them. */
    val INK: AnnotationId = AnnotationId(48)

    private const val HEIGHT = 842f
    private const val ADVANCE = 7.2f
    private const val BELOW = 3f
    private const val ABOVE = 9f

    private fun box(left: Float, bottom: Float, right: Float, top: Float) = Rect(left, HEIGHT - top, right, HEIGHT - bottom)

    private fun line(text: String, x: Float, y: Float) = FakeTextRun(text, box(x, y - BELOW, x + text.length * ADVANCE, y + ABOVE))

    private fun mark(id: Int, area: Rect) = Annotation(AnnotationId(id), AnnotationContent(AnnotationKind.Redact, area))

    /** A mark on each word of [lines] that starts with [MARK] or is [SHARED], as many as [count] with others beside anything. */
    private fun marksOn(lines: List<FakeTextRun>, first: Int, count: Int): List<Annotation> {
        val onWords = lines.mapNotNull { run ->
            val begin = listOf(MARK, SHARED).map(run.text::indexOf).filter { it >= 0 }.minOrNull() ?: return@mapNotNull null
            val end = run.text.indexOf(' ', begin).takeIf { it >= 0 } ?: run.text.length
            Rect(run.bounds.left + begin * ADVANCE, run.bounds.top, run.bounds.left + end * ADVANCE, run.bounds.bottom)
        }
        val others = List(count - onWords.size) { place -> Rect(10f, 10f + 20 * place, 20f, 20f + 20 * place) }
        return (onWords + others).mapIndexed { index, area -> mark(first + index, area) }
    }

    private fun widget(id: Int) = FormWidget(
        WidgetId(id),
        box(250f, 500f, 350f, 520f),
        FieldKind.Text,
        "name",
        value = "$MARK-value",
    )

    private val ONE = listOf(
        line("$KEPT-before $MARK-text $KEPT-after", 72f, 780f),
        line("$KEPT-turned $MARK-turned", 72f, 600f),
        line("$KEPT-scan $MARK-scan", 310f, 655f),
        line("$KEPT-spoken $MARK-spoken", 72f, 540f),
        line("$MARK-named $KEPT-named", 72f, 500f),
    )
    private val TWO = listOf("form Shared-form", "own $MARK-own", "inner $MARK-inner", "itself $MARK-itself", "spread $MARK-spread")
        .mapIndexed { index, text -> line("$KEPT-$text", 72f, 710f - 30 * index) } + line("$KEPT-page-two", 72f, 780f)

    /** A [FakeDocument] with what the contract asks of the file. */
    val fake: FakeDocument = FakeDocument(
        pages = listOf(
            FakePage(text = ONE, annotations = marksOn(ONE, first = 70, count = 6)),
            FakePage(text = TWO, annotations = marksOn(TWO, first = 80, count = 7)),
            FakePage(
                text = listOf(line("$KEPT-page-three", 72f, 780f)),
                links = listOf(Link(box(120f, 500f, 220f, 512f), LinkTarget.External("https://example.org/$MARK-address"))),
                annotations = listOf(
                    Annotation(
                        AnnotationId(44),
                        AnnotationContent(AnnotationKind.Text, box(72f, 500f, 92f, 520f), text = "$MARK-note"),
                    ),
                    Annotation(
                        AnnotationId(45),
                        AnnotationContent(
                            AnnotationKind.Text,
                            box(300f, 440f, 320f, 460f),
                            text = "$MARK-reply",
                            inReplyTo = AnnotationId(44),
                        ),
                    ),
                    Annotation(
                        INK,
                        AnnotationContent(
                            AnnotationKind.Ink,
                            box(150f, 400f, 400f, 620f),
                            text = "$KEPT-ink",
                            ink = listOf(listOf(Point(150f, 442f), Point(400f, 442f), Point(400f, 222f))),
                        ),
                    ),
                    mark(90, box(72f, 500f, 92f, 520f)),
                    mark(91, box(120f, 500f, 220f, 512f)),
                    mark(92, box(250f, 500f, 350f, 520f)),
                    mark(93, box(10f, 10f, 20f, 20f)),
                ),
                widgets = listOf(widget(41)),
            ),
            FakePage(
                text = listOf(line("$KEPT-page-four", 72f, 780f), line("$KEPT-form $SHARED", 72f, 710f)),
                widgets = listOf(widget(42)),
            ),
        ),
        outline = listOf(
            OutlineItem("About $MARK-text", LinkTarget.Page(PageIndex(0))),
            OutlineItem("$KEPT-title", LinkTarget.Page(PageIndex(1))),
        ),
        metadata = DocumentMetadata(title = "Report on $MARK-text"),
    )
}
