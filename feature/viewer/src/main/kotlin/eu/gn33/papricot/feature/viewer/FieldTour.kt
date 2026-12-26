// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.showField
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Going through the fields of a form in Fill & Sign [mode], from one to the next (docs/adr/0052-field-navigation.md): the
 * field left is written, and the one gone to is scrolled into view on the [canvas]; a text field opens, any other is
 * marked, waiting for a tap or Enter. [canvasFocus] keeps the keyboard's focus on the pages where no field takes it.
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class FieldTour(
    val mode: FillMode,
    private val pages: () -> FormPages,
    private val canvas: DocumentCanvasState,
    private val scope: CoroutineScope,
    private val canvasFocus: FocusRequester,
) {
    /** The first control of the mode's top bar, where Tab goes past the ends of the form. */
    val barFocus: FocusRequester = FocusRequester()

    /** The field no other is after ([End.forward]) or before, as the reader found out. */
    private var end: End? by mutableStateOf(null)
    private var going: Job? = null

    /** Whether the reader went past the last ([forward]) or the first field and is still there. */
    fun isPast(forward: Boolean): Boolean =
        mode.open == null && end?.let { it.forward == forward && it.field == mode.at?.widget?.id } == true

    /** Goes to the field after ([forward]) or before the one the reader is at; [byKey] tells that Tab asked for it. */
    fun go(forward: Boolean, byKey: Boolean = false) {
        val before = going
        // At once where the page is read already, so what is typed next goes to the next field.
        going = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (before?.isActive == true) before.join()
            if (!mode.isOn) return@launch
            val at = mode.at
            val next = when {
                // Back from past an end is the field at that end.
                at != null && isPast(!forward) -> at
                isPast(forward) -> null
                else -> pages().next(at?.page ?: canvas.currentPage, at?.widget?.id, forward)
            }
            if (!mode.isOn) return@launch
            if (next != null) arrive(next) else stop(forward, byKey)
        }
    }

    /** Goes to the field [id] on [page], as from the list of fields. */
    fun goTo(page: Int, id: WidgetId) {
        going?.cancel()
        going = scope.launch { pages().field(page, id)?.let { if (mode.isOn) arrive(it) } }
    }

    private fun arrive(field: FieldAt) {
        end = null
        canvas.showField(field.page, field.widget.bounds)
        mode.goTo(field)
        // A text field takes the focus as it opens; any other leaves the keyboard with nothing to type in.
        if (mode.open == null) focusPages()
    }

    private fun stop(forward: Boolean, byKey: Boolean) {
        mode.close()
        end = End(mode.at?.widget?.id, forward)
        if (byKey) barFocus.requestFocus() else focusPages()
    }

    private fun focusPages() {
        canvasFocus.requestFocus()
    }

    private class End(val field: WidgetId?, val forward: Boolean)
}

/** Going through the fields of [document] in Fill & Sign [mode], shown on [canvas], which [canvasFocus] focuses. */
@Composable
internal fun rememberFieldTour(
    document: ShownDocument,
    mode: FillMode,
    canvas: DocumentCanvasState,
    canvasFocus: FocusRequester,
): FieldTour {
    val scope = rememberCoroutineScope()
    return remember(document, mode, canvas, scope, canvasFocus) {
        FieldTour(mode, { document.contents.formPages }, canvas, scope, canvasFocus)
    }
}

/**
 * While Fill & Sign mode is on and the keyboard's focus is on the pages, Tab goes to the next field and Shift+Tab to the
 * one before; past the ends of the form, to the bars, where Tab moves the focus as everywhere else.
 */
internal fun Modifier.fieldKeys(tour: FieldTour): Modifier = onPreviewKeyEvent { event ->
    val isTab = event.key == Key.Tab && !event.isCtrlPressed && !event.isAltPressed
    val isForFields = isTab && tour.mode.isOn && tour.mode.isOnPages
    if (isForFields && event.type == KeyEventType.KeyDown) tour.go(forward = !event.isShiftPressed, byKey = true)
    isForFields
}

/** Tells [mode] whether the keyboard's focus is on the pages, which this is around. */
internal fun Modifier.tellsFocus(mode: FillMode): Modifier = onFocusChanged { mode.isOnPages = it.hasFocus }
