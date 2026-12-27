// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.R as UiR

/**
 * What a mode's tool bar has: a button for each of its [count] tools ([choices]), and after them the current one's style and
 * drawing with a stylus only ([settings]); [isWriting] while text is written with the keyboard.
 */
internal class ToolBarItems(
    val count: Int,
    val isWriting: Boolean,
    val choices: @Composable () -> Unit,
    val settings: @Composable () -> Unit,
)

/** Annotate [mode]'s tools as the tool bar shows them; [onStyle] opens the current one's style. */
internal fun annotateTools(mode: AnnotateMode, onStyle: () -> Unit) = ToolBarItems(
    count = AnnotateTool.entries.size,
    isWriting = mode.textBoxes.draft != null,
    choices = { ToolChoices(mode) },
    settings = { ToolSettings(mode, onStyle) },
)

/** The tool bar's [items], in a row or, [vertical], a column; a divider separates the tools from the rest. */
@Composable
internal fun ToolItems(items: ToolBarItems, vertical: Boolean, gap: Dp = TOOL_GAP) {
    // The tools are one group of choices, for TalkBack.
    if (vertical) {
        Column(Modifier.selectableGroup(), Arrangement.spacedBy(gap)) { items.choices() }
        HorizontalDivider(Modifier.width(DIVIDER_LENGTH))
    } else {
        Row(Modifier.selectableGroup(), Arrangement.spacedBy(gap)) { items.choices() }
        VerticalDivider(Modifier.height(DIVIDER_LENGTH))
    }
    items.settings()
}

/**
 * The tools among [items] in a row that scrolls sideways, spaced so that the last one in view is cut in half: a sign that
 * there are more.
 */
@Composable
internal fun ScrolledTools(items: ToolBarItems, modifier: Modifier) {
    BoxWithConstraints(modifier) {
        val room = maxWidth - BUTTON_SIZE / 2
        val whole = (room / BUTTON_SIZE).toInt().coerceAtLeast(1)
        val gap = (room / whole - BUTTON_SIZE).coerceAtLeast(0.dp)
        Row(
            Modifier
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            items.choices()
        }
    }
}

/** A button for each tool of [mode], the chosen one selected. */
@Composable
private fun ToolChoices(mode: AnnotateMode) {
    for (tool in AnnotateTool.entries) {
        ToolButton(tool.iconOf(mode.annotating), stringResource(tool.label), selected = mode.tool == tool) { mode.tool = tool }
    }
}

/** The current tool's style, which [onStyle] opens, and drawing with a stylus only. */
@Composable
private fun ToolSettings(mode: AnnotateMode, onStyle: () -> Unit) {
    val styleLabel = when (mode.tool) {
        AnnotateTool.Text -> R.string.viewer_tool_style_mark
        AnnotateTool.Shape -> R.string.viewer_tool_style_shape
        AnnotateTool.TextBox -> R.string.viewer_tool_style_text_box
        AnnotateTool.Note -> R.string.viewer_tool_style_note
        AnnotateTool.Eraser -> R.string.viewer_tool_style_eraser
        AnnotateTool.Stamp -> R.string.viewer_tool_style_stamp
        else -> R.string.viewer_tool_style
    }
    when {
        // The select tool has no style: its place keeps the bar from shifting.
        !mode.tool.hasStyle -> NoStyle()
        // The eraser shows white, as paper an eraser leaves.
        mode.tool == AnnotateTool.Eraser -> StyleButton(stringResource(styleLabel), WHITE, 1f, onStyle)
        // A stamp has its own color: the button shows the chosen one's, or the picture it places.
        mode.tool == AnnotateTool.Stamp -> StyleButton(stringResource(styleLabel), onStyle) {
            val picture = mode.stamps.picture?.takeIf { mode.stamps.placesPicture }
            if (picture == null) ColorDot(mode.stamps.chosen.color, 1f, TOOL_SWATCH_SIZE) else PictureDot(picture, TOOL_SWATCH_SIZE)
        }
        else -> StyleButton(stringResource(styleLabel), mode.style.color, mode.style.opacity, onStyle)
    }
    StylusOnlyButton(mode.stylusOnly, mode::setStylusOnly)
}

/** The place of a style button, for a tool without one, so the bar does not shift. */
@Composable
internal fun NoStyle() = Box(Modifier.size(BUTTON_SIZE))

/** Whether only a stylus draws. */
@Composable
internal fun StylusOnlyButton(on: Boolean, onChange: (Boolean) -> Unit) =
    ToggleButton(UiR.drawable.ic_do_not_touch_24, stringResource(R.string.viewer_stylus_only), on, onChange)

/** A button's room in the bar, which it takes to touch, as Material's icon buttons do. */
internal val BUTTON_SIZE = 48.dp

/** What a button draws, within [BUTTON_SIZE], as Material's icon buttons do: room around a chosen one. */
internal val CONTAINER_SIZE = 40.dp
internal val TOOL_SWATCH_SIZE = 24.dp
internal val TOOL_GAP = 8.dp
internal val DIVIDER_LENGTH = 24.dp
private const val WHITE = 0xFFFFFF
