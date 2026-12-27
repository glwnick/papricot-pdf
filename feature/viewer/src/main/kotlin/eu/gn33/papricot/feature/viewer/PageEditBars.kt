// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState

/**
 * While Edit [mode] is on over [canvas]: its tool bar, going through the marks for redaction, how text is written when asked for,
 * and back to leave. What came of it is told in [messages].
 */
@Composable
internal fun BoxScope.PageEditControls(mode: PageEditMode, canvas: DocumentCanvasState, messages: SnackbarHostState) {
    var styling by rememberSaveable { mutableStateOf(false) }
    if (mode.isOn) {
        LaunchedEffect(mode) { mode.fonts.load() }
        ToolBar(pageEditTools(mode) { styling = true }, ToolBarPlace.current())
        if (styling && mode.tool == PageEditTool.Text) {
            val style = mode.style
            PageTextStyleSheet(
                PageTextLook(style.color, style.fontSize, style.text),
                mode.fonts,
                onDismiss = { styling = false }
            ) { change ->
                mode.changeStyle { kept ->
                    val look = change(PageTextLook(kept.color, kept.fontSize, kept.text))
                    kept.copy(color = look.color, fontSize = look.size, text = look.style)
                }
            }
        }
        SelectedTextDialogs(mode)
        if (mode.isRedacting) RedactionBar(mode.redaction, canvas)
        RedactionDialogs(mode.redaction, messages)
    }
    PageEditBackHandler(mode)
}

/** Edit [mode]'s tools as the tool bar shows them. */
private fun pageEditTools(mode: PageEditMode, onStyle: () -> Unit) = ToolBarItems(
    count = PageEditTool.entries.size,
    isWriting = mode.texts.draft != null,
    choices = {
        for (tool in PageEditTool.entries) {
            ToolButton(tool.icon, stringResource(tool.label), selected = mode.tool == tool) { mode.tool = tool }
        }
    },
    settings = {
        when {
            mode.tool == PageEditTool.Text -> StyleButton(stringResource(R.string.viewer_page_text_style), mode.style.color, 1f, onStyle)
            mode.tool.redacts -> MoreWaysToMark(mode.redaction)
            else -> NoStyle()
        }
        StylusOnlyButton(mode.stylusOnly, mode::setStylusOnly)
    },
)

/** While asked for: how the text selected is written, and its words. */
@Composable
private fun SelectedTextDialogs(mode: PageEditMode) {
    val select = mode.select
    val content = select.selected.singleOrNull()?.content
    if (select.styling && content != null) {
        PageTextStyleSheet(PageTextLook.of(content), mode.fonts, onDismiss = { select.styling = false }) { change ->
            mode.changeSelected { now ->
                val look = change(PageTextLook.of(now))
                now.copy(color = look.color, fontSize = look.size, textStyle = look.style)
            }
        }
    }
    val text = select.editingText ?: return
    NoteTextDialog(
        title = R.string.viewer_selection_edit_text,
        start = text.content.text,
        save = R.string.viewer_note_save,
        onSave = { written ->
            select.editingText = null
            mode.changeSelected { it.copy(text = written) }
        },
        onDismiss = { select.editingText = null },
    )
}

/** How text on a page looks: in [color] (`0xRRGGBB`), [size] points high, written as [style] says. */
internal data class PageTextLook(val color: Int, val size: Float, val style: PageTextStyle) {
    companion object {
        fun of(content: AnnotationContent) = PageTextLook(content.color ?: 0, content.fontSize, content.textStyle ?: PageTextStyle())
    }
}
