// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.settings.ToolStyle
import eu.gn33.papricot.feature.viewer.canvas.CanvasDrawing
import eu.gn33.papricot.feature.viewer.canvas.CanvasMarking
import eu.gn33.papricot.feature.viewer.canvas.CanvasTool
import eu.gn33.papricot.feature.viewer.canvas.InkLayer
import eu.gn33.papricot.feature.viewer.canvas.MarkedText
import eu.gn33.papricot.feature.viewer.canvas.PendingDrawings
import eu.gn33.papricot.feature.viewer.canvas.PlacedNote
import eu.gn33.papricot.feature.viewer.canvas.Stroke
import eu.gn33.papricot.feature.viewer.canvas.StrokeStyle
import eu.gn33.papricot.feature.viewer.canvas.awaitView
import eu.gn33.papricot.feature.viewer.canvas.content
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import eu.gn33.papricot.core.ui.R as UiR

/**
 * The tools of annotate mode, with their [icon] and [label]: the one that selects annotations and the eraser
 * (docs/adr/0044-selecting-and-erasing.md), those that draw, the one that marks text, as the settings' text mark says
 * (docs/adr/0039-text-markup.md), the one that draws shapes, as the settings' shape says, whose icon is that shape's
 * (docs/adr/0041-shapes.md), the one that writes text boxes, as the settings' text box says (docs/adr/0042-text-boxes.md),
 * and the one that leaves notes (docs/adr/0043-notes.md).
 */
internal enum class AnnotateTool(@DrawableRes private val icon: Int, @StringRes val label: Int) {
    Select(UiR.drawable.ic_arrow_selector_tool_24, R.string.viewer_tool_select),
    Pen(UiR.drawable.ic_ink_pen_24, R.string.viewer_tool_pen),
    Highlighter(UiR.drawable.ic_ink_highlighter_24, R.string.viewer_tool_highlighter),
    Eraser(UiR.drawable.ic_ink_eraser_24, R.string.viewer_tool_eraser),
    Text(UiR.drawable.ic_format_ink_highlighter_24, R.string.viewer_tool_text),
    Shape(UiR.drawable.ic_rectangle_24, R.string.viewer_tool_shapes),
    TextBox(UiR.drawable.ic_text_fields_24, R.string.viewer_tool_text_box),
    Note(UiR.drawable.ic_sticky_note_2_24, R.string.viewer_tool_note),
    Stamp(UiR.drawable.ic_approval_24, R.string.viewer_tool_stamp),
    ;

    /** Whether this tool has a style to choose: all but the select tool. */
    val hasStyle: Boolean get() = this != Select

    /** The tool whose style this one uses, with [annotating]'s settings; the select tool has none, and shows the pen's. */
    fun styleTool(annotating: Annotating): AnnotatingTool = when (this) {
        Select, Pen -> AnnotatingTool.Pen
        Eraser -> AnnotatingTool.Eraser
        Highlighter -> AnnotatingTool.Highlighter
        Text -> annotating.textMark
        Shape -> annotating.shape
        TextBox -> annotating.textBox
        Note -> AnnotatingTool.Note
        Stamp -> AnnotatingTool.Stamp
    }

    /** The icon this tool shows, with [annotating]'s settings. */
    @DrawableRes
    fun iconOf(annotating: Annotating): Int = when (this) {
        Shape -> ShapeTool.of(annotating.shape).icon
        TextBox -> TextBoxTool.of(annotating.textBox).icon
        else -> icon
    }
}

/** What annotate mode keeps while the activity is recreated: whether it is [on], and its [tool]. */
internal class KeptAnnotateMode(
    val on: MutableState<Boolean> = mutableStateOf(false),
    val tool: MutableState<AnnotateTool> = mutableStateOf(AnnotateTool.Pen),
    val noteDraft: MutableState<PlacedNote?> = mutableStateOf(null),
)

/** The annotating settings as they are [now], and how to [change] them. */
internal class AnnotatingSource(val now: () -> Annotating, val change: ((Annotating) -> Annotating) -> Unit)

