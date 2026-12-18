// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.R as UiR

/** The tool bar's items, in a row or, [vertical], a column; a divider separates the tools from the rest. */
@Composable
internal fun ToolItems(mode: AnnotateMode, onStyle: () -> Unit, vertical: Boolean, gap: Dp = TOOL_GAP) {
    // The tools are one group of choices, for TalkBack.
    if (vertical) {
        Column(Modifier.selectableGroup(), Arrangement.spacedBy(gap)) { ToolChoices(mode) }
        HorizontalDivider(Modifier.width(DIVIDER_LENGTH))
    } else {
        Row(Modifier.selectableGroup(), Arrangement.spacedBy(gap)) { ToolChoices(mode) }
        VerticalDivider(Modifier.height(DIVIDER_LENGTH))
    }
    ToolSettings(mode, onStyle)
}

/**
 * The tools of [mode] in a row that scrolls sideways, spaced so that the last one in view is cut in half: a sign that
 * there are more.
 */
@Composable
internal fun ScrolledTools(mode: AnnotateMode, modifier: Modifier) {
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
            ToolChoices(mode)
        }
    }
}

/** A button for each tool of [mode], the chosen one selected. */
@Composable
internal fun ToolChoices(mode: AnnotateMode) {
    for (tool in AnnotateTool.entries) {
        ToolButton(tool.iconOf(mode.annotating), stringResource(tool.label), selected = mode.tool == tool) { mode.tool = tool }
    }
}

/** The current tool's style, which [onStyle] opens, and drawing with a stylus only. */
@Composable
internal fun ToolSettings(mode: AnnotateMode, onStyle: () -> Unit) {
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
        !mode.tool.hasStyle -> Box(Modifier.size(BUTTON_SIZE))
        // The eraser shows white, as paper an eraser leaves.
        mode.tool == AnnotateTool.Eraser -> StyleButton(stringResource(styleLabel), WHITE, 1f, onStyle)
        // A stamp has its own color: the button shows the chosen one's, or the picture it places.
        mode.tool == AnnotateTool.Stamp -> StyleButton(stringResource(styleLabel), onStyle) {
            val picture = mode.stamps.picture?.takeIf { mode.stamps.placesPicture }
            if (picture == null) ColorDot(mode.stamps.chosen.color, 1f, SWATCH_SIZE) else PictureDot(picture, SWATCH_SIZE)
        }
        else -> StyleButton(stringResource(styleLabel), mode.style.color, mode.style.opacity, onStyle)
    }
    ToggleButton(UiR.drawable.ic_do_not_touch_24, stringResource(R.string.viewer_stylus_only), mode.stylusOnly, mode::setStylusOnly)
}

/** A tool to choose: an icon button that shows whether it is the [selected] one. */
@Composable
private fun ToolButton(@DrawableRes icon: Int, label: String, selected: Boolean, onClick: () -> Unit) {
    WithTooltip(label) {
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(CONTAINER_SIZE)
                .clip(CircleShape)
                .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            val tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            BitmapIcon(icon, contentDescription = label, tint = tint)
        }
    }
}

/** Something to turn on or off: an icon button that shows whether it is [on]. */
@Composable
private fun ToggleButton(@DrawableRes icon: Int, label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    WithTooltip(label) {
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(CONTAINER_SIZE)
                .clip(CircleShape)
                .background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                .toggleable(value = on, role = Role.Switch, onValueChange = onChange),
            contentAlignment = Alignment.Center,
        ) {
            val tint = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            BitmapIcon(icon, contentDescription = label, tint = tint)
        }
    }
}

/** The current tool's [color] at its [opacity], as a button named [label] that opens its style. */
@Composable
private fun StyleButton(label: String, color: Int, opacity: Float, onClick: () -> Unit) {
    StyleButton(label, onClick) { ColorDot(color, opacity, SWATCH_SIZE) }
}

/** A button named [label] that opens the current tool's style, showing it as [sample]. */
@Composable
private fun StyleButton(label: String, onClick: () -> Unit, sample: @Composable () -> Unit) {
    WithTooltip(label) {
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(CONTAINER_SIZE)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            sample()
        }
    }
}

/**
 * A circle of [color] at [opacity], [size] wide, outlined so that it shows on any surface. It is drawn over white, as on
 * paper, so a translucent color looks as it will on the page, in the dark theme too.
 */
@Composable
internal fun ColorDot(color: Int, opacity: Float, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.White)
            .background(Color(OPAQUE or color).copy(alpha = opacity))
            .border(DividerDefaults.Thickness, MaterialTheme.colorScheme.outline, CircleShape),
    )
}

/** [content] with [label] as its plain tooltip (docs/design.md section 5). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WithTooltip(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        content = content,
    )
}

/** A button's room in the bar, which it takes to touch, as Material's icon buttons do. */
internal val BUTTON_SIZE = 48.dp

/** What a button draws, within [BUTTON_SIZE], as Material's icon buttons do: room around a chosen one. */
internal val CONTAINER_SIZE = 40.dp
private val SWATCH_SIZE = 24.dp
internal val TOOL_GAP = 8.dp
internal val DIVIDER_LENGTH = 24.dp
private const val OPAQUE = -0x1000000
private const val WHITE = 0xFFFFFF
