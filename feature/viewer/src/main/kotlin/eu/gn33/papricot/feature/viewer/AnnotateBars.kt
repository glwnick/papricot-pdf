// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.feature.viewer.canvas.coversInk
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of annotate mode's tool bar. */
internal const val TOOL_BAR_TAG: String = "tool_bar"

/** Where the tool bar is: along the bottom edge on narrow windows, or down the start edge on wide ones. */
internal enum class ToolBarPlace {
    Bottom,
    Side,
    ;

    companion object {
        /** The place for the window: at the side from the medium width class on (docs/design.md section 2.2). */
        @Composable
        fun current(): ToolBarPlace {
            val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
            return if (width >= SIDE_FROM) Side else Bottom
        }

        private val SIDE_FROM = 600.dp
    }
}

/** While annotate [mode] is on, its tool bar where the window has room, the current tool's style when asked for, and back to leave. */
@Composable
internal fun AnnotateControls(mode: AnnotateMode) {
    var styling by rememberSaveable { mutableStateOf(false) }
    if (mode.isOn) ToolBar(mode, ToolBarPlace.current()) { styling = true }
    if (styling && mode.isOn) ToolStyleSheet(mode) { styling = false }
    AnnotateBackHandler(mode)
}

/** What the tool bar along the bottom edge covers of the document above the navigation bar: its row and hairline. */
internal val TOOL_BAR_COVER: Dp = 64.dp + DividerDefaults.Thickness

/**
 * Annotate mode's tools over the document, at their [place]: the tools, the current one's color and width, which
 * [onStyle] opens, and drawing with a stylus only. It floats, so the page does not move (ADR 0013).
 */
@Composable
internal fun ToolBar(mode: AnnotateMode, place: ToolBarPlace, onStyle: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        when (place) {
            ToolBarPlace.Bottom -> Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .coversInk()
                    .testTag(TOOL_BAR_TAG),
            ) {
                HorizontalDivider(thickness = DividerDefaults.Thickness, color = MaterialTheme.colorScheme.outlineVariant)
                // Over the keyboard while a text box is written, for its style to be changed meanwhile.
                BoxWithConstraints(
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            ViewerBars.insets.union(WindowInsets.ime).only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                        )
                        .height(TOOL_BAR_COVER - DividerDefaults.Thickness),
                ) {
                    // Centered, with less room between the items where the window is narrow, and scrolled sideways where even
                    // that is too wide.
                    val gap = bottomGap(maxWidth)
                    Row(
                        Modifier
                            .horizontalScroll(rememberScrollState())
                            .widthIn(min = maxWidth)
                            .fillMaxHeight()
                            .padding(horizontal = gap),
                        horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ToolItems(mode, onStyle, vertical = false, gap = gap)
                    }
                }
            }
            ToolBarPlace.Side -> SideToolBar(mode, onStyle)
        }
    }
}

/**
 * The tool bar down the start edge, centered between the top bar and the bottom of the window or, while a text box is
 * written, the keyboard; it scrolls when it is taller than that, to its end while a box is written, where the text box
 * tool and its style are.
 */
@Composable
private fun SideToolBar(mode: AnnotateMode, onStyle: () -> Unit) {
    val scroll = rememberScrollState()
    val writing = mode.textBoxes.draft != null
    LaunchedEffect(writing, scroll.maxValue) {
        if (writing) scroll.animateScrollTo(scroll.maxValue)
    }
    Box(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(ViewerBars.insets.union(WindowInsets.ime).only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
            .padding(top = ViewerBars.rowHeight)
            .padding(start = 16.dp, top = SIDE_MARGIN, bottom = SIDE_MARGIN),
        contentAlignment = Alignment.CenterStart,
    ) {
        Surface(
            modifier = Modifier.coversInk().testTag(TOOL_BAR_TAG),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(DividerDefaults.Thickness, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                Modifier
                    .verticalScroll(scroll)
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(TOOL_GAP),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ToolItems(mode, onStyle, vertical = true)
            }
        }
    }
}

/**
 * The room between the bottom tool bar's items, and at its ends, in a bar [width] wide: [TOOL_GAP], or less for every
 * item to fit; none where they fit only so, and scroll where they do not.
 */
private fun bottomGap(width: Dp): Dp {
    val buttons = AnnotateTool.entries.size + OTHER_BUTTONS
    // Between the buttons, around the divider, and at both ends.
    val gaps = buttons + 2
    val left = width - BUTTON_SIZE * buttons - DividerDefaults.Thickness
    return (left / gaps).coerceIn(0.dp, TOOL_GAP)
}

/** The style and "Stylus only" buttons after the tools. */
private const val OTHER_BUTTONS = 2

/** The room the side tool bar keeps from the top bar and the bottom of what it is over. */
private val SIDE_MARGIN = 8.dp

/** The tool bar's items, in a row or, [vertical], a column; a divider separates the tools from the rest. */
@Composable
private fun ToolItems(mode: AnnotateMode, onStyle: () -> Unit, vertical: Boolean, gap: Dp = TOOL_GAP) {
    // The tools are one group of choices, for TalkBack.
    val tools = @Composable {
        for (tool in AnnotateTool.entries) {
            ToolButton(tool.iconOf(mode.annotating), stringResource(tool.label), selected = mode.tool == tool) { mode.tool = tool }
        }
    }
    if (vertical) {
        Column(Modifier.selectableGroup(), Arrangement.spacedBy(gap)) { tools() }
        HorizontalDivider(Modifier.width(DIVIDER_LENGTH))
    } else {
        Row(Modifier.selectableGroup(), Arrangement.spacedBy(gap)) { tools() }
        VerticalDivider(Modifier.height(DIVIDER_LENGTH))
    }
    val styleLabel = when (mode.tool) {
        AnnotateTool.Text -> R.string.viewer_tool_style_mark
        AnnotateTool.Shape -> R.string.viewer_tool_style_shape
        AnnotateTool.TextBox -> R.string.viewer_tool_style_text_box
        AnnotateTool.Note -> R.string.viewer_tool_style_note
        else -> R.string.viewer_tool_style
    }
    StyleButton(stringResource(styleLabel), mode.style.color, mode.style.opacity, onStyle)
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
            ColorDot(color, opacity, SWATCH_SIZE)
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
private fun WithTooltip(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        content = content,
    )
}

/** A button's room in the bar, which it takes to touch, as Material's icon buttons do. */
private val BUTTON_SIZE = 48.dp

/** What a button draws, within [BUTTON_SIZE], as Material's icon buttons do: room around a chosen one. */
private val CONTAINER_SIZE = 40.dp
private val SWATCH_SIZE = 24.dp
private val TOOL_GAP = 8.dp
private val DIVIDER_LENGTH = 24.dp
private const val OPAQUE = -0x1000000
