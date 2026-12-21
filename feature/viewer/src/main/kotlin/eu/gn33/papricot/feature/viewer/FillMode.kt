// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.feature.viewer.canvas.CanvasFields
import eu.gn33.papricot.feature.viewer.canvas.CanvasFilling
import eu.gn33.papricot.feature.viewer.canvas.FieldDraft
import eu.gn33.papricot.feature.viewer.canvas.awaitView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * How the reader fills in the form of [document] (docs/adr/0050-fill-mode.md): whether Fill & Sign mode [isOn], and the
 * text field [open], whose value becomes the field's when it closes, as one step undo takes back. A field filled in is
 * drawn as it was written until the page images show the engine's appearance of it.
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class FillMode(
    private val document: ShownDocument,
    private val scope: CoroutineScope,
    on: MutableState<Boolean> = mutableStateOf(false),
    private val onStart: () -> Unit = {},
) {
    var isOn: Boolean by on
        private set

    /** The text field being filled in. */
    var open: FieldDraft? by mutableStateOf(null)
        private set

    /** Fields filled in that the page images do not show yet. */
    private val pending = mutableStateListOf<FieldDraft>()

    /** Whether there is something to take back: a change to the field being filled in, or an edit. */
    val canUndo: Boolean get() = open?.text?.undoState?.canUndo == true || document.changes.editState.canUndo

    val canRedo: Boolean get() = open?.text?.undoState?.canRedo ?: document.changes.editState.canRedo

    /** Turns Fill & Sign mode on, once editing is allowed: a signed document asks first (docs/adr/0036-saving.md). */
    fun start() {
        onStart()
        document.changes.consent.startEditing { isOn = true }
    }

    /** Back to reading, with the field being filled in closed. */
    fun done() {
        close()
        isOn = false
    }

    /**
     * Opens [widget] on [page] to be filled in, closing the one open, as a tap on any other field does; only text fields
     * open here. It starts from what it was filled in with last, while the page was not read again since.
     */
    fun open(page: Int, widget: FormWidget) {
        if (!isOn || open?.widget?.id == widget.id) return
        close()
        if (!opens(widget)) return
        val written = pending.lastOrNull { it.widget.name == widget.name }?.value
        open = FieldDraft(page, if (written == null) widget else widget.copy(value = written))
    }

    /** Whether [widget] is filled in by opening it: a text field that is not read-only. */
    private fun opens(widget: FormWidget): Boolean = widget.kind == FieldKind.Text && widget.isFillable

    /**
     * Closes the field being filled in, its value made the field's if the reader changed it: at once, in the document's
     * scope, so the value is written even when the screen goes away right after (as it closes the field then).
     */
    fun close() {
        val draft = open ?: return
        open = null
        if (!draft.changed) return
        pending.add(draft)
        val edit = DocumentEdit.FillField(PageIndex(draft.page), draft.widget.id, draft.value, isPassword = draft.widget.flags.password)
        val written = document.file.startEdit(edit)
        scope.launch {
            try {
                written.await()
                document.renderer.awaitView()
                // Read again now, so the field opens with its new value at once.
                document.contents.fields.reload(draft.page, document.changes.pageVersions.of(draft.page))
            } catch (expected: EngineException) {
                // The viewer says so: the engine stopped, and the value goes with the document, or the page is damaged.
            } catch (expected: IllegalArgumentException) {
                // The engine refused it: the field keeps its value.
            } finally {
                pending.remove(draft)
            }
        }
    }

    /** Takes back the last change to the field being filled in, or else the last edit, with the field closed. */
    fun undo() {
        val undo = open?.text?.undoState
        if (undo?.canUndo == true) {
            undo.undo()
        } else {
            close()
            change { document.file.undo() }
        }
    }

    /** Makes again what was taken back in the field being filled in, while one is open; else the last edit taken back. */
    fun redo() {
        val undo = open?.text?.undoState
        if (undo != null) {
            if (undo.canRedo) undo.redo()
        } else {
            change { document.file.redo() }
        }
    }

    private fun change(change: suspend () -> Unit) {
        scope.launch {
            try {
                change()
            } catch (expected: EngineException) {
                // The viewer says so: the engine stopped, or the document is damaged.
            } catch (expected: IllegalStateException) {
                // Nothing left to undo or redo: an earlier tap took it already.
            }
        }
    }

    /** What the canvas fills fields in with while the mode is on, [label] naming a field without a name of its own. */
    fun filling(label: String): CanvasFilling? = if (isOn) CanvasFilling(open, pending, label, ::close) else null

    /** The fields over the pages while the mode is on, named for TalkBack as [resources] say. */
    fun fields(resources: Resources): CanvasFields? {
        if (!isOn) return null
        return CanvasFields(
            fields = document.contents.fields,
            version = document.changes.pageVersions::of,
            describe = { describe(it, resources) },
            stateOf = { stateOf(it, resources) },
            open = open?.widget?.id,
            onField = ::open,
        )
    }

    private fun describe(widget: FormWidget, resources: Resources): String {
        val name = widget.label.ifBlank { widget.name }
        val kind = resources.getString(
            when (widget.kind) {
                FieldKind.Checkbox -> R.string.viewer_fill_kind_checkbox
                FieldKind.RadioButton -> R.string.viewer_fill_kind_radio
                FieldKind.ComboBox, FieldKind.ListBox -> R.string.viewer_fill_kind_choice
                else -> R.string.viewer_fill_kind_text
            },
        )
        val described = resources.getString(R.string.viewer_fill_described, name, kind)
        return if (widget.flags.required) resources.getString(R.string.viewer_fill_required, described) else described
    }

    /** What TalkBack says a field holds: its value, but never a password's. */
    private fun stateOf(widget: FormWidget, resources: Resources): String = when {
        widget.value.isEmpty() || (widget.kind == FieldKind.Checkbox && !widget.isOn) -> resources.getString(R.string.viewer_fill_empty)
        widget.flags.password -> resources.getString(R.string.viewer_fill_password_filled)
        else -> widget.value
    }
}

