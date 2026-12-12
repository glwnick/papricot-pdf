// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.stringResource
import androidx.core.text.BidiFormatter
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.feature.viewer.R

/**
 * Where [page] (an index) is, as the viewer shows it: "Page 4 of 20", or with the document's own label when it has one
 * that is not the page number, "iv (4 of 20)".
 */
@Composable
@ReadOnlyComposable
internal fun pageCaption(page: Int, labels: PageLabels): String {
    val number = page + 1
    val label = ownLabel(page, labels)
    return if (label == null) {
        stringResource(R.string.viewer_page_of, number, labels.pageCount)
    } else {
        // The label keeps its own direction inside a sentence of the other ("A-3" in a right-to-left language).
        stringResource(R.string.viewer_page_label_of, BidiFormatter.getInstance().unicodeWrap(label), number, labels.pageCount)
    }
}

/**
 * The document's own label of [page] (an index) where captions show it: when the document has labels and this one is
 * not just the page number. Null otherwise.
 */
internal fun ownLabel(page: Int, labels: PageLabels): String? {
    if (labels.arePageNumbers) return null
    val label = labels.label(PageIndex(page))
    return label.takeUnless { it.isEmpty() || it == (page + 1).toString() }
}

/** What the document calls [page] (an index), or its number; in a sentence, it keeps its own direction. */
internal fun pageName(page: Int, labels: PageLabels): String =
    labels.label(PageIndex(page)).ifEmpty { (page + 1).toString() }.let(BidiFormatter.getInstance()::unicodeWrap)
