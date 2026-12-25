// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import eu.gn33.papricot.core.ui.IncognitoIndicator
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.pageCaptions
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of Fill & Sign mode's top bar. */
internal const val FILL_TOP_BAR_TAG: String = "fill_top_bar"

/**
 * Fill & Sign mode's top bar, in the place of the reading one and as high, as annotate mode's is: done, the document's
 * name and the page [canvas] shows, signing, undo and redo (docs/adr/0050-fill-mode.md). Tab past the ends of the form, as [tour]
 * goes through it, gets here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FillTopBar(tour: FieldTour, document: ShownDocument, canvas: DocumentCanvasState, height: Dp) {
    val mode = tour.mode
    Column(Modifier.testTag(FILL_TOP_BAR_TAG)) {
        TopAppBar(
            title = { AnnotateTitle(document.name, hint = null, pageCaptions(canvas.currentPage, document.pageLabels)) },
            navigationIcon = {
                val done = stringResource(R.string.viewer_fill_done)
                BarButton(UiR.drawable.ic_check_24, done, mode::done, Modifier.focusRequester(tour.barFocus))
            },
            actions = {
                IncognitoIndicator()
                BarButton(UiR.drawable.ic_signature_24, stringResource(R.string.viewer_sign), onClick = {
                    mode.close()
                    mode.signing.ask(canvas)
                })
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
