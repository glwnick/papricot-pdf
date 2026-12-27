// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Dp
import eu.gn33.papricot.feature.viewer.canvas.CanvasDrawing
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState

/**
 * The modes a document is changed in, one at a time: annotating it (docs/adr/0038-annotate-mode.md), editing what its pages
 * themselves show (docs/adr/0079-text-on-pages.md), filling in its
 * form (docs/adr/0050-fill-mode.md), going through its fields with a [tour] of them, and organizing its pages
 * (docs/adr/0066-organizing-pages.md).
 */
@Stable
internal class EditModes(val annotate: AnnotateMode, val pageEdit: PageEditMode, val tour: FieldTour, val organize: OrganizeMode) {
    val fill: FillMode get() = tour.mode

    /** Whether one of them is on, which keeps the bars and turns links and text selection off. */
    val isOn: Boolean get() = hasToolBar || fill.isOn || organize.isOn

    /** Whether the one on has a tool bar. */
    val hasToolBar: Boolean get() = annotate.isOn || pageEdit.isOn

    fun pagesMoved(pages: MovedPages) {
        annotate.pagesMoved(pages)
        pageEdit.pagesMoved(pages)
        fill.pagesMoved(pages)
    }
}

/**
 * The edit modes of [document] on its [canvas], which [canvasFocus] focuses, annotating as [annotating] says; starting one
 * gives up the [selection]. A document with a form says so through [messages] as it opens, unless an edit mode is on or
 * the reader is [searching].
 */
@Composable
internal fun rememberEditModes(
    document: ShownDocument,
    annotating: AnnotatingSettings,
    selection: SelectionMode,
    canvas: DocumentCanvasState,
    canvasFocus: FocusRequester,
    messages: SnackbarHostState,
    searching: () -> Boolean,
): EditModes {
    val annotate = rememberAnnotateMode(document, annotating.value, annotating.change, onStart = selection::clear)
    val pageEdit = rememberPageEditMode(document, annotating, onStart = selection::clear)
    val fill = rememberFillMode(document, onStart = selection::clear)
    val organize = rememberOrganizeMode(document, messages, onStart = selection::clear)
    FormNotice(document, fill, messages) { annotate.isOn || pageEdit.isOn || fill.isOn || organize.isOn || searching() }
    return EditModes(annotate, pageEdit, rememberFieldTour(document, fill, canvas, canvasFocus), organize)
}

/**
 * Whether a mode of [document] is on, kept as the activity is recreated; [allowed] says what the mode needs. After Android
 * stopped the app, the reader of a signed document has not accepted yet that changing it breaks its signatures, so the
 * mode is off rather than on without doing anything.
 */
@Composable
internal fun rememberModeOn(document: ShownDocument, allowed: SignatureConsent.() -> Boolean): MutableState<Boolean> {
    val on = rememberSaveable(document) { mutableStateOf(false) }
    return remember(on) { on.also { if (!document.changes.consent.allowed()) it.value = false } }
}

/** The keys of the modes drawn over the pages. */
internal fun Modifier.modeKeys(modes: EditModes): Modifier =
    annotateKeys(modes.annotate).pageEditKeys(modes.pageEdit).fillKeys(modes.fill).fieldKeys(modes.tour)

/** What pointers do on the pages in the mode on: draw, select and erase, or in Fill & Sign mode move the signature selected. */
@Composable
internal fun EditModes.drawing(notes: NoteCommands, screens: SigningScreens): CanvasDrawing? {
    if (fill.isOn) {
        return fill.signing.boxDrawing(screens.onDigital)
            ?: fill.signing.drawing { AnnotationMenu(fill.signing.placed) {} }
    }
    return pageEdit.drawing { PageChangesMenu(pageEdit.select) } ?: annotate.drawing(LocalResources.current) {
        AnnotationMenu(annotate.select) { note ->
            notes.notes.ofPages.values.flatten().firstOrNull { it.id == note.id }?.let(notes::open)
        }
    }
}

/**
 * What the edit modes show and take besides their top bars: annotate mode's tools, going through a form's fields and the
 * list of them ([onFieldList]), signing with [screens], and back in either. What came of redacting is told in [messages].
 */
@Composable
internal fun BoxScope.EditControls(
    modes: EditModes,
    canvas: DocumentCanvasState,
    annotating: AnnotatingSettings,
    screens: SigningScreens,
    messages: SnackbarHostState,
    onFieldList: () -> Unit,
) {
    AnnotateControls(modes.annotate)
    PageEditControls(modes.pageEdit, canvas, messages)
    if (modes.fill.signing.drawing) {
        SigningBoxBar(modes.fill.signing, canvas, screens.onDigital)
    } else {
        FieldsBar(modes.tour) {
            modes.fill.close()
            onFieldList()
        }
    }
    FillBackHandler(modes.fill)
    FieldChoices(modes.fill)
    ChooseSignature(modes.fill.signing, annotating, screens)
}

/** The top bar of the mode on: annotate mode's, Edit mode's, Fill & Sign mode's, search's, or else the reading one, [reading]. */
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
        modes.pageEdit.isOn -> AnnotateTopBar(modes.pageEdit, document, canvas, height)
        modes.fill.isOn -> FillTopBar(modes.tour, document, canvas, height)
        // The organizer covers it with its own.
        modes.organize.isOn -> Unit
        search.isOpen -> SearchBar(search, height, closeSearch)
        else -> reading()
    }
}
