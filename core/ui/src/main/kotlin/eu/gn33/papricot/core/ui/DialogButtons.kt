// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A dialog's buttons, given from the one that leaves things as they are to the main action, for its confirm slot.
 * They stand in a row at the end of the dialog while they fit, in reading order; otherwise, with a larger font or a
 * longer language, each stands on its own line at the end, the main action on top, as Material's dialogs stack them.
 */
@Composable
fun DialogButtons(modifier: Modifier = Modifier, stackedGap: Dp = 0.dp, buttons: @Composable () -> Unit) {
    Layout(buttons, modifier) { measurables, constraints ->
        val gap = BUTTON_GAP.roundToPx()
        val loose = Constraints(maxWidth = constraints.maxWidth)
        val placeables = measurables.map { it.measure(loose) }
        val rowWidth = placeables.sumOf { it.width } + gap * (placeables.size - 1).coerceAtLeast(0)
        if (rowWidth <= constraints.maxWidth) {
            val height = placeables.maxOfOrNull { it.height } ?: 0
            layout(rowWidth, height) {
                var x = 0
                placeables.forEach {
                    it.placeRelative(x, (height - it.height) / 2)
                    x += it.width + gap
                }
            }
        } else {
            val width = placeables.maxOf { it.width }
            // Stacked, the 48 dp height of buttons of words alone spaces their labels; those with a shape need [stackedGap].
            val gapBetween = stackedGap.roundToPx()
            layout(width, placeables.sumOf { it.height } + gapBetween * (placeables.size - 1)) {
                var y = 0
                placeables.asReversed().forEach {
                    it.placeRelative(width - it.width, y)
                    y += it.height + gapBetween
                }
            }
        }
    }
}

/** Between buttons in a row (docs/design.md). */
private val BUTTON_GAP = 8.dp
