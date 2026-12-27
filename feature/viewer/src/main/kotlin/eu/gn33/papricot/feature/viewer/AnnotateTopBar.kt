// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import eu.gn33.papricot.core.ui.IncognitoIndicator
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.PageCaption
import eu.gn33.papricot.feature.viewer.canvas.PageCaptionText
import eu.gn33.papricot.feature.viewer.canvas.coversInk
import eu.gn33.papricot.feature.viewer.canvas.fitsOneLine
import eu.gn33.papricot.feature.viewer.canvas.pageCaptions
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of annotate mode's top bar. */
internal const val ANNOTATE_TOP_BAR_TAG: String = "annotate_top_bar"

/** A mode with a top bar of its own, to take back and make again, and to leave it. */
internal interface BarMode {
    /** What to do next; null when it goes without saying. */
    val hint: Int?
    val canUndo: Boolean
    val canRedo: Boolean

    fun undo()

    fun redo()

    /** Back to reading, with what was under way finished. */
    fun done()
}

/**
 * Annotate mode's and Edit mode's top bar, in the place of the reading one and as high: done, the document's [name] and page, undo and
 * redo (docs/adr/0038-annotate-mode.md). While the shape tool draws a shape corner by corner, or the text box tool waits
 * for a place, what to tap next takes the page's place (docs/adr/0041-shapes.md, docs/adr/0042-text-boxes.md).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AnnotateTopBar(mode: BarMode, name: String, page: PageCaption, height: Dp) {
    Column(Modifier.testTag(ANNOTATE_TOP_BAR_TAG).coversInk()) {
        TopAppBar(
            title = {
                val hint = mode.hint
                AnnotateTitle(name, hint?.let { stringResource(it) }, page)
            },
            navigationIcon = { BarButton(UiR.drawable.ic_check_24, stringResource(R.string.viewer_annotate_done), mode::done) },
            actions = {
                IncognitoIndicator()
                BarButton(UiR.drawable.ic_undo_24, stringResource(R.string.viewer_undo), mode::undo, enabled = mode.canUndo)
                BarButton(UiR.drawable.ic_redo_24, stringResource(R.string.viewer_redo), mode::redo, enabled = mode.canRedo)
            },
            expandedHeight = height,
            windowInsets = ViewerBars.insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        )
        HorizontalDivider(thickness = DividerDefaults.Thickness, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/**
 * The document's [name] over its [page], or over the [hint] of what to tap next. A hint too long for its line, as at a
 * large font, takes the name's line too: what to do next matters more then. TalkBack reads each hint as it comes.
 */
@Composable
internal fun AnnotateTitle(name: String, hint: String?, page: PageCaption) = BoxWithConstraints {
    val style = MaterialTheme.typography.bodySmall
    val hintWraps = hint != null && !fitsOneLine(hint, style, constraints.maxWidth)
    Column {
        if (!hintWraps) Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        if (hint == null) {
            PageCaptionText(page, style, color)
        } else {
            Text(
                hint,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = style,
                color = color,
                maxLines = if (hintWraps) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The top bar of [mode] for [document], at the page [canvas] shows. */
@Composable
internal fun AnnotateTopBar(mode: BarMode, document: ShownDocument, canvas: DocumentCanvasState, height: Dp) {
    AnnotateTopBar(mode, document.name, pageCaptions(canvas.currentPage, document.pageLabels), height)
}