/**
 * Fill & Sign mode for [document], on again after the activity is recreated if it was on; [onStart] runs as it starts.
 * The field being filled in is written as the screen goes away (the activity recreated, the viewer left).
 */
@Composable
internal fun rememberFillMode(document: ShownDocument, onStart: () -> Unit = {}): FillMode {
    val scope = rememberCoroutineScope()
    val on = rememberSaveable(document) { mutableStateOf(false) }
    val starting by rememberUpdatedState(onStart)
    val mode = remember(document, scope) { FillMode(document, scope, on) { starting() } }
    DisposableEffect(mode) { onDispose(mode::close) }
    return mode
}

/** While Fill & Sign mode is on, Ctrl+Z undoes and Ctrl+Shift+Z or Ctrl+Y redoes. */
internal fun Modifier.fillKeys(mode: FillMode): Modifier = onPreviewKeyEvent { event ->
    val redo = event.key == Key.Y || (event.isShiftPressed && event.key == Key.Z)
    val command = when {
        !mode.isOn || !event.isCtrlPressed -> null
        event.key == Key.Z && !event.isShiftPressed -> mode::undo
        redo -> mode::redo
        else -> null
    }
    if (command != null && event.type == KeyEventType.KeyDown) command()
    command != null
}

/** Back closes the field being filled in, then leaves Fill & Sign mode, before anything else it would do. */
@Composable
internal fun FillBackHandler(mode: FillMode) {
    BackHandler(enabled = mode.isOn) { if (mode.open != null) mode.close() else mode.done() }
}

/** The resources fields are named with for TalkBack. */
@Composable
internal fun FillMode.canvasFields(): CanvasFields? = fields(LocalResources.current)

/**
 * Tells the reader once that [document] has a form to fill in, with one action into Fill & Sign [mode]: after the
 * document shows, and gone by itself. Not again when the screen is recreated, nor while the screen is [busy] (an edit
 * mode on, or searching), which takes the notice away as it starts.
 */
@Composable
internal fun FormNotice(document: ShownDocument, mode: FillMode, messages: SnackbarHostState, busy: () -> Boolean) {
    if (!document.formUntold) return
    val message = stringResource(R.string.viewer_form_notice)
    val action = stringResource(R.string.viewer_form_notice_action)
    LaunchedEffect(document) {
        snapshotFlow { document.renderer.isViewComplete }.first { it }
        // Told only once it went: the notice leaves with the composition once told. It goes once the screen is busy.
        val result = if (busy()) {
            null
        } else {
            coroutineScope {
                val busied = launch {
                    snapshotFlow { busy() }.first { it }
                    messages.currentSnackbarData?.dismiss()
                }
                messages.showSnackbar(message, action, withDismissAction = true, SnackbarDuration.Long).also { busied.cancel() }
            }
        }
        document.formUntold = false
        if (result == SnackbarResult.ActionPerformed && !busy()) mode.start()
    }
}
