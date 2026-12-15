// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.core.text.BidiFormatter
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.feature.viewer.R

/** Where a page is, as a bar says it: in [full], or in [short] where that does not fit, as at a large font. */
internal class PageCaption(val full: String, val short: String)

/** [pageCaption] and [pageCounterText] of [page] (an index). */
@Composable
@ReadOnlyComposable
internal fun pageCaptions(page: Int, labels: PageLabels): PageCaption =
    PageCaption(pageCaption(page, labels), pageCounterText(page, labels))

/**
 * [caption] on one line: in full, or in short where the full one does not fit, cut only if even that does not. Measured
 * before it is drawn, so a page turned never shows the other first.
 */
@Composable
internal fun PageCaptionText(caption: PageCaption, style: TextStyle, color: Color) {
    BoxWithConstraints {
        val fits = fitsOneLine(caption.full, style, constraints.maxWidth)
        Text(
            if (fits) caption.full else caption.short,
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Whether [text] in [style] fits on one line [width] pixels wide. */
@Composable
internal fun fitsOneLine(text: String, style: TextStyle, width: Int): Boolean {
    val measurer = rememberTextMeasurer()
    return remember(text, style, width, measurer) {
        !measurer.measure(text, style, maxLines = 1, constraints = Constraints(maxWidth = width)).hasVisualOverflow
    }
}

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
