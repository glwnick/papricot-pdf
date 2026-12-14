// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.settings.DrawingTool
import eu.gn33.papricot.core.settings.ToolStyle
import java.text.NumberFormat
import kotlin.math.roundToInt

/** Test tag of the sheet with a tool's color and width. */
internal const val TOOL_STYLE_SHEET_TAG: String = "tool_style_sheet"

/** The colors, widths and opacities a tool's style is chosen from (docs/adr/0038-annotate-mode.md). */
internal object ToolPresets {
    /** Colors as opaque RGB, with their names for TalkBack. */
    val colors: List<Pair<Int, Int>> = listOf(
        0x000000 to R.string.viewer_color_black,
        0xD32F2F to R.string.viewer_color_red,
        0xF57C00 to R.string.viewer_color_orange,
        0xFFEB3B to R.string.viewer_color_yellow,
        0x43A047 to R.string.viewer_color_green,
        0x1565C0 to R.string.viewer_color_blue,
        0x7B1FA2 to R.string.viewer_color_purple,
        0xF06292 to R.string.viewer_color_pink,
    )

    /** Line widths in points: a pen draws fine lines, a highlighter covers a line of text. */
    fun widths(tool: DrawingTool): List<Float> = when (tool) {
        DrawingTool.Pen -> PEN_WIDTHS
        DrawingTool.Highlighter -> HIGHLIGHTER_WIDTHS
    }

    private val PEN_WIDTHS = listOf(1f, 2f, 4f, 8f)
    private val HIGHLIGHTER_WIDTHS = listOf(8f, 12f, 16f, 24f)

    val opacities: List<Float> = listOf(0.25f, 0.5f, 0.75f, 1f)
}

/**
 * The color, width and opacity of [tool], drawn in [style] now, chosen from the presets; each choice applies at once
 * through [onChange], and the sheet stays for the next one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ToolStyleSheet(tool: AnnotateTool, style: ToolStyle, onChange: (ToolStyle) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(TOOL_STYLE_SHEET_TAG),
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        // As the page layout sheet: it reaches the bottom edge, its content clear of the navigation bar.
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = stringResource(tool.label),
                modifier = Modifier.padding(bottom = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            Group(R.string.viewer_style_color) {
                for ((color, name) in ToolPresets.colors) {
                    val label = stringResource(name)
                    Choice(label, selected = style.color == color, onSelect = { onChange(style.copy(color = color)) }) {
                        ColorDot(color, 1f, SWATCH_SIZE)
                    }
                }
            }
            val numbers = NumberFormat.getInstance()
            Group(R.string.viewer_style_width) {
                val widths = ToolPresets.widths(tool.drawing)
                // At the scale of the page at zoom 1, unless the widest would not fit the choice.
                val dpPerPoint = minOf(DP_PER_POINT, MAX_SAMPLE_HEIGHT / widths.max())
                for (width in widths) {
                    val label = stringResource(R.string.viewer_width_points, numbers.format(width))
                    Choice(label, selected = style.width == width, onSelect = { onChange(style.copy(width = width)) }) {
                        WidthSample((width * dpPerPoint).dp, style)
                    }
                }
            }
            Group(R.string.viewer_style_opacity) {
                for (opacity in ToolPresets.opacities) {
                    val label = stringResource(R.string.viewer_opacity_percent, (opacity * PERCENT).roundToInt())
                    Choice(label, selected = style.opacity == opacity, onSelect = { onChange(style.copy(opacity = opacity)) }) {
                        ColorDot(style.color, opacity, SWATCH_SIZE)
                    }
                }
            }
        }
    }
}

/** A titled group of [choices], one of which is selected. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Group(@StringRes title: Int, choices: @Composable () -> Unit) {
    Text(
        text = stringResource(title),
        modifier = Modifier.padding(top = 16.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    FlowRow(
        Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        choices()
    }
}

/** One choice, shown by [sample] and named by [label] for TalkBack, ringed when it is [selected]. */
@Composable
private fun Choice(label: String, selected: Boolean, onSelect: () -> Unit, sample: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = CHOICE_SIZE)
            .widthIn(min = CHOICE_SIZE)
            .clip(RoundedCornerShape(CHOICE_SIZE / 2))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .semantics { contentDescription = label }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        sample()
    }
}

/** A short line [height] high, in [style]'s color. */
@Composable
private fun WidthSample(height: Dp, style: ToolStyle) {
    Box(
        Modifier
            .width(SAMPLE_LENGTH)
            .height(height.coerceAtLeast(1.dp))
            .clip(CircleShape)
            .background(Color(OPAQUE or style.color).copy(alpha = style.opacity)),
    )
}

private val SWATCH_SIZE = 32.dp
private val CHOICE_SIZE = 48.dp
private val SAMPLE_LENGTH = 40.dp

/** A page 840 dp wide at zoom 1 is a letter page's 612 points: about 1.37 dp a point. */
private const val DP_PER_POINT = 840f / 612f
private const val MAX_SAMPLE_HEIGHT = 20f
private const val PERCENT = 100
private const val OPAQUE = -0x1000000
