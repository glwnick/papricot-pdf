// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.unit.Dp
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState

/**
 * The modes a document is changed in, one at a time: annotating it (docs/adr/0038-annotate-mode.md) and filling in its
 * form (docs/adr/0050-fill-mode.md).
 */
@Stable
internal class EditModes(val annotate: AnnotateMode, val fill: FillMode) {
    /** Whether one of them is on, which keeps the bars and turns links and text selection off. */
    val isOn: Boolean get() = annotate.isOn || fill.isOn
}

/**
 * The edit modes of [document], annotating as [annotating] says; starting one gives up the [selection]. A document with
 * a form says so through [messages] as it opens, unless an edit mode is on or the reader is [searching].
 */
@Composable
internal fun rememberEditModes(
    document: ShownDocument,
    annotating: AnnotatingSettings,
    selection: SelectionMode,
    messages: SnackbarHostState,
    searching: () -> Boolean,
): EditModes {
    val annotate = rememberAnnotateMode(document, annotating.value, annotating.change, onStart = selection::clear)
    val fill = rememberFillMode(document, onStart = selection::clear)
    FormNotice(document, fill, messages) { annotate.isOn || fill.isOn || searching() }
    return EditModes(annotate, fill)
}

/** What the edit modes show and take besides their top bars: annotate mode's tools, and back in either. */
@Composable
internal fun EditControls(modes: EditModes) {
    AnnotateControls(modes.annotate)
    FillBackHandler(modes.fill)
    FieldChoices(modes.fill)
}

/** The top bar of the mode on: annotate mode's, Fill & Sign mode's, search's, or else the reading one, [reading]. */
@Composable
internal fun ModeTopBar(
    modes: EditModes,
    search: SearchMode,
    document: ShownDocument,
    canvas: DocumentCanvasState,
    height: Dp,
    closeSearch: () -> Unit,
    reading: @Composable () -> Unit,
) {
    when {
        modes.annotate.isOn -> AnnotateTopBar(modes.annotate, document, canvas, height)
        modes.fill.isOn -> FillTopBar(modes.fill, document, canvas, height)
        search.isOpen -> SearchBar(search, height, closeSearch)
        else -> reading()
    }
}
