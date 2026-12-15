// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.IncognitoIndicator
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.coversInk
import eu.gn33.papricot.feature.viewer.canvas.pageCaption
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of annotate mode's top bar. */
internal const val ANNOTATE_TOP_BAR_TAG: String = "annotate_top_bar"

/** Test tag of annotate mode's tool bar. */
internal const val TOOL_BAR_TAG: String = "tool_bar"

/**
 * Annotate mode's top bar, in the place of the reading one and as high: done, the document's [name] and page, undo and
 * redo (docs/adr/0038-annotate-mode.md).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AnnotateTopBar(mode: AnnotateMode, name: String, pageLabel: String, height: Dp) {
    Column(Modifier.testTag(ANNOTATE_TOP_BAR_TAG).coversInk()) {
        TopAppBar(
            title = {
                Column {
                    Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        pageLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            },
            navigationIcon = { BarButton(UiR.drawable.ic_check_24, stringResource(R.string.viewer_annotate_done), mode::done) },
            actions = {
                IncognitoIndicator()
                BarButton(UiR.drawable.ic_undo_24, stringResource(R.string.viewer_undo), mode::undo, enabled = mode.canUndo)
                BarButton(UiR.drawable.ic_redo_24, stringResource(R.string.viewer_redo), mode::redo, enabled = mode.canRedo)
            },
            expandedHeight = height,
            windowInsets = ViewerBars.insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        )
        HorizontalDivider(thickness = DividerDefaults.Thickness, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** Annotate mode's top bar for [document], at the page [canvas] shows. */
@Composable
internal fun AnnotateTopBar(mode: AnnotateMode, document: ShownDocument, canvas: DocumentCanvasState, height: Dp) {
    AnnotateTopBar(mode, document.name, pageCaption(canvas.currentPage, document.pageLabels), height)
}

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
                Row(
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(ViewerBars.insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .height(TOOL_BAR_COVER - DividerDefaults.Thickness),
                    horizontalArrangement = Arrangement.spacedBy(TOOL_GAP, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ToolItems(mode, onStyle, vertical = false)
                }
            }
            ToolBarPlace.Side -> Surface(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .windowInsetsPadding(ViewerBars.insets.only(WindowInsetsSides.Start))
                    .padding(start = 16.dp)
                    .coversInk()
                    .testTag(TOOL_BAR_TAG),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(DividerDefaults.Thickness, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(TOOL_GAP),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ToolItems(mode, onStyle, vertical = true)
                }
            }
        }
    }
}

/** The tool bar's items, in a row or, [vertical], a column; a divider separates the tools from the rest. */
@Composable
private fun ToolItems(mode: AnnotateMode, onStyle: () -> Unit, vertical: Boolean) {
    // The tools are one group of choices, for TalkBack.
    val tools = @Composable {
        for (tool in AnnotateTool.entries) {
            ToolButton(tool.icon, stringResource(tool.label), selected = mode.tool == tool) { mode.tool = tool }
        }
    }
    if (vertical) {
        Column(Modifier.selectableGroup(), Arrangement.spacedBy(TOOL_GAP)) { tools() }
        HorizontalDivider(Modifier.width(DIVIDER_LENGTH))
    } else {
        Row(Modifier.selectableGroup(), Arrangement.spacedBy(TOOL_GAP)) { tools() }
        VerticalDivider(Modifier.height(DIVIDER_LENGTH))
    }
    val styleLabel = if (mode.tool == AnnotateTool.Text) R.string.viewer_tool_style_mark else R.string.viewer_tool_style
    StyleButton(stringResource(styleLabel), mode.style.color, mode.style.opacity, onStyle)
    ToggleButton(UiR.drawable.ic_do_not_touch_24, stringResource(R.string.viewer_stylus_only), mode.stylusOnly, mode::setStylusOnly)
}

/** A tool to choose: an icon button that shows whether it is the [selected] one. */
@Composable
private fun ToolButton(@DrawableRes icon: Int, label: String, selected: Boolean, onClick: () -> Unit) {
    WithTooltip(label) {
        Box(
            modifier = Modifier
                .size(BUTTON_SIZE)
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
                .size(BUTTON_SIZE)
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
                .size(BUTTON_SIZE)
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

private val BUTTON_SIZE = 48.dp
private val SWATCH_SIZE = 24.dp
private val TOOL_GAP = 8.dp
private val DIVIDER_LENGTH = 24.dp
private const val OPAQUE = -0x1000000
