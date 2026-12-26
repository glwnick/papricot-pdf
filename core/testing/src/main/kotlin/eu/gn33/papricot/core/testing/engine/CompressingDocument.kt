// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.Rect

/**
 * The content of `compressing.pdf`, which `tools/fixtures/make_compressing.py` writes: a page of text in fonts that are in the
 * file whole, a page of pictures with far more pixels than they need, and a page that is a scan in two colors.
 */
object CompressingDocument {
    const val ASSET: String = "papricot-fixtures/compressing.pdf"

    const val PAGE_COUNT: Int = 3

    /** The page that is a scan in two colors. */
    const val SCAN: Int = 2

    /** Where the drawing is on the second page, whose colors stand for others or for nothing. */
    val DRAWING: Rect = Rect(307f, 517.2f, 393.4f, 582f)

    /** A [FakeDocument] with what the contract asks of the file. */
    val fake: FakeDocument = FakeDocument(
        pages = listOf(
            FakePage(
                text = listOf(
                    FakeTextRun("Simple text 123", Rect(72f, 58f, 288f, 86f)),
                    FakeTextRun("Composite text", Rect(72f, 118f, 274f, 146f)),
                ),
            ),
            FakePage(),
            FakePage(),
        ),
    )
}
