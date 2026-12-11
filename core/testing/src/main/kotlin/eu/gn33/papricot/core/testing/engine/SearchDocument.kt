// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect

/**
 * What `search.pdf` contains (written by `tools/fixtures/make_search.py`), so [DocumentEngineContract] can check how an
 * engine searches, and the [FakeDocument] twin the fake engine opens.
 *
 * Two A5 pages: the first has three paragraphs, [CATS], [CAFES] and [WRAPPED], whose words go on over the ends of its lines;
 * the second has [OTHER_PAGE].
 */
object SearchDocument {
    const val ASSET: String = "papricot-fixtures/search.pdf"

    const val CATS: String = "The cat sat on the mat. Concatenate, said the Cat."
    const val CAFES: String = "A café is not a cafe, and CAFÉ is louder."

    /** The lines of the third paragraph. The fake engine finds only what is within one of them. */
    val WRAPPED: List<String> = listOf("This long word is hyphen-", "ated, and a phrase that", "wraps goes on in the next line.")
    const val OTHER_PAGE: String = "Another page, another cat."

    private fun line(text: String, top: Float) = FakeTextRun(text, Rect(40f, top, 40f + 5.5f * text.length, top + 14f))

    /** A [FakeDocument] with the same text as `search.pdf`. */
    val fake: FakeDocument = FakeDocument(
        listOf(
            FakePage(
                size = PageSize(420f, 595f),
                text = listOf(line(CATS, 43f), line(CAFES, 103f)) + WRAPPED.mapIndexed { index, text -> line(text, 163f + 15f * index) },
            ),
            FakePage(size = PageSize(420f, 595f), text = listOf(line(OTHER_PAGE, 43f))),
        ),
    )
}
