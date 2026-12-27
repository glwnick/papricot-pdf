// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import eu.gn33.papricot.feature.viewer.canvas.CanvasTap

/**
 * What a tap on the pages does: nothing while annotating or editing pages (it draws, or with a stylus only does nothing), closing the field
 * being filled in, giving up the selection of a signature or of text, showing or hiding the bars ([barsShown],
 * [showBars]), or putting search's keyboard away. The bars stay while a document is changed or searched.
 */
@Composable
internal fun canvasTap(
    modes: EditModes,
    selection: SelectionMode,
    search: SearchMode,
    barsShown: Boolean,
    showBars: (Boolean) -> Unit,
): CanvasTap? {
    val fill = modes.fill
    return when {
        modes.hasToolBar -> null
        fill.open != null -> CanvasTap(stringResource(R.string.viewer_fill_close), CanvasTap.Links.All, fill::close)
        fill.signing.placed.selection != null ->
            CanvasTap(stringResource(R.string.viewer_selection_clear), CanvasTap.Links.All, fill.signing::clear)
        fill.isOn -> null
        selection.isActive -> CanvasTap(stringResource(R.string.viewer_selection_clear), CanvasTap.Links.All, selection::clear)
        !search.isOpen -> CanvasTap(
            stringResource(if (barsShown) R.string.viewer_hide_controls else R.string.viewer_show_controls),
            before = if (barsShown) CanvasTap.Links.None else CanvasTap.Links.Large,
        ) { showBars(!barsShown) }
        search.isTyping -> CanvasTap(stringResource(R.string.viewer_search_hide_keyboard)) { search.leaveField() }
        else -> null
    }
}
