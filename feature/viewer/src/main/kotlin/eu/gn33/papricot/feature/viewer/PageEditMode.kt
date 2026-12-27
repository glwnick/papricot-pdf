// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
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
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.settings.ToolStyle
import eu.gn33.papricot.feature.viewer.canvas.AnnotationSelection
import eu.gn33.papricot.feature.viewer.canvas.CanvasDrawing
import eu.gn33.papricot.feature.viewer.canvas.CanvasStamps
import eu.gn33.papricot.feature.viewer.canvas.StrokeStyle
import eu.gn33.papricot.feature.viewer.canvas.awaitView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import eu.gn33.papricot.core.ui.R as UiR

/**
 * The tools of Edit mode: the one that takes hold of what was added before, the one that writes text, and those that mark text
 * and areas for redaction, which has more ways to mark ([redacts]).
 */
internal enum class PageEditTool(@DrawableRes val icon: Int, @StringRes val label: Int, val redacts: Boolean = false) {
    Select(UiR.drawable.ic_arrow_selector_tool_24, R.string.viewer_tool_select),
    Text(UiR.drawable.ic_title_24, R.string.viewer_page_text),
    RedactText(UiR.drawable.ic_ink_marker_24, R.string.viewer_redact_text, redacts = true),
    RedactArea(UiR.drawable.ic_select_24, R.string.viewer_redact_area, redacts = true),
}

/** What Edit mode keeps while the activity is recreated: whether it is [on], its [tool], and what is [asking] about redaction. */
internal class KeptPageEditMode(
    val on: MutableState<Boolean> = mutableStateOf(false),
    val tool: MutableState<PageEditTool> = mutableStateOf(PageEditTool.Text),
    val asking: MutableState<RedactionDialog?> = mutableStateOf(null),
)

/**
 * How the reader changes what the pages of [document] themselves show (docs/adr/0079-text-on-pages.md): whether Edit mode
 * [isOn], and with which [tool]. Text is written as text boxes are, in the style the [settings] keep; until the document is
 * saved it can be selected, moved, changed and deleted, then it is part of its page. What is to be taken out of the pages is
 * marked, looked through and then taken out by its [redaction] (docs/adr/0080-redaction.md).
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class PageEditMode(
    private val document: ShownDocument,
    private val scope: CoroutineScope,
    private val settings: AnnotatingSource,
    kept: KeptPageEditMode = KeptPageEditMode(),
    rightToLeft: () -> Boolean = { false },
    private val onStart: () -> Unit = {},
) : BarMode {
    var isOn: Boolean by kept.on
        private set

    private val chosenTool = kept.tool

    /** The tool in use; choosing another finishes the text being written, and gives the selection up. */
    var tool: PageEditTool
        get() = chosenTool.value
        set(value) {
            if (value != chosenTool.value) finishAll()
            chosenTool.value = value
        }

    /** The text being written, and what was written that the pages do not show yet. */
    val texts = AnnotateTextBoxes(settings, rightToLeft, written = { TextBoxTool.Page }) { page, content, then -> add(page, content, then) }

    /** The text or marks selected, and how they are moved and deleted. */
    val select = AnnotateSelect(document, scope, AnnotateSelect.Takes.PageChanges)

    /** Marking what to take out of the document, and taking it out. */
    val redaction = PageRedaction(document, kept.asking, ::change)

    /** Whether marking for redaction is on, with its bar over the tools. */
    val isRedacting: Boolean get() = isOn && tool.redacts

    /** The fonts the reader added. */
    val fonts: AddedFonts get() = document.changes.fonts

    override val canUndo: Boolean get() = texts.draft != null || document.changes.editState.canUndo
    override val canRedo: Boolean get() = texts.text?.undoState?.canRedo ?: document.changes.editState.canRedo

    override val hint: Int?
        get() = when (tool) {
            PageEditTool.Select -> if (select.selection == null) R.string.viewer_page_select_hint else null
            PageEditTool.Text ->
                if (texts.draft != null && style.text.font is PageFont.Added) R.string.viewer_page_text_stand_in else texts.hint
            PageEditTool.RedactText -> R.string.viewer_redact_text_hint
            PageEditTool.RedactArea -> R.string.viewer_redact_area_hint
        }

    val stylusOnly: Boolean get() = settings.now().stylusOnly

    /** How text is written from now on, the one being written too. */
    val style: ToolStyle get() = settings.now().styleOf(AnnotatingTool.PageText)

    /**
     * Turns Edit mode on, [with] another tool if given, once the pages may change: a signed document asks first
     * (docs/adr/0036-saving.md).
     */
    fun start(with: PageEditTool? = null) {
        onStart()
        document.changes.consent.startChangingPages {
            if (with != null) tool = with
            isOn = true
        }
    }

    override fun done() {
        finishAll()
        isOn = false
    }

    private fun finishAll() {
        texts.finish()
        select.clear()
    }

    fun setStylusOnly(on: Boolean) = settings.change { it.copy(stylusOnly = on) }

    /** Writes in the style [change] makes of the one kept from now on. */
    fun changeStyle(change: (ToolStyle) -> ToolStyle) = settings.change { annotating ->
        annotating.copy(styles = annotating.styles + (AnnotatingTool.PageText to change(annotating.styleOf(AnnotatingTool.PageText))))
    }

    /** Changes how the text selected is written. */
    fun changeSelected(change: (AnnotationContent) -> AnnotationContent) {
        val page = select.selection?.page ?: return
        val size = document.pageSizes.getOrNull(page) ?: return
        select.rewrite { content -> PageTextRoom.of(content, size).let { room -> change(content).copy(bounds = room) } }
    }

    override fun undo() {
        if (!texts.undo()) change { document.file.undo() }
    }

    override fun redo() {
        if (texts.draft == null) {
            change { document.file.redo() }
        } else {
            val _ = texts.redo()
        }
    }

    /** What the canvas does while the mode is on; the text selected shows [menu]. */
    fun drawing(menu: @Composable () -> Unit = {}): CanvasDrawing? {
        if (!isOn) return null
        val tool = when (tool) {
            PageEditTool.Select -> select.selecting(menu = menu)
            PageEditTool.Text -> texts.typing()
            PageEditTool.RedactText -> redaction.marking()
            PageEditTool.RedactArea -> redaction.shaping()
        }
        val stroke = StrokeStyle(style.color, style.width, style.opacity)
        return CanvasDrawing(stroke, stylusOnly, redaction.pending(), onStroke = {}, tool)
    }

    /** The marks for redaction on the pages, for TalkBack and a tap, which selects one; null while the mode is off. */
    fun marksToTap(): CanvasStamps? = if (!isOn) {
        null
    } else {
        redaction.marksToTap { page, mark ->
            tool = PageEditTool.Select
            select.select(AnnotationSelection.of(page, listOf(mark)))
        }
    }

    /** Puts [content] on [page], in the document's scope, so it is made even if the screen goes away at once. */
    private fun add(page: Int, content: AnnotationContent, then: () -> Unit) {
        val made = document.file.startEdit(DocumentEdit.AddAnnotation(PageIndex(page), content))
        change {
            try {
                made.await()
                document.renderer.awaitView()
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
                // The viewer says so: the engine stopped, or the page is damaged.
            } catch (expected: IllegalArgumentException) {
                // The engine refused it: nothing was made.
            } catch (expected: IllegalStateException) {
                // Nothing left to undo or redo: an earlier tap took it already.
            }
        }
    }

    /** The pages moved: what is being written or selected goes with its page. */
    fun pagesMoved(pages: MovedPages) {
        texts.pagesMoved(pages)
        select.pagesMoved(pages)
    }
}

