// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect

/**
 * What `tagged.pdf` contains (written by `tools/fixtures/make_tagged.py`), so [DocumentEngineContract] can check that an
 * engine reads a tagged page in the order of its structure tree, and the [FakeDocument] twin the fake engine opens.
 *
 * One A5 page with the [PARAGRAPHS], one line each, in the tree's order. On the page the second is at the top, the third in
 * the middle and the first at the bottom, and the content stream draws the third, then the first, then the second.
 */
object TaggedDocument {
    const val ASSET: String = "papricot-fixtures/tagged.pdf"

    val PARAGRAPHS: List<String> = listOf("First in the structure tree.", "Second in the structure tree.", "Third in the structure tree.")

    private val tops = listOf(163f, 43f, 103f)

    /** A [FakeDocument] with the same text, in the tree's order. */
    val fake: FakeDocument = FakeDocument(
        listOf(
            FakePage(
                size = PageSize(420f, 595f),
                text = PARAGRAPHS.zip(tops) { text, top -> FakeTextRun(text, Rect(40f, top, 40f + 5.5f * text.length, top + 14f)) },
            ),
        ),
    )
}
