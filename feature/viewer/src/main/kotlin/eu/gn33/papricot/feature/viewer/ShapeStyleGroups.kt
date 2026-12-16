// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.settings.ToolStyle
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.feature.viewer.canvas.drawLook

/** The shapes the shape tool draws, [chosen] the one it draws now. */
@Composable
internal fun ShapeGroup(chosen: ShapeTool, onChoose: (ShapeTool) -> Unit) {
    Group(R.string.viewer_style_shape) {
        for (shape in ShapeTool.entries) {
            val selected = chosen == shape
            Choice(stringResource(shape.label), selected = selected, onSelect = { onChoose(shape) }) {
                val tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                BitmapIcon(shape.icon, contentDescription = null, tint = tint)
            }
        }
    }
}

/** What fills a closed shape drawn in [style]: nothing, or one of the colors. */
@Composable
internal fun FillGroup(style: ToolStyle, onChange: ((ToolStyle) -> ToolStyle) -> Unit) {
    Group(R.string.viewer_style_fill) {
        Choice(stringResource(R.string.viewer_fill_none), selected = style.fill == null, onSelect = { onChange { it.copy(fill = null) } }) {
            NoFillDot(STYLE_SWATCH_SIZE)
        }
        for ((color, name) in ToolPresets.colors) {
            Choice(stringResource(name), selected = style.fill == color, onSelect = { onChange { it.copy(fill = color) } }) {
                ColorDot(color, 1f, STYLE_SWATCH_SIZE)
            }
        }
    }
}

/** The ends a line drawn in [style] can have at its start, and unless [startOnly] at its end. */
@Composable
internal fun EndingGroups(style: ToolStyle, startOnly: Boolean, onChange: ((ToolStyle) -> ToolStyle) -> Unit) {
    EndingGroup(R.string.viewer_style_line_start, style.lineStart, atStart = true) { ending -> onChange { it.copy(lineStart = ending) } }
    if (!startOnly) {
        EndingGroup(R.string.viewer_style_line_end, style.lineEnd, atStart = false) { ending -> onChange { it.copy(lineEnd = ending) } }
    }
}

/** The ends a line can have [atStart] or at its end, titled [title], [chosen] the one it has. */
@Composable
internal fun EndingGroup(@StringRes title: Int, chosen: LineEnding, atStart: Boolean, onChoose: (LineEnding) -> Unit) {
    Group(title) {
        for ((ending, name) in OFFERED_ENDINGS) {
            Choice(stringResource(name), selected = chosen == ending, onSelect = { onChoose(ending) }) {
                EndingSample(ending, atStart)
            }
        }
    }
}

/**
 * A short line with [ending] at its start ([atStart]) or end, drawn as the shape's annotation draws it, in the color of
 * text on the sheet. A line's start is where it was drawn from, whatever the language: it is on the left.
 */
@Composable
private fun EndingSample(ending: LineEnding, atStart: Boolean) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant.toArgb() and RGB
    val line = LineSegment(Point(SAMPLE_INSET, SAMPLE_MIDDLE), Point(STYLE_SAMPLE_LENGTH.value - SAMPLE_INSET, SAMPLE_MIDDLE))
    val content = AnnotationContent(
        kind = AnnotationKind.Line,
        bounds = Rect(0f, 0f, STYLE_SAMPLE_LENGTH.value, SAMPLE_HEIGHT.value),
        color = color,
        interiorColor = color,
        borderWidth = SAMPLE_LINE_WIDTH,
        line = line,
        lineStart = if (atStart) ending else LineEnding.None,
        lineEnd = if (atStart) LineEnding.None else ending,
    )
    Canvas(Modifier.size(STYLE_SAMPLE_LENGTH, SAMPLE_HEIGHT)) { drawLook(content, Offset.Zero, density) }
}

/** No fill: a white circle like a color's, [size] wide, crossed out. */
@Composable
private fun NoFillDot(size: Dp) {
    val line = MaterialTheme.colorScheme.outline
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.White)
            .border(DividerDefaults.Thickness, line, CircleShape)
            .drawBehind {
                drawLine(line, Offset(0f, this.size.height), Offset(this.size.width, 0f), strokeWidth = NO_FILL_LINE.toPx())
            },
    )
}

private val SAMPLE_HEIGHT = 24.dp
private val NO_FILL_LINE = 1.5.dp

/** A line ending's sample: its line, in dp, and how far its ends are from the sample's sides. */
private const val SAMPLE_LINE_WIDTH = 1.5f
private const val SAMPLE_INSET = 8f
private const val SAMPLE_MIDDLE = 12f
private const val RGB = 0xFFFFFF
