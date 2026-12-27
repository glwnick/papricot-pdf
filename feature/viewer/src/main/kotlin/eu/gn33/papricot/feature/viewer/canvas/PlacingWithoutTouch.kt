// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.feature.viewer.R

/**
 * Placing without a pointer (docs/adr/0038-annotate-mode.md): the keyboard's Enter and what accessibility services click do
 * with a tool that places something, text, a note or a stamp, what a finger does where it taps. [here] places it at a point of a
 * page, and [inMiddle] in the middle of what is on screen.
 */
internal class PlacingWithoutTouch(val here: CanvasPlace, val inMiddle: CanvasTap)

/** Places at a point of a page, [label] saying so. */
internal class CanvasPlace(val label: String, val place: (page: Int, at: Point) -> Unit)

/** How [drawing]'s tool places without a pointer on the pages of [state], of [pageSizes]; null if it places nothing. */
@Composable
internal fun placingWithoutTouch(state: DocumentCanvasState, drawing: CanvasDrawing?, pageSizes: List<PageSize>): PlacingWithoutTouch? {
    val place = drawing?.placing(pageSizes) ?: return null
    val isWriting = drawing.typing?.draft != null
    val finish = stringResource(R.string.viewer_text_box_finish)
    val here = CanvasPlace(if (isWriting) finish else stringResource(R.string.viewer_place_here), place)
    val inMiddle = CanvasTap(if (isWriting) finish else stringResource(R.string.viewer_place_in_middle)) {
        state.middle()?.let { (page, at) -> place(page, at) }
    }
    return PlacingWithoutTouch(here, inMiddle)
}

/** The page in the middle of what the bars leave of the screen, and the point there. */
private fun DocumentCanvasState.middle(): Pair<Int, Point>? {
    val (page, at) = pagePointAt(Offset(viewport.width / 2f, (viewport.topPadding + viewport.clearBottom) / 2f)) ?: return null
    return page to at
}

/** What the tool does at a point of a page, kept within the page; null for tools that need a pointer. */
private fun CanvasDrawing.placing(pageSizes: List<PageSize>): ((page: Int, at: Point) -> Unit)? {
    val place: (Int, PageSize, Point) -> Unit = typing?.let { typing -> { page, size, at -> typing.placeAt(page, size, at) } }
        ?: noting?.let { noting -> { page, size, at -> noting.onPlace(noting.placedAt(page, size, at)) } }
        ?: stamping?.let { stamping -> { page, size, at -> stamping.onPlace(page, size, at) } }
        ?: return null
    return { page, at ->
        pageSizes.getOrNull(page)?.let { size -> place(page, size, Point(at.x.coerceIn(0f, size.width), at.y.coerceIn(0f, size.height))) }
    }
}

/** Finishes the box being written, or opens one [at] a point of [page], of [size]; a callout points there from a little above. */
private fun CanvasTyping.placeAt(page: Int, size: PageSize, at: Point) {
    if (draft != null) {
        placing.finish()
        return
    }
    val towardsMiddle = if (at.x < size.width / 2) CALLOUT_LENGTH else -CALLOUT_LENGTH
    val text = Point(at.x + towardsMiddle, (at.y - CALLOUT_LENGTH).coerceAtLeast(0f))
    draftFrom(page, size, at, text.takeIf { kind == TextBoxKind.Callout })?.let(placing::open)
}

/** How far a callout's text is from what it points to, in points each way. */
private const val CALLOUT_LENGTH = 72f
