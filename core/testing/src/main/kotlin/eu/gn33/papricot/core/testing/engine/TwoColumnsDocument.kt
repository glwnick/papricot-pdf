// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.Rect

/**
 * What `two-columns.pdf` contains (written by `tools/fixtures/make_two_columns.py`), so [DocumentEngineContract] can
 * check that an engine reports separate text blocks for separate columns, and the [FakeDocument] twin the fake engine
 * opens. One A4 page with two columns of 40 lines of 10-point Helvetica; Poppler finds the text of the columns within
 * [LEFT_COLUMN] and [RIGHT_COLUMN].
 */
object TwoColumnsDocument {
    const val ASSET: String = "papricot-fixtures/two-columns.pdf"

    /**
     * Where the left column's text is, with a little to spare: engines measure lines from the font's ascender (MuPDF from
     * y 51.25, Poppler from 54.8).
     */
    val LEFT_COLUMN: Rect = Rect(55f, 49f, 205f, 535f)

    val RIGHT_COLUMN: Rect = Rect(318f, 49f, 468f, 535f)

    /** The middle of the page: no block of one column reaches across it into the other. */
    const val MIDDLE: Float = 297.5f

    /** A [FakeDocument] with the same columns, each one text run. */
    val fake: FakeDocument = FakeDocument(
        pages = listOf(
            FakePage(
                text = listOf(
                    FakeTextRun("the reader opens a page", Rect(56f, 55f, 203f, 532f)),
                    FakeTextRun("and every column of text", Rect(319f, 55f, 466f, 532f)),
                ),
            ),
        ),
    )
}