/** Edit mode for [document], on again after the activity is recreated if it was on; [onStart] runs as it starts. */
@Composable
internal fun rememberPageEditMode(
    document: ShownDocument,
    settings: AnnotatingSettings,
    onStart: () -> Unit = {},
): PageEditMode {
    val scope = rememberCoroutineScope()
    val current: Annotating by rememberUpdatedState(settings.value)
    val change by rememberUpdatedState(settings.change)
    val on = rememberModeOn(document) { changingPagesAllowed }
    val tool = rememberSaveable(document) { mutableStateOf(PageEditTool.Text) }
    val asking = rememberSaveable(document) { mutableStateOf<RedactionDialog?>(null) }
    val starting by rememberUpdatedState(onStart)
    val rightToLeft by rememberUpdatedState(LocalLayoutDirection.current == LayoutDirection.Rtl)
    return remember(document, scope) {
        PageEditMode(
            document,
            scope,
            AnnotatingSource({ current }, { change(it) }),
            KeptPageEditMode(on, tool, asking),
            { rightToLeft }
        ) { starting() }
    }
}

/** While Edit mode is on, Ctrl+Z undoes, Ctrl+Shift+Z or Ctrl+Y redoes, and Delete deletes what is selected. */
internal fun Modifier.pageEditKeys(mode: PageEditMode): Modifier = onPreviewKeyEvent { event ->
    val command = if (mode.isOn) commandOf(event, mode) else null
    if (command != null && event.type == KeyEventType.KeyDown) command()
    command != null
}

private fun commandOf(event: KeyEvent, mode: PageEditMode): (() -> Unit)? {
    val redo = event.key == Key.Y || (event.isShiftPressed && event.key == Key.Z)
    return when {
        event.isCtrlPressed && redo -> mode::redo
        event.isCtrlPressed && event.key == Key.Z -> mode::undo
        mode.select.selection != null && (event.key == Key.Delete || event.key == Key.Backspace) -> mode.select::delete
        else -> null
    }
}

/** Back finishes the text being written or gives up the selection, then leaves Edit mode. */
@Composable
internal fun PageEditBackHandler(mode: PageEditMode) {
    BackHandler(enabled = mode.isOn) {
        when {
            mode.texts.draft != null -> mode.texts.finish()
            mode.select.selection != null -> mode.select.clear()
            else -> mode.done()
        }
    }
}
