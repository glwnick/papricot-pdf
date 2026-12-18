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
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.settings.ToolStyle
import eu.gn33.papricot.feature.viewer.canvas.MarkShape
import eu.gn33.papricot.feature.viewer.canvas.markShape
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

    /**
     * Line widths in points: a pen and shapes draw fine lines, a highlighter covers a line of text; marks on text have none.
     */
    fun widths(tool: AnnotatingTool): List<Float> = when {
        tool == AnnotatingTool.Pen || tool.drawsShape || (tool.writesText && tool.hasWidth) -> PEN_WIDTHS
        tool == AnnotatingTool.Highlighter -> HIGHLIGHTER_WIDTHS
        tool == AnnotatingTool.Eraser -> ERASER_WIDTHS
        else -> emptyList()
    }

    private val PEN_WIDTHS = listOf(1f, 2f, 4f, 8f)
    private val HIGHLIGHTER_WIDTHS = listOf(8f, 12f, 16f, 24f)
    private val ERASER_WIDTHS = listOf(4f, 12f, 24f, 48f)

    val opacities: List<Float> = listOf(0.25f, 0.5f, 0.75f, 1f)
}

/**
 * The style of [mode]'s tool chosen from the presets: the mark the text tool makes or the shape the shape tool draws, the
 * color, a closed shape's fill, the width of a tool that draws, a line's ends, and the opacity. Each choice applies at
 * once, and the sheet stays for the next one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ToolStyleSheet(mode: AnnotateMode, onDismiss: () -> Unit) {
    val tool = mode.tool
    val style = mode.style
    val onChange = mode::changeStyle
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
            WhatGroup(mode)
            val styleTool = tool.styleTool(mode.annotating)
            // A stamp has its own colors.
            if (styleTool == AnnotatingTool.Stamp) return@Column
            // The eraser draws nothing: it has only a size.
            if (styleTool == AnnotatingTool.Eraser) {
                WidthGroup(ToolPresets.widths(styleTool), style, onChange, R.string.viewer_eraser_size)
                return@Column
            }
            Group(R.string.viewer_style_color) {
                for ((color, name) in ToolPresets.colors) {
                    val label = stringResource(name)
                    Choice(label, selected = style.color == color, onSelect = { onChange { it.copy(color = color) } }) {
                        ColorDot(color, 1f, STYLE_SWATCH_SIZE)
                    }
                }
            }
            if (styleTool.writesText) FontSizeGroup(style, onChange)
            if (styleTool.hasFill) FillGroup(style, onChange)
            val widths = ToolPresets.widths(styleTool)
            if (widths.isNotEmpty()) WidthGroup(widths, style, onChange)
            if (styleTool.hasLineEndings) EndingGroups(style, startOnly = styleTool.startOnly, onChange)
            Group(R.string.viewer_style_opacity) {
                for (opacity in ToolPresets.opacities) {
                    val label = stringResource(R.string.viewer_opacity_percent, (opacity * PERCENT).roundToInt())
                    Choice(label, selected = style.opacity == opacity, onSelect = { onChange { it.copy(opacity = opacity) } }) {
                        ColorDot(style.color, opacity, STYLE_SWATCH_SIZE)
                    }
                }
            }
        }
    }
}

/** The marks the text tool makes, [chosen] the one it makes now, each shown in its own style ([styleOf]). */
@Composable
private fun MarkGroup(chosen: TextMark, styleOf: (TextMark) -> ToolStyle, onChoose: (TextMark) -> Unit) {
    Group(R.string.viewer_style_mark) {
        for (mark in TextMark.entries) {
            Choice(stringResource(mark.label), selected = chosen == mark, onSelect = { onChoose(mark) }) {
                MarkSample(mark, styleOf(mark))
            }
        }
    }
}

/** The [widths] of a tool that draws in [style]. */
@Composable
private fun WidthGroup(
    widths: List<Float>,
    style: ToolStyle,
    onChange: ((ToolStyle) -> ToolStyle) -> Unit,
    @StringRes title: Int = R.string.viewer_style_width,
) {
    val numbers = NumberFormat.getInstance()
    Group(title) {
        // At the scale of the page at zoom 1, unless the widest would not fit the choice.
        val dpPerPoint = minOf(DP_PER_POINT, MAX_SAMPLE_HEIGHT / widths.max())
        for (width in widths) {
            val label = stringResource(R.string.viewer_width_points, numbers.format(width))
            Choice(label, selected = style.width == width, onSelect = { onChange { it.copy(width = width) } }) {
                WidthSample((width * dpPerPoint).dp, style)
            }
        }
    }
}

