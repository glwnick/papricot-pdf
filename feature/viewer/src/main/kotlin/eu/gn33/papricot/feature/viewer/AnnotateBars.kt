// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.feature.viewer.canvas.coversInk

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
    if (styling && mode.isOn && mode.tool.hasStyle) ToolStyleSheet(mode) { styling = false }
    if (mode.isOn) SelectionDialogs(mode.select)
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
                    // Centered, with less room between the items where the window is narrow; where even that is too wide,
                    // the tools scroll sideways and the style and "Stylus only" stay in reach at the end.
                    if (fitsAll(maxWidth)) {
                        val gap = bottomGap(maxWidth)
                        Row(
                            Modifier
                                .fillMaxSize()
                                .padding(horizontal = gap),
                            horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ToolItems(mode, onStyle, vertical = false, gap = gap)
                        }
                    } else {
                        Row(
                            Modifier
                                .fillMaxSize()
                                .padding(horizontal = SCROLLED_GAP),
                            horizontalArrangement = Arrangement.spacedBy(SCROLLED_GAP),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ScrolledTools(mode, Modifier.weight(1f))
                            VerticalDivider(Modifier.height(DIVIDER_LENGTH))
                            ToolSettings(mode, onStyle)
                        }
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
/** Whether every button fits a bottom bar [width] wide, with no room between them. */
private fun fitsAll(width: Dp): Boolean =
    width >= BUTTON_SIZE * (AnnotateTool.entries.size + OTHER_BUTTONS) + DividerDefaults.Thickness

private fun bottomGap(width: Dp): Dp {
    val buttons = AnnotateTool.entries.size + OTHER_BUTTONS
    // Between the buttons, around the divider, and at both ends.
    val gaps = buttons + 2
    val left = width - BUTTON_SIZE * buttons - DividerDefaults.Thickness
    return (left / gaps).coerceIn(0.dp, TOOL_GAP)
}

/** The room around the divider and at the ends of a bottom bar whose tools scroll. */
private val SCROLLED_GAP = 8.dp

/** The style and "Stylus only" buttons after the tools. */
private const val OTHER_BUTTONS = 2

/** The room the side tool bar keeps from the top bar and the bottom of what it is over. */
private val SIDE_MARGIN = 8.dp
