// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabelRange
import eu.gn33.papricot.core.model.PageLabelStyle
import eu.gn33.papricot.core.model.PageSize

/**
 * What `page-labels.pdf` contains (written by `tools/fixtures/make_page_labels.py`), so [DocumentEngineContract] can
 * check that an engine reads page labels, and the [FakeDocument] twin the fake engine opens.
 *
 * Seven empty A6 pages labeled [LABELS], from a number tree with an intermediate level, an indirect label dictionary
 * and a prefix written in UTF-16.
 */
object PageLabelsDocument {
    const val ASSET: String = "papricot-fixtures/page-labels.pdf"

    val LABELS: List<String> = listOf("Cover", "i", "ii", "1", "2", "3", "Annex Ä-AA")

    /** The ranges as the file lists them. */
    val RANGES: List<PageLabelRange> = listOf(
        PageLabelRange(PageIndex(0), PageLabelStyle.None, prefix = "Cover"),
        PageLabelRange(PageIndex(1), PageLabelStyle.LowerRoman),
        PageLabelRange(PageIndex(3), PageLabelStyle.Decimal),
        PageLabelRange(PageIndex(6), PageLabelStyle.UpperLetters, prefix = "Annex Ä-", start = 27),
    )

    /** A [FakeDocument] with the same pages and labels as `page-labels.pdf`. */
    val fake: FakeDocument = FakeDocument(
        pages = List(LABELS.size) { FakePage(size = PageSize(298f, 420f)) },
        pageLabels = RANGES,
    )
}
