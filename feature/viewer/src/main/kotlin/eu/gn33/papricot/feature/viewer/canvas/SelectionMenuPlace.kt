// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.Point
import kotlin.math.roundToInt

/**
 * Where the select tool's menu is, over the pages of [state] (docs/adr/0044-selecting-and-erasing.md): centered above
 * the selection's frame, or below it where the bars leave no room above, kept within the canvas's clear room; not shown
 * while the selection is dragged, a lasso drawn, or the selection is off screen.
 */
@Composable
internal fun SelectionMenuPlace(state: DocumentCanvasState, selecting: CanvasSelecting) {
    val selection = selecting.selection ?: return
    if (selecting.live.isBusy) return
    val topLeft = state.screenPlaceOf(selection.page, Point(selection.box.left, selection.box.top)) ?: return
    val bottomRight = state.screenPlaceOf(selection.page, Point(selection.box.right, selection.box.bottom)) ?: return
    val viewport = state.viewport
    Layout(content = selecting.menu, modifier = Modifier) { measurables, constraints ->
        val menu = measurables.firstOrNull()?.measure(constraints.copy(minWidth = 0, minHeight = 0))
        layout(constraints.maxWidth, constraints.maxHeight) {
            if (menu == null) return@layout
            val gap = GAP.toPx()
            val margin = MARGIN.toPx()
            val clearTop = viewport.topPadding + margin
            val clearBottom = viewport.clearBottom - margin
            val above = topLeft.y - gap - menu.height
            val below = bottomRight.y + gap
            val y = when {
                above >= clearTop -> above
                below + menu.height <= clearBottom -> below
                // A frame as tall as the screen: over its top, where the room is.
                else -> clearTop.coerceAtMost(clearBottom - menu.height)
            }
            val middle = (topLeft.x + bottomRight.x) / 2
            val x = (middle - menu.width / 2).coerceIn(margin, maxOf(margin, constraints.maxWidth - margin - menu.width))
            val shown = bottomRight.y >= clearTop && topLeft.y <= clearBottom && bottomRight.x >= 0 && topLeft.x <= constraints.maxWidth
            if (shown) menu.place(x.roundToInt(), y.roundToInt())
        }
    }
}

/** The room between a selection's frame and its menu: the frame's own gap and handles, and some air. */
private val GAP = 16.dp

/** The room the menu keeps from the edges of what shows the pages. */
private val MARGIN = 8.dp
