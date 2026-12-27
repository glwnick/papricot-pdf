// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.settings.ToolStyle
import eu.gn33.papricot.feature.viewer.canvas.CanvasTyping
import eu.gn33.papricot.feature.viewer.canvas.TextBoxDraft
import eu.gn33.papricot.feature.viewer.canvas.TextBoxKind
import eu.gn33.papricot.feature.viewer.canvas.TextBoxPlacing
import eu.gn33.papricot.feature.viewer.canvas.TextBoxStyle
import eu.gn33.papricot.core.ui.R as UiR

/** What the text box tool writes (docs/adr/0042-text-boxes.md), in the style of its [tool], with its [icon] and [label]. */
internal enum class TextBoxTool(val tool: AnnotatingTool, val kind: TextBoxKind, @DrawableRes val icon: Int, @StringRes val label: Int) {
    Box(AnnotatingTool.TextBox, TextBoxKind.Box, UiR.drawable.ic_text_fields_24, R.string.viewer_text_box_box),
    Callout(AnnotatingTool.Callout, TextBoxKind.Callout, UiR.drawable.ic_chat_bubble_24, R.string.viewer_text_box_callout),

    /** Text that becomes part of the page, which Edit mode writes (docs/adr/0079-text-on-pages.md). */
    Page(AnnotatingTool.PageText, TextBoxKind.Page, UiR.drawable.ic_title_24, R.string.viewer_page_text),
    ;

    companion object {
        /** What [tool] writes; a text box for a tool that writes none. */
        fun of(tool: AnnotatingTool): TextBoxTool = entries.firstOrNull { it.tool == tool } ?: Box
    }
}

/** How a tool in this style writes text boxes: a callout's border and line are as wide as its lines, a text box has none. */
internal fun ToolStyle.textBoxStyle(tool: AnnotatingTool): TextBoxStyle = TextBoxStyle(
    color = color,
    opacity = opacity,
    fontSize = fontSize,
    fill = fill,
    borderWidth = if (tool.hasWidth) width else 0f,
    ending = if (tool.hasLineEndings) lineStart else LineEnding.None,
    page = text.takeIf { tool == AnnotatingTool.PageText },
)

/**
 * The text box tool of annotate mode, and the text tool of Edit mode: what it writes ([written]) and in what style, as the
 * [settings] say; the box being written ([draft]), in a right-to-left layout from the right ([rightToLeft]); and the boxes made
 * into annotations through [annotate] that the pages do not show yet ([pending]). Only used on the main thread.
 */
@Stable
internal class AnnotateTextBoxes(
    private val settings: AnnotatingSource,
    private val rightToLeft: () -> Boolean,
    private val written: () -> TextBoxTool = { TextBoxTool.of(settings.now().textBox) },
    private val annotate: (page: Int, content: AnnotationContent, then: () -> Unit) -> Unit,
) : TextBoxPlacing {
    var draft: TextBoxDraft? by mutableStateOf(null)
        private set
    private val pending: MutableList<TextBoxDraft> = mutableStateListOf()

    /** Whether a callout was tapped rather than dragged, so the hint says how. */
    private var calloutTapped by mutableStateOf(false)

    /** What the tool writes now. */
    val textBox: TextBoxTool get() = written()

    private val style: TextBoxStyle get() = settings.now().styleOf(textBox.tool).textBoxStyle(textBox.tool)

    /** Writes [textBox] from now on, once the box being written is finished. */
    fun choose(textBox: TextBoxTool) {
        finish()
        settings.change { it.copy(textBox = textBox.tool) }
    }

    /** Finishes the box being written: made into an annotation if it has text, else let go. */
    override fun finish() {
        val open = draft ?: return
        draft = null
        calloutTapped = false
        open.style = style
        val content = open.content(settings.now().author) ?: return
        pending.add(open)
        annotate(open.page, content) { pending.remove(open) }
    }

    /** The pages moved: the box being written goes with its page, or away with it. */
    fun pagesMoved(pages: MovedPages) {
        val open = draft ?: return
        val page = pages.of(open.page)
        if (page == null) draft = null else open.page = page
    }

    /** The text being written, whose edits undo and redo take back and make again first. */
    val text: TextFieldState? get() = draft?.text

    /** Takes back the last change to the text being written, or else the box itself; false without one. */
    fun undo(): Boolean {
        val open = draft ?: return false
        if (open.text.undoState.canUndo) open.text.undoState.undo() else draft = null
        return true
    }

    /** Makes the text change taken back again; false if there is none. */
    fun redo(): Boolean {
        val undo = draft?.text?.undoState ?: return false
        if (!undo.canRedo) return false
        undo.redo()
        return true
    }

    /** What the canvas writes text boxes with; the box being written is in the tool's style, as it changes. */
    fun typing(): CanvasTyping {
        return CanvasTyping(
            kind = textBox.kind,
            style = style,
            draft = draft,
            pending = pending,
            rightToLeft = rightToLeft(),
            placing = this,
        )
    }

    /** What to do next: where to tap or drag, while no box is being written. */
    @get:StringRes
    val hint: Int?
        get() = when {
            draft != null -> null
            textBox == TextBoxTool.Callout && calloutTapped -> R.string.viewer_text_box_hint_drag
            textBox == TextBoxTool.Callout -> R.string.viewer_text_box_hint_callout
            else -> R.string.viewer_text_box_hint_box
        }

    override fun open(draft: TextBoxDraft) {
        finish()
        this.draft = draft
    }

    override fun tappedCallout() {
        calloutTapped = true
    }
}
