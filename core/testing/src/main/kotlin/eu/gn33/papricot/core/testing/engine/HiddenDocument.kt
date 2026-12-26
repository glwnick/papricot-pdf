// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect

/**
 * The content of `hidden.pdf`, which `tools/fixtures/make_hidden.py` writes: two pages, and in every place a document can hold more
 * than they show, a text that starts with [MARK] and the kind of data it is.
 */
object HiddenDocument {
    const val ASSET: String = "papricot-fixtures/hidden.pdf"

    /** What every hidden text starts with. */
    const val MARK: String = "Secret-"

    /** How much there is of each kind. */
    val FOUND: Map<HiddenData, Int> = mapOf(
        HiddenData.Attachments to 1,
        HiddenData.Layers to 1,
        HiddenData.EarlierVersions to 1,
        HiddenData.Comments to 3,
        HiddenData.Links to 3,
    )

    private const val FIRST_NOTE = 32
    private const val REPLY = 34
    private const val PINNED = 35
    private const val FRAME = 36

    private val NOTE = Rect(400f, 122f, 420f, 142f)

    private fun note(id: Int, text: String, answered: Int? = null) = Annotation(
        AnnotationId(id),
        AnnotationContent(AnnotationKind.Text, NOTE, text = MARK + text, inReplyTo = answered?.let(::AnnotationId)),
    )

    /** A [FakeDocument] with what the contract asks of the file. */
    val fake: FakeDocument = FakeDocument(
        pages = listOf(
            FakePage(
                text = listOf(FakeTextRun("Before after", Rect(72f, 64f, 200f, 86f))),
                links = listOf(
                    Link(Rect(72f, 422f, 200f, 442f), LinkTarget.External("https://example.org/${MARK}links-address")),
                    Link(Rect(220f, 422f, 320f, 442f), LinkTarget.Page(PageIndex(1))),
                ),
                annotations = listOf(
                    note(FIRST_NOTE, "comments-note"),
                    note(REPLY, "comments-reply", FIRST_NOTE),
                    Annotation(AnnotationId(PINNED), AnnotationContent(AnnotationKind.FileAttachment, Rect(400f, 182f, 420f, 202f))),
                    Annotation(AnnotationId(FRAME), AnnotationContent(AnnotationKind.Square, Rect(400f, 262f, 500f, 282f))),
                ),
            ),
            FakePage(
                text = listOf(FakeTextRun("Page two", Rect(72f, 64f, 160f, 86f))),
                links = listOf(Link(Rect(72f, 62f, 160f, 87f), LinkTarget.Page(PageIndex(0)))),
            ),
        ),
        metadata = DocumentMetadata(
            title = "${MARK}details-title",
            author = "${MARK}details-author",
            producer = "${MARK}details-producer",
        ),
        hiddenData = mapOf(
            HiddenData.Scripts to 1,
            HiddenData.Attachments to 1,
            HiddenData.Layers to 1,
            HiddenData.Thumbnails to 1,
            HiddenData.PrivateData to 1,
            HiddenData.EarlierVersions to 1,
        ),
    )
}
