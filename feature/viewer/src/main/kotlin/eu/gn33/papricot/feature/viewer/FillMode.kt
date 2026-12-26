// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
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
import eu.gn33.papricot.core.model.XfaForm
import eu.gn33.papricot.feature.viewer.canvas.CanvasFields
import eu.gn33.papricot.feature.viewer.canvas.CanvasFilling
import eu.gn33.papricot.feature.viewer.canvas.FieldDraft
import eu.gn33.papricot.feature.viewer.canvas.FieldInUse
import eu.gn33.papricot.feature.viewer.canvas.FieldNames
import eu.gn33.papricot.feature.viewer.canvas.awaitView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * How the reader fills in the form of [document] (docs/adr/0050-fill-mode.md): whether Fill & Sign mode [isOn], and the
 * text field [open], whose value becomes the field's when it closes, as one step undo takes back. A field filled in is
 * drawn as it was written until the page images show the engine's appearance of it. A tap turns a checkbox or radio
 * button, and a choice or date field is [choosing] its value (docs/adr/0051-choices-and-dates.md), each choice a step.
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class FillMode(
    private val document: ShownDocument,
    private val scope: CoroutineScope,
    on: MutableState<Boolean> = mutableStateOf(false),
    signingProgress: SigningProgress = SigningProgress(),
    private val onStart: () -> Unit = {},
) {
    /** Signing by hand, which the mode does too. */
    val signing = FillSigning(document, scope, signingProgress)

    var isOn: Boolean by on
        private set

    /** The text field being filled in. */
    var open: FieldDraft? by mutableStateOf(null)
        internal set

    /** The combo box, list box or date field whose value is being chosen. */
    var choosing: FieldChoice? by mutableStateOf(null)
        internal set

    /** The field the reader is at, open or not: the last one they filled in, or went to (docs/adr/0052-field-navigation.md). */
    var at: FieldAt? by mutableStateOf(null)
        internal set

    /** Whether the keyboard's focus is on the pages, a field on them included, where Tab goes from field to field. */
    var isOnPages: Boolean by mutableStateOf(false)

    /** Fields filled in that the page images do not show yet. */
    internal val pending = mutableStateListOf<FieldDraft>()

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
        choosing = null
        at = null
        signing.dismiss()
        signing.clear()
        isOn = false
    }

    /**
     * Fills in [widget] on [page] as a tap on it does, closing the field open: a text field opens, starting from what it was
     * filled in with last while the page was not read again since; a checkbox or radio button turns; a choice or date
     * field is chosen in; an empty signature field asks for a signature. A field that is none of these does nothing.
     */
    fun open(page: Int, widget: FormWidget) {
        if (!isOn || open?.widget?.id == widget.id) return
        if (!widget.isFillable && !widget.isSignable) return close()
        goTo(FieldAt(page, widget))
        when {
            widget.isSignable -> signing.ask(SigningPlace(page, widget.bounds, widget.id))
            widget.kind == FieldKind.Checkbox || widget.kind == FieldKind.RadioButton ->
                write(page, DocumentEdit.ToggleField(PageIndex(page), widget.id))
            widget.kind == FieldKind.ComboBox || widget.kind == FieldKind.ListBox || widget.isDate -> choosing = FieldChoice(page, widget)
        }
    }

    /**
     * Goes to [field], closing the one open: a text field opens, which filling it in takes; any other is only where the
     * reader is, and turns or is chosen in once they [open] it.
     */
    fun goTo(field: FieldAt) {
        close()
        signing.clear()
        at = field
        val widget = field.widget
        if (widget.kind != FieldKind.Text || widget.isDate) return
        val written = pending.lastOrNull { it.widget.isSameFieldAs(widget) }?.value
        open = FieldDraft(field.page, if (written == null) widget else widget.copy(value = written))
    }

    /** Makes [value] the value of the field being chosen in, a combo box or date field. */
    fun choose(value: String) {
        val choice = choosing ?: return
        if (value != choice.widget.value) write(choice.page, DocumentEdit.FillField(PageIndex(choice.page), choice.widget.id, value))
    }

    /** Makes [values] the ones chosen in the list box being chosen in. */
    fun chooseOptions(values: List<String>) {
        val choice = choosing ?: return
        write(choice.page, DocumentEdit.ChooseOptions(PageIndex(choice.page), choice.widget.id, values))
    }

    /** Stops choosing, leaving the field as it is. */
    fun stopChoosing() {
        choosing = null
    }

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
        write(draft.page, edit) { pending.remove(draft) }
    }

    /**
     * Makes [edit] of a field on [page] at once, in the document's scope, then reads the page's fields again so they show
     * and say their new values; [after] runs once it is written or failed.
     */
    private fun write(page: Int, edit: DocumentEdit.FieldEdit, after: () -> Unit = {}) {
        val cookie = OpenTrace.begin(TRACE_FIELD_FILLED)
        val written = document.file.startEdit(edit)
        scope.launch {
            try {
                try {
                    written.await()
                    document.renderer.awaitView()
                } finally {
                    OpenTrace.end(TRACE_FIELD_FILLED, cookie)
                }
                // Read again now, so the field opens with its new value at once.
                val fields = document.contents.fields
                fields.reload(page, document.changes.pageVersions.of(page))
                at = at?.let { field -> fields.widget(field.page, field.widget.id)?.let { FieldAt(field.page, it) } ?: field }
            } catch (expected: EngineException) {
                // The viewer says so: the engine stopped, and the value goes with the document, or the page is damaged.
            } catch (expected: IllegalArgumentException) {
                // The engine refused it: the field keeps its value.
            } finally {
                after()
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

    /**
     * What the canvas fills fields in with while the mode is on, [label] naming a field without a name of its own; the
     * keyboard's Next runs [onNext].
     */
    fun filling(label: String, onNext: () -> Unit): CanvasFilling? = if (isOn) CanvasFilling(open, pending, label, onNext) else null

    /** The fields over the pages while the mode is on, named for TalkBack as [resources] say. */
    fun fields(resources: Resources): CanvasFields? {
        if (!isOn) return null
        return CanvasFields(
            fields = document.contents.fields,
            version = document.changes.pageVersions::of,
            speech = FieldNames({ FieldSpeech.describe(it, resources) }, { FieldSpeech.stateOf(it, resources) }),
            place = FieldInUse(open?.widget?.id, at?.widget?.id) { isOnPages },
            onField = ::open,
            onFocus = { page, widget -> if (open == null && at?.widget?.id != widget.id) at = FieldAt(page, widget) },
        )
    }
}

/** The pages moved: the field being filled in or chosen in goes with its page, or away with it. */
internal fun FillMode.pagesMoved(pages: MovedPages) {
    for (draft in pending + listOfNotNull(open)) {
        val page = pages.of(draft.page)
        when {
            page != null -> draft.page = page
            draft === open -> open = null
            else -> pending.remove(draft)
        }
    }
    choosing = choosing?.let { choice -> pages.of(choice.page)?.let { choice.copy(page = it) } }
    at = at?.let { field -> pages.of(field.page)?.let { FieldAt(it, field.widget) } }
    signing.pagesMoved(pages)
}

/** How TalkBack names a field and says what it holds. */
internal object FieldSpeech {
    fun describe(widget: FormWidget, resources: Resources): String {
        val name = nameOf(widget, resources)
        val kind = resources.getString(
            when {
                widget.kind == FieldKind.Checkbox -> R.string.viewer_fill_kind_checkbox
                widget.kind == FieldKind.RadioButton -> R.string.viewer_fill_kind_radio
                widget.kind == FieldKind.ComboBox || widget.kind == FieldKind.ListBox -> R.string.viewer_fill_kind_choice
                widget.isDate -> R.string.viewer_fill_kind_date
                widget.kind == FieldKind.Signature -> R.string.viewer_fill_kind_signature
                else -> R.string.viewer_fill_kind_text
            },
        )
        val described = resources.getString(R.string.viewer_fill_described, name, kind)
        return if (widget.flags.required) resources.getString(R.string.viewer_fill_required, described) else described
    }

    /** What a field is called: its label, or the last part of its name in the file, which names what it is in, too. */
    fun nameOf(widget: FormWidget, resources: Resources): String = nameOf(widget.label, widget.name, resources)

    fun nameOf(field: ListedField, resources: Resources): String = nameOf(field.label, field.name, resources)

    private fun nameOf(label: String, name: String, resources: Resources): String =
        label.trim().ifEmpty { shortName(name) }.ifEmpty { resources.getString(R.string.viewer_fields_unnamed) }

    /** "f1_01" for "topmostSubform[0].Page1[0].f1_01[0]", but "child.2" for "form.child.2", which "2" would not tell. */
    fun shortName(name: String): String {
        val parts = name.split('.').map { it.replace(INDEX, "").trim() }.filter { it.isNotEmpty() }
        val last = parts.lastOrNull() ?: return name.trim()
        return if (last.all(Char::isDigit)) parts.takeLast(2).joinToString(".") else last
    }

    /** The index form tools write after a name that others share. */
    private val INDEX = Regex("\\[\\d+]$")

    /**
     * What TalkBack says a field holds: its value, as a choice's options show it, but never a password's; nothing for a
     * button, which says whether it is on.
     */
    fun stateOf(widget: FormWidget, resources: Resources): String? {
        val empty = resources.getString(R.string.viewer_fill_empty)
        return when {
            widget.kind == FieldKind.Checkbox || widget.kind == FieldKind.RadioButton -> null
            widget.kind == FieldKind.ListBox -> widget.chosen.joinToString(", ") { widget.shownOf(it) }.ifEmpty { empty }
            widget.value.isEmpty() -> empty
            widget.flags.password -> resources.getString(R.string.viewer_fill_password_filled)
            else -> widget.shownOf(widget.value)
        }
    }
}

/** The field on [page] whose value is being chosen: [widget], a combo box, a list box or a date field. */
internal data class FieldChoice(val page: Int, val widget: FormWidget)

/** Whether the widget is a date field: a text field whose scripts write dates, in its [FormWidget.datePattern]. */
internal val FormWidget.isDate: Boolean get() = kind == FieldKind.Text && datePattern.isNotEmpty()

/** What the option [value] of a choice shows: its option's text, or the value itself, typed in or not among them. */
internal fun FormWidget.shownOf(value: String): String = options.firstOrNull { it.value == value }?.shown ?: value

/**
 * Fill & Sign mode for [document], on again after the activity is recreated if it was on; [onStart] runs as it starts.
 * The field being filled in is written as the screen goes away (the activity recreated, the viewer left).
 */
@Composable
internal fun rememberFillMode(document: ShownDocument, onStart: () -> Unit = {}): FillMode {
    val scope = rememberCoroutineScope()
    val on = rememberModeOn(document) { editingAllowed }
    val signing = rememberSigningProgress(document)
    val starting by rememberUpdatedState(onStart)
    val mode = remember(document, scope) { FillMode(document, scope, on, signing) { starting() } }
    DisposableEffect(mode) { onDispose(mode::close) }
    return mode
}

/** While Fill & Sign mode is on, Ctrl+Z undoes, Ctrl+Shift+Z or Ctrl+Y redoes, and Delete takes a signature selected away. */
internal fun Modifier.fillKeys(mode: FillMode): Modifier = onPreviewKeyEvent { event ->
    val command = if (mode.isOn) fillCommandOf(event, mode) else null
    if (command != null && event.type == KeyEventType.KeyDown) command()
    command != null
}

/** What [event] does in Fill & Sign [mode]; null if nothing. */
private fun fillCommandOf(event: KeyEvent, mode: FillMode): (() -> Unit)? {
    val redo = event.key == Key.Y || (event.isShiftPressed && event.key == Key.Z)
    val deletes = (event.key == Key.Delete || event.key == Key.Backspace) && mode.open == null && mode.signing.placed.selection != null
    return when {
        deletes -> mode.signing.placed::delete
        !event.isCtrlPressed -> null
        event.key == Key.Z && !event.isShiftPressed -> mode::undo
        redo -> mode::redo
        else -> null
    }
}

/** Back closes the field being filled in or gives up the selection, then leaves Fill & Sign mode, before anything else it would do. */
@Composable
internal fun FillBackHandler(mode: FillMode) {
    BackHandler(enabled = mode.isOn) {
        when {
            mode.open != null -> mode.close()
            mode.signing.drawing -> mode.signing.dismiss()
            mode.signing.placed.selection != null -> mode.signing.clear()
            else -> mode.done()
        }
    }
}

/** The resources fields are named with for TalkBack. */
@Composable
internal fun FillMode.canvasFields(): CanvasFields? = fields(LocalResources.current)

/**
 * Tells the reader once that [document] has a form to fill in, with one action into Fill & Sign [mode]: after the
 * document shows, and gone by itself. Not again when the screen is recreated, nor while the screen is [busy] (an edit
 * mode on, or searching), which takes the notice away as it starts. One that is also an XFA form says that this version
 * of it is the one to fill in, and one that is only that, that it cannot be shown (docs/adr/0054-reset-flatten-xfa.md).
 */
@Composable
internal fun FormNotice(document: ShownDocument, mode: FillMode, messages: SnackbarHostState, busy: () -> Boolean) {
    if (!document.formUntold) return
    val xfa = document.properties.info.xfa
    val message = stringResource(
        when (xfa) {
            XfaForm.None -> R.string.viewer_form_notice
            XfaForm.Static -> R.string.viewer_form_notice_xfa
            XfaForm.Dynamic -> R.string.viewer_form_notice_xfa_only
        },
    )
    val action = if (xfa == XfaForm.Dynamic) null else stringResource(R.string.viewer_form_notice_action)
    LaunchedEffect(document) {
        // What came of checking the signatures comes first, as it says whether to trust what the page shows.
        snapshotFlow { document.renderer.isViewComplete && !document.signaturesUntold }.first { it }
        // Told only once it went: the notice leaves with the composition once told. It goes once the screen is busy.
        val result = messages.showUnlessBusy(message, action, busy)
        document.formUntold = false
        if (result == SnackbarResult.ActionPerformed && !busy()) mode.start()
    }
}

/** Trace section from leaving a field to the page drawn with its new value (docs/adr/0056-form-performance.md). */
internal const val TRACE_FIELD_FILLED = "Papricot.fieldFilled"