/**
 * How the reader annotates [document] (docs/adr/0038-annotate-mode.md): whether annotate mode [isOn], with which [tool],
 * drawn in the styles and under the author name the [settings] give, which annotate mode changes too. Strokes become ink
 * annotations, made through the document's file one after the other, and drawn over the pages until the pages show them.
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class AnnotateMode(
    private val document: ShownDocument,
    private val scope: CoroutineScope,
    private val settings: AnnotatingSource,
    kept: KeptAnnotateMode = KeptAnnotateMode(),
    private val rightToLeft: () -> Boolean = { false },
    private val onStart: () -> Unit = {},
) : BarMode {
    var isOn: Boolean by kept.on
        private set

    private val chosenTool = kept.tool

    /** The tool that draws; choosing another finishes the shape being drawn corner by corner, or the text box written. */
    var tool: AnnotateTool
        get() = chosenTool.value
        set(value) {
            if (value != chosenTool.value) finishAll()
            chosenTool.value = value
        }

    /** Where strokes are drawn while they are drawn, kept off what covers the document. */
    val ink = InkLayer()

    /** Strokes and marks made into annotations that the page images do not show yet. */
    private val pending = mutableStateListOf<Stroke>()
    private val pendingMarks = mutableStateListOf<MarkedText>()

    /** The shape tool: what it draws, and the shapes it is making. */
    val shapes = AnnotateShapes(settings) { page, content, then ->
        addAnnotation(DocumentEdit.AddAnnotation(PageIndex(page), content), then)
    }

    /** The text box tool: what it writes, and the boxes it is making. */
    val textBoxes = AnnotateTextBoxes(settings, rightToLeft) { page, content, then ->
        addAnnotation(DocumentEdit.AddAnnotation(PageIndex(page), content), then)
    }

    /** The note tool: the note being written, and the notes it is making. */
    val notes = AnnotateNotes(settings, kept.noteDraft) { page, content, then ->
        addAnnotation(DocumentEdit.AddAnnotation(PageIndex(page), content), then)
    }

    /** The stamp tool: which stamp it places. */
    val stamps = AnnotateStamps(settings, scope, document.pickedStamp) { page, bounds, stamp ->
        addAnnotation(DocumentEdit.AddStamp(PageIndex(page), bounds, stamp, settings.now().author))
    }

    /** The select tool and the eraser: what is selected, and how it and ink are changed. */
    val select = AnnotateSelect(document, scope)

    /**
     * Whether there is something to take back (a text box being written, a shape's corner, or an edit), or something
     * taken back to make again (in the text being written, or an edit).
     */
    override val canUndo: Boolean get() = textBoxes.draft != null || !shapes.draft.isEmpty || document.changes.editState.canUndo
    override val canRedo: Boolean
        get() = textBoxes.text?.undoState?.canRedo ?: document.changes.editState.canRedo

    /** What to tap next, with the shape tool or the text box tool; null when it goes without saying. */
    override val hint: Int?
        get() = when (tool) {
            AnnotateTool.Shape -> shapes.hint
            AnnotateTool.TextBox -> textBoxes.hint
            AnnotateTool.Note -> notes.hint
            AnnotateTool.Stamp -> stamps.hint
            AnnotateTool.Select -> select.hint
            else -> null
        }

    /** Whether only a stylus draws, and fingers scroll and zoom. */
    val stylusOnly: Boolean get() = settings.now().stylusOnly

    /** The annotating settings now. */
    val annotating: Annotating get() = settings.now()

    /** How the current tool draws. */
    val style: ToolStyle get() = settings.now().run { styleOf(tool.styleTool(this)) }

    /** The mark the text tool makes. */
    val textMark: TextMark get() = TextMark.of(settings.now().textMark)

    /** Turns annotate mode on, once editing is allowed: a signed document asks first (docs/adr/0036-saving.md). */
    fun start() {
        onStart()
        document.changes.consent.startEditing { isOn = true }
    }

    /** Back to reading, with the shape being drawn and the text box written finished. */
    override fun done() {
        finishAll()
        isOn = false
    }

    private fun finishAll() {
        shapes.finish()
        textBoxes.finish()
        notes.cancel()
        select.clear()
    }

    fun setStylusOnly(on: Boolean) = settings.change { it.copy(stylusOnly = on) }

    /**
     * Draws with the current tool in the style [change] makes of its own from now on. Both are read as the settings keep
     * the change, not as they are now: changes made one after the other, a shape chosen and then a style, all stay.
     */
    fun changeStyle(change: (ToolStyle) -> ToolStyle) {
        val tool = tool
        settings.change { annotating ->
            val styleTool = tool.styleTool(annotating)
            annotating.copy(styles = annotating.styles + (styleTool to change(annotating.styleOf(styleTool))))
        }
    }

    /** The text tool makes [mark] from now on. */
    fun setTextMark(mark: TextMark) = settings.change { it.copy(textMark = mark.tool) }

    /** The eraser takes only the part of a stroke it touches from now on if [partly], else whole strokes. */
    fun setErasePartly(partly: Boolean) = settings.change { it.copy(erasePartly = partly) }

    /** Takes back the last change to the text being written, or the last corner of the shape being drawn, or else the last edit. */
    override fun undo() {
        if (!textBoxes.undo() && !shapes.takeBackCorner()) change { document.file.undo() }
    }

    /** Makes again what was taken back in the text being written, while one is; else the last edit taken back. */
    override fun redo() {
        if (textBoxes.draft == null) {
            change { document.file.redo() }
        } else {
            val _ = textBoxes.redo()
        }
    }

    /**
     * What the canvas draws with while annotate mode is on; the select tool's selection shows [menu], and stamps are
     * written as [resources] say.
     */
    fun drawing(resources: Resources, menu: @Composable () -> Unit = {}): CanvasDrawing? {
        if (!isOn) return null
        val style = style.let { StrokeStyle(it.color, it.width, it.opacity, followsPressure = tool == AnnotateTool.Pen) }
        val eraser = settings.now().run { select.erasing(styleOf(AnnotatingTool.Eraser).width, erasePartly) }
        val canvasTool: CanvasTool? = when (tool) {
            AnnotateTool.Pen, AnnotateTool.Highlighter -> null
            AnnotateTool.Select -> select.selecting(menu = menu)
            AnnotateTool.Eraser -> eraser
            AnnotateTool.Text -> CanvasMarking(textMark.kind, style, document.contents.texts, ::mark)
            AnnotateTool.Shape -> shapes.shaping()
            AnnotateTool.TextBox -> textBoxes.typing()
            AnnotateTool.Note -> notes.noting()
            AnnotateTool.Stamp -> stamps.stamping(resources)
        }
        val drawings = PendingDrawings(pending, pendingMarks, shapes.pending)
        return CanvasDrawing(style, stylusOnly, drawings, ::add, canvasTool, CanvasDrawing.Existing(document.contents.notes, eraser))
    }

    /** Makes [stroke] an ink annotation; it stays drawn over its page until the page's images show it. */
    private fun add(stroke: Stroke) {
        if (stroke.shape.line.isEmpty()) return
        pending.add(stroke)
        addAnnotation(DocumentEdit.AddAnnotation(PageIndex(stroke.page), stroke.content(settings.now().author))) { pending.remove(stroke) }
    }

    /** Makes [marked] a markup annotation; it stays drawn over its page until the page's images show it. */
    private fun mark(marked: MarkedText) {
        pendingMarks.add(marked)
        val style = ToolStyle(marked.style.color, marked.style.width, marked.style.opacity)
        val content = markContent(marked.kind, marked.quads, style, settings.now().author)
        addAnnotation(DocumentEdit.AddAnnotation(PageIndex(marked.page), content)) { pendingMarks.remove(marked) }
    }

    /**
     * Makes [edit], which adds an annotation, in the document's scope, so it is made even if the screen goes away at
     * once; once the pages show it, or it is gone with the document, runs [then].
     */
    private fun addAnnotation(edit: DocumentEdit, then: () -> Unit = {}) {
        val made = document.file.startEdit(edit)
        scope.launch {
            try {
                made.await()
                document.renderer.awaitView()
            } catch (expected: EngineException) {
                // The viewer says so: the engine stopped, and the annotation goes with the document, or the page is damaged.
            } catch (expected: IllegalArgumentException) {
                // The engine refused it: nothing was made.
            } finally {
                then()
            }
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
}

/** Annotate mode for [document], on again after the activity is recreated if it was on; [onStart] runs as it starts. */
@Composable
internal fun rememberAnnotateMode(
    document: ShownDocument,
    settings: Annotating,
    changeSettings: ((Annotating) -> Annotating) -> Unit,
    onStart: () -> Unit = {},
): AnnotateMode {
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(settings)
    val change by rememberUpdatedState(changeSettings)
    val on = rememberModeOn(document) { editingAllowed }
    val tool = rememberSaveable(document) { mutableStateOf(AnnotateTool.Pen) }
    val noteDraft = rememberSaveable(document, stateSaver = PlacedNoteSaver.whilePagesStay(document)) { mutableStateOf<PlacedNote?>(null) }
    val starting by rememberUpdatedState(onStart)
    val rightToLeft by rememberUpdatedState(LocalLayoutDirection.current == LayoutDirection.Rtl)
    return remember(document, scope) {
        AnnotateMode(
            document,
            scope,
            AnnotatingSource({ current }, { change(it) }),
            KeptAnnotateMode(on, tool, noteDraft),
            { rightToLeft }
        ) { starting() }
    }
}

/** While annotate mode is on, Ctrl+Z undoes, Ctrl+Shift+Z or Ctrl+Y redoes, and Delete deletes what is selected. */
internal fun Modifier.annotateKeys(mode: AnnotateMode): Modifier = onPreviewKeyEvent { event ->
    val command = if (mode.isOn) annotateCommandOf(event, mode) else null
    if (command != null && event.type == KeyEventType.KeyDown) command()
    command != null
}

/** What [event] does in annotate [mode]; null if nothing. */
private fun annotateCommandOf(event: KeyEvent, mode: AnnotateMode): (() -> Unit)? {
    val redo = event.key == Key.Y || (event.isShiftPressed && event.key == Key.Z)
    return when {
        event.isCtrlPressed && event.key == Key.Z && !event.isShiftPressed -> mode::undo
        event.isCtrlPressed && redo -> mode::redo
        mode.select.selection != null && (event.key == Key.Delete || event.key == Key.Backspace) -> mode.select::delete
        else -> null
    }
}

/** Back leaves annotate mode, before anything else it would do. */
@Composable
internal fun AnnotateBackHandler(mode: AnnotateMode) {
    BackHandler(enabled = mode.isOn, onBack = mode::done)
}

/** The pages moved: what is being written or selected goes with its page; a shape half drawn is let go. */
internal fun AnnotateMode.pagesMoved(pages: MovedPages) {
    shapes.draft.clear()
    textBoxes.pagesMoved(pages)
    notes.pagesMoved(pages)
    select.pagesMoved(pages)
}
