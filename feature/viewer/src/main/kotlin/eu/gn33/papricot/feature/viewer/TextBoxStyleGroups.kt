// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.settings.ToolStyle
import eu.gn33.papricot.core.ui.BitmapIcon
import java.text.NumberFormat

/** What the text box tool writes: a text box or a callout, [chosen] the one it writes now. */
@Composable
internal fun TextBoxGroup(chosen: TextBoxTool, onChoose: (TextBoxTool) -> Unit) {
    Group(R.string.viewer_style_text_box) {
        for (textBox in TextBoxTool.entries) {
            val selected = chosen == textBox
            Choice(stringResource(textBox.label), selected = selected, onSelect = { onChoose(textBox) }) {
                val tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                BitmapIcon(textBox.icon, contentDescription = null, tint = tint)
            }
        }
    }
}

/**
 * The sizes text is written in, [style]'s chosen: each shown by a letter as large as the size is on a page at zoom 1, or
 * all less in step, for the largest to fit its choice; whatever the font size, as a picture is, since its name is its label.
 */
@Composable
internal fun FontSizeGroup(style: ToolStyle, onChange: ((ToolStyle) -> ToolStyle) -> Unit) {
    val numbers = NumberFormat.getInstance()
    val density = LocalDensity.current
    val dpPerPoint = minOf(DP_PER_POINT, MAX_SAMPLE_SIZE / ToolStyle.FONT_SIZES.max())
    Group(R.string.viewer_style_font_size) {
        for (size in ToolStyle.FONT_SIZES) {
            val label = stringResource(R.string.viewer_font_size_points, numbers.format(size))
            val selected = style.fontSize == size
            Choice(label, selected = selected, onSelect = { onChange { it.copy(fontSize = size) } }) {
                val shown = (size * dpPerPoint).dp
                Text(
                    text = stringResource(R.string.viewer_font_size_sample),
                    fontFamily = FontFamily.SansSerif,
                    fontSize = with(density) { shown.toSp() },
                    lineHeight = with(density) { shown.toSp() },
                    color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** A page 840 dp wide at zoom 1 is a letter page's 612 points: about 1.37 dp a point. */
private const val DP_PER_POINT = 840f / 612f

/** The largest sample, in dp: a choice is 48 dp high. */
private const val MAX_SAMPLE_SIZE = 30f