/** What the current tool of [mode] makes, for a tool that makes one of several: which mark, shape or text box. */
@Composable
private fun WhatGroup(mode: AnnotateMode) {
    when (mode.tool) {
        AnnotateTool.Text -> MarkGroup(mode.textMark, { mode.annotating.styleOf(it.tool) }, mode::setTextMark)
        AnnotateTool.Shape -> ShapeGroup(mode.shapes.shape, mode.shapes::choose)
        AnnotateTool.TextBox -> TextBoxGroup(mode.textBoxes.textBox, mode.textBoxes::choose)
        AnnotateTool.Note -> NoteIconGroup(mode.style, mode::changeStyle)
        AnnotateTool.Eraser -> EraseGroup(mode.annotating.erasePartly, mode::setErasePartly)
        AnnotateTool.Stamp -> StampGroup(mode.stamps)
        AnnotateTool.Select, AnnotateTool.Pen, AnnotateTool.Highlighter -> Unit
    }
}

/** Whether the eraser takes whole strokes or, [partly], only where it touches them. */
@Composable
private fun EraseGroup(partly: Boolean, onChoose: (Boolean) -> Unit) {
    Group(R.string.viewer_eraser_erases) {
        for (each in listOf(false, true)) {
            val label = stringResource(if (each) R.string.viewer_eraser_partly else R.string.viewer_eraser_whole)
            Choice(label, selected = partly == each, onSelect = { onChoose(each) }) { EraseSample(each) }
        }
    }
}

/**
 * A stroke as an eraser leaves it, across its middle: gone, but for a faint trace, or cut in two. A picture, as a color
 * dot is, named by its label.
 */
@Composable
private fun EraseSample(partly: Boolean) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier
            .width(STYLE_SAMPLE_LENGTH)
            .height(ERASE_SAMPLE_HEIGHT)
            .drawBehind {
                val line = Stroke(width = ERASE_SAMPLE_LINE.toPx(), cap = StrokeCap.Round)
                val middle = size.height / 2
                val third = size.width / THIRDS
                val wave = Path().apply {
                    moveTo(0f, middle)
                    cubicTo(third, 0f, size.width - third, size.height, size.width, middle)
                }
                if (partly) {
                    // Cut where the eraser went: the middle third is gone.
                    clipRect(right = third) { drawPath(wave, ink, style = line) }
                    clipRect(left = size.width - third) { drawPath(wave, ink, style = line) }
                } else {
                    drawPath(wave, ink.copy(alpha = GONE_ALPHA), style = line)
                }
            },
    )
}

/** A titled group of [choices], one of which is selected. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Group(@StringRes title: Int, choices: @Composable () -> Unit) {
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
internal fun Choice(label: String, selected: Boolean, onSelect: () -> Unit, sample: @Composable () -> Unit) {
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
            .width(STYLE_SAMPLE_LENGTH)
            .height(height.coerceAtLeast(1.dp))
            .clip(CircleShape)
            .background(Color(OPAQUE or style.color).copy(alpha = style.opacity)),
    )
}

/**
 * A word on paper marked with [mark] in [style], drawn as MuPDF draws it on a page; on white paper, as a color dot is, so it
 * looks the same in a dark theme. A picture, as a color dot is, so as large in any font size: its name is its label.
 */
@Composable
private fun MarkSample(mark: TextMark, style: ToolStyle) {
    val color = Color(OPAQUE or style.color).copy(alpha = style.opacity)
    val drawMark: DrawScope.() -> Unit = {
        val quad = Quad.of(Rect(0f, size.height * MARK_TOP, size.width, size.height * (1 - MARK_TOP)))
        val shape = markShape(mark.kind, quad)
        val path = Path()
        shape.points.forEachIndexed { index, point -> if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y) }
        when (shape) {
            is MarkShape.Area -> drawPath(path.apply { close() }, color)
            is MarkShape.Line -> drawPath(path, color, style = Stroke(shape.width))
        }
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.White)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = stringResource(R.string.viewer_mark_sample),
            // A highlight is under the letters, as on paper; lines are over them.
            modifier = if (mark == TextMark.Highlight) {
                Modifier.drawBehind(drawMark)
            } else {
                Modifier.drawWithContent {
                    drawContent()
                    drawMark()
                }
            },
            color = Color.Black,
            fontSize = with(LocalDensity.current) { SAMPLE_TEXT_SIZE.toSp() },
            lineHeight = with(LocalDensity.current) { SAMPLE_LINE_HEIGHT.toSp() },
        )
    }
}

internal val STYLE_SWATCH_SIZE: Dp = 32.dp
private val ERASE_SAMPLE_HEIGHT = 20.dp
private val ERASE_SAMPLE_LINE = 3.dp
private const val THIRDS = 3

/** How faint a stroke the eraser takes whole is in its sample. */
private const val GONE_ALPHA = 0.2f
private val SAMPLE_TEXT_SIZE = 18.dp
private val SAMPLE_LINE_HEIGHT = 24.dp
private val CHOICE_SIZE = 48.dp
internal val STYLE_SAMPLE_LENGTH: Dp = 40.dp

/** A page 840 dp wide at zoom 1 is a letter page's 612 points: about 1.37 dp a point. */
private const val DP_PER_POINT = 840f / 612f
private const val MAX_SAMPLE_HEIGHT = 20f
internal const val PERCENT = 100
private const val OPAQUE = -0x1000000

/** Where a line of text is in its line box: the mark covers its letters, not the room above and below them. */
private const val MARK_TOP = 0.12f
