// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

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
import eu.gn33.papricot.core.model.PageLabelRange
import eu.gn33.papricot.core.model.PageLabelStyle
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.WidgetId

/**
 * What `pages.pdf` contains (written by `tools/fixtures/make_pages.py`), so [DocumentPagesContract] can check how an engine
 * changes pages, and the [FakeDocument] twin the fake engine opens.
 *
 * Seven pages, each saying its number in words ([WORDS]) and with a box of its own color ([BOXES]), in a page tree of three
 * levels; the last three have a crop box, and two of those are turned.
 */
object PagesDocument {
    const val ASSET: String = "papricot-fixtures/pages.pdf"

    val WORDS: List<String> = listOf("Page one", "Page two", "Page three", "Page four", "Page five", "Page six", "Page seven")
    val LABELS: List<String> = listOf("i", "ii", "1", "2", "3", "A-1", "A-2")

    /** The box on each page, as it is shown. */
    val BOXES: List<FakeBox> = listOf(
        FakeBox(Rect(50f, 200f, 150f, 300f), 0xFFFF0000.toInt()),
        FakeBox(Rect(50f, 200f, 150f, 300f), 0xFF009900.toInt()),
        FakeBox(Rect(50f, 200f, 150f, 300f), 0xFF0000FF.toInt()),
        FakeBox(Rect(20f, 140f, 60f, 180f), 0xFFFF9900.toInt()),
        FakeBox(Rect(40f, 30f, 80f, 90f), 0xFF9900CC.toInt()),
        FakeBox(Rect(40f, 30f, 80f, 90f), 0xFF009999.toInt()),
        FakeBox(Rect(30f, 120f, 90f, 160f), 0xFF808080.toInt()),
    )

    private val UPRIGHT = PageSize(300f, 400f)
    val SIZES: List<PageSize> =
        listOf(UPRIGHT, UPRIGHT, UPRIGHT, PageSize(200f, 200f), PageSize(200f, 300f), PageSize(200f, 300f), PageSize(300f, 200f))

    /** A checkbox that is on, on the page the field shown on two pages is on as well. */
    const val CHECKBOX: String = "agree"

    /** A text field on the second page alone, and one on the second and the fifth. */
    const val NAME: String = "name"
    const val EMAIL: String = "email"
    const val CITY: String = "address.city"

    private const val NOTE_ID = 61
    private const val SQUARE_ID = 60
    private const val REPLY_ID = 62

    private fun to(index: Int, point: Point? = null) = LinkTarget.Page(PageIndex(index), point)

    private fun text(id: Int, name: String, value: String, bounds: Rect) =
        FormWidget(WidgetId(id), bounds, FieldKind.Text, name, value = value)

    private val ANNOTATIONS = listOf(
        Annotation(
            AnnotationId(SQUARE_ID),
            AnnotationContent(AnnotationKind.Square, Rect(200f, 50f, 250f, 100f), color = 0, interiorColor = 0x80CC80),
        ),
        Annotation(
            AnnotationId(NOTE_ID),
            AnnotationContent(AnnotationKind.Text, Rect(200f, 180f, 220f, 200f), text = "A note", author = "Ann")
        ),
        Annotation(
            AnnotationId(REPLY_ID),
            AnnotationContent(
                AnnotationKind.Text,
                Rect(200f, 180f, 220f, 200f),
                text = "A reply",
                author = "Ben",
                inReplyTo = AnnotationId(NOTE_ID),
            ),
        ),
    )

    @Suppress("MagicNumber") // Object numbers and places of the fields in the file.
    private val WIDGETS = mapOf(
        1 to listOf(
            text(50, NAME, "Ann", Rect(50f, 340f, 150f, 360f)),
            text(52, EMAIL, "ann@example.org", Rect(160f, 340f, 280f, 360f)),
        ),
        4 to listOf(
            text(53, EMAIL, "ann@example.org", Rect(40f, 160f, 60f, 280f)),
            FormWidget(WidgetId(54), Rect(80f, 160f, 100f, 180f), FieldKind.Checkbox, CHECKBOX, value = "Yes", onState = "Yes"),
            text(56, CITY, "Paris", Rect(110f, 160f, 130f, 280f)),
        ),
    )

    private val LINKS = mapOf(
        0 to listOf(
            Link(Rect(50f, 80f, 150f, 100f), to(2, Point(0f, 0f))),
            Link(Rect(50f, 50f, 150f, 70f), to(3)),
        ),
        1 to listOf(Link(Rect(50f, 80f, 150f, 100f), to(5))),
    )

    /** A [FakeDocument] with the same pages, and the same leading to them, as `pages.pdf`. */
    val fake: FakeDocument = FakeDocument(
        pages = WORDS.indices.map { index ->
            FakePage(
                size = SIZES[index],
                boxes = listOf(BOXES[index]),
                text = listOf(FakeTextRun(WORDS[index], Rect(20f, 10f, 100f, 24f))),
                links = LINKS[index].orEmpty(),
                annotations = if (index == 2) ANNOTATIONS else emptyList(),
                widgets = WIDGETS[index].orEmpty(),
            )
        },
        metadata = DocumentMetadata(title = "Pages", author = "Papricot"),
        outline = listOf(
            OutlineItem("First", to(0, Point(0f, 0f)), emptyList()),
            OutlineItem(
                "Part two",
                target = null,
                listOf(OutlineItem("Fourth", to(3), emptyList()), OutlineItem("Fifth", to(4), emptyList())),
            ),
            OutlineItem("Last", to(6), emptyList()),
        ),
        pageLabels = listOf(
            PageLabelRange(PageIndex(0), PageLabelStyle.LowerRoman),
            PageLabelRange(PageIndex(2), PageLabelStyle.Decimal),
            PageLabelRange(PageIndex(5), PageLabelStyle.Decimal, prefix = "A-"),
        ),
    )
}
