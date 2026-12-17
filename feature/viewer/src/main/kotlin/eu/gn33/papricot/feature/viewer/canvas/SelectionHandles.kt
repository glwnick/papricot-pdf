// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.magnifier
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import eu.gn33.papricot.feature.viewer.R
import kotlinx.coroutines.delay

/**
 * The theme's main color as it reads on the paper of the pages: white in the dark theme too, unless a reading mode
 * ([LocalPageColors]) makes it dark, and then the lighter of the two.
 */
@Composable
@ReadOnlyComposable
internal fun onPaperColor(): Color = MaterialTheme.colorScheme.run { onPaper(primary, inversePrimary) }

/** The theme's error color as it reads on the paper of the pages, as [onPaperColor] chooses the main one. */
@Composable
@ReadOnlyComposable
internal fun onPaperErrorColor(): Color = MaterialTheme.colorScheme.run { onPaper(error, errorContainer) }

/** The lighter of [one] and [other] on dark paper, the darker on light paper. */
@Composable
@ReadOnlyComposable
private fun onPaper(one: Color, other: Color): Color {
    val (lighter, darker) = if (one.luminance() > other.luminance()) one to other else other to one
    return if (LocalPageColors.current?.isDarkPaper == true) lighter else darker
}

/**
 * The handle at [end] on screen, below the edge of the selected text, whose middle is at [text]. The reader takes hold of it at its
 * own [middle], to the right of the edge or not.
 */
internal class HandlePlace(val end: SelectionEnd, val text: Offset, val middle: Offset, val isOnRight: Boolean)

/** Where the handle at [end] of the selection is; null if it is not on screen between the bars. */
internal fun Density.handlePlace(selection: TextSelection, canvas: DocumentCanvasState, end: SelectionEnd): HandlePlace? {
    val (page, edge) = selection.edge(end) ?: return null
    val text = canvas.screenPlaceOf(page, edge.middle)
    val tip = canvas.screenPlaceOf(page, edge.bottom)
    if (text == null || tip == null || !canvas.viewport.shows(tip)) return null
    val radius = HANDLE_SIZE.toPx() / 2
    return HandlePlace(end, text, Offset(tip.x + if (edge.isOnRight) radius else -radius, tip.y + radius), edge.isOnRight)
}

private fun Viewport.shows(place: Offset): Boolean =
    place.x >= 0 && place.x <= width && place.y >= topPadding && place.y <= clearBottom

/**
 * The handles at both ends of the selected text, below it and away from it, as Android has them, and while the reader drags
 * one, a magnifier with the text under the finger. [selectText] is what moves them: one that is dragged out of view, or on a page
 * that is gone, is still held.
 */
@Composable
internal fun SelectionHandles(selection: TextSelection, canvas: DocumentCanvasState) {
    val density = LocalDensity.current
    val magnified = {
        val (page, edge) = selection.heldEnd?.let(selection::edge) ?: (null to null)
        if (page == null || edge == null) Offset.Unspecified else canvas.screenPlaceOf(page, edge.middle) ?: Offset.Unspecified
    }
    val magnifier = Modifier.magnifier(
        sourceCenter = { magnified() },
        zoom = MAGNIFIED,
        size = MAGNIFIER_SIZE,
        cornerRadius = MAGNIFIER_SIZE.height / 2,
        elevation = 4.dp,
    )
    val isHeld by remember(selection) { derivedStateOf { selection.heldEnd != null } }
    var refreshes by remember { mutableIntStateOf(0) }
    LaunchedEffect(isHeld) {
        while (isHeld) {
            delay(REFRESH_MS)
            refreshes++
        }
    }
    // It copies the screen as this is drawn, which may be before the page below is: while the finger rests, it looks again.
    Box(magnifier.drawBehind { refreshes }.fillMaxSize().clipToBounds()) {
        for (end in SelectionEnd.entries) {
            val place by remember(selection, canvas, density, end) {
                derivedStateOf { with(density) { handlePlace(selection, canvas, end) } }
            }
            place?.let { Handle(end, it) }
        }
    }
}

@Composable
private fun Handle(end: SelectionEnd, place: HandlePlace) {
    val description = stringResource(if (end == SelectionEnd.Start) R.string.viewer_selection_start else R.string.viewer_selection_end)
    val color = onPaperColor()
    Canvas(
        Modifier
            .offset { (place.middle - Offset(HANDLE_TOUCH_SIZE.toPx() / 2, HANDLE_TOUCH_SIZE.toPx() / 2)).round() }
            .size(HANDLE_TOUCH_SIZE)
            .semantics { contentDescription = description },
    ) {
        val radius = HANDLE_SIZE.toPx() / 2
        drawCircle(color, radius)
        // The corner that points at the text.
        drawRect(color, Offset(if (place.isOnRight) center.x - radius else center.x, center.y - radius), Size(radius, radius))
    }
}

/** As Android's own. */
private const val MAGNIFIED = 1.5f
private val MAGNIFIER_SIZE = DpSize(128.dp, 48.dp)
private const val REFRESH_MS = 100L

private val HANDLE_SIZE = 22.dp
internal val HANDLE_TOUCH_SIZE = 48.dp

/** Of the selected text's color: black text on it is as easy to read as without it. */
internal const val SELECTION_ALPHA = 0.3f
