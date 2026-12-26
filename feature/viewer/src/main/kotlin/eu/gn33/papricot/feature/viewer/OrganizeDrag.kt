// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest

/** A page's place on screen: page [index] in [bounds]. */
internal class PageCell(val index: Int, val bounds: IntRect)

/** Where pages dragged go: before the page now at [before]; shown at the start or, [atEnd], at the end of [cell]. */
internal data class DropPlace(val before: Int, val cell: Int, val atEnd: Boolean)

/** The place among [cells] nearest to [finger], in pages that run from right to left if [rightToLeft] says so; null without any. */
internal fun dropPlace(finger: Offset, cells: List<PageCell>, rightToLeft: Boolean): DropPlace? {
    // The row first, so a finger beside the last page of a row that is not full stays in it.
    val nearest = cells.minWithOrNull(
        compareBy<PageCell> { outside(finger.y, it.bounds.top, it.bounds.bottom) }
            .thenBy { outside(finger.x, it.bounds.left, it.bounds.right) }
    ) ?: return null
    val atEnd = (finger.x > nearest.bounds.center.x) != rightToLeft
    return DropPlace(if (atEnd) nearest.index + 1 else nearest.index, nearest.index, atEnd)
}

private fun outside(at: Float, from: Int, to: Int): Float = if (at < from) from - at else if (at > to) at - to else 0f

/**
 * How fast the pages scroll, in screen heights a second, for a finger at [y] of [height] pixels: not at all but within
 * [edge] of the top or bottom, where they go faster the nearer it is; negative towards the start.
 */
internal fun edgeSpeed(y: Float, height: Int, edge: Float): Float {
    val reach = minOf(edge, height / 2f)
    if (reach <= 0f) return 0f
    val fromTop = (reach - y) / reach
    val fromBottom = (y - (height - reach)) / reach
    return if (fromTop > 0f) -fromTop.coerceAtMost(1f) * EDGE_SPEED else fromBottom.coerceIn(0f, 1f) * EDGE_SPEED
}

/**
 * Pages of [mode] being dragged over the [grid] that shows them, one item each. A page that is not selected is dragged
 * alone; one that is takes the others selected with it.
 */
@Stable
internal class PageDrag(private val mode: OrganizeMode, private val grid: LazyGridState, private val rightToLeft: () -> Boolean) {
    // By their ids, as an undo or an edit on its way may move the pages under the finger.
    private val taken = PageSelection(mode::pageIds, mutableStateOf(emptySet()))
    private var heldId: Int by mutableIntStateOf(0)

    /** The pages being dragged; empty while none are. */
    val pages: List<Int> get() = taken.pages

    /** The page the finger took; null once it is gone from the document. */
    val held: Int? get() = mode.pageIds.pageOf(heldId)

    var finger: Offset by mutableStateOf(Offset.Zero)

    val isActive: Boolean get() = pages.isNotEmpty()

    /** Where the pages go if they are let go now; null where they already are. */
    val place: DropPlace? by derivedStateOf {
        if (!isActive) null else dropPlace(finger, grid.cells(), rightToLeft())?.takeUnless { staysPut(pages, it.before) }
    }

    /** Takes the page at [at]; false if there is none. */
    fun start(at: Offset): Boolean {
        val page = grid.cells().firstOrNull { it.bounds.contains(at) }?.index ?: return false
        val selected = mode.selection.pages
        heldId = mode.pageIds.idOf(page)
        finger = at
        taken.setTo(if (page in selected) selected else listOf(page))
        return true
    }

    /** Lets the pages go where they are; one only held where it was is selected. */
    fun drop() {
        val moved = pages
        val to = place
        val stayed = held?.takeIf { dropPlace(finger, grid.cells(), rightToLeft())?.cell == it }
        taken.clear()
        if (to != null) mode.move(moved, to.before) else if (stayed != null) mode.selection.select(stayed)
    }

    fun cancel() = taken.clear()
}

private fun IntRect.contains(at: Offset): Boolean = at.x >= left && at.x < right && at.y >= top && at.y < bottom

private fun LazyGridState.cells(): List<PageCell> = layoutInfo.visibleItemsInfo.map { PageCell(it.index, IntRect(it.offset, it.size)) }

/**
 * Drags pages with a finger or pen held on one for a moment, or with a mouse at once; [onTaken] runs as one is taken. A
 * drag's events are taken before the pages see them, so letting go is no tap, and the grid does not scroll with it.
 */
internal fun Modifier.dragsPages(drag: PageDrag, onTaken: () -> Unit): Modifier = pointerInput(drag) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (awaitTaken(down) && drag.start(down.position)) {
            onTaken()
            try {
                if (follow(down.id) { drag.finger = it }) drag.drop()
            } finally {
                drag.cancel()
            }
        }
    }
}

/** Whether the pointer that went [down] takes what it is on: held still for a long press, or a mouse's moved. */
private suspend fun AwaitPointerEventScope.awaitTaken(down: PointerInputChange): Boolean {
    var moved = false
    var ended = false
    val _ = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        while (!moved && !ended) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id }
            // A second finger is no hold.
            ended = change == null || !change.pressed || event.changes.size > 1
            moved = change != null && (change.position - down.position).getDistance() > viewConfiguration.touchSlop
        }
    }
    return if (moved) !ended && down.type == PointerType.Mouse else !ended
}

/** Gives [onMove] the places of the pointer [id] until it is lifted; false if it was taken away instead. */
private suspend fun AwaitPointerEventScope.follow(id: PointerId, onMove: (Offset) -> Unit): Boolean {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.firstOrNull { it.id == id } ?: return false
        // Android takes a gesture back with a lift that is consumed already.
        val taken = change.isConsumed
        event.changes.forEach { it.consume() }
        if (!change.pressed) return !taken
        onMove(change.position)
    }
}

/** Scrolls [grid] while the [drag] is near its top or bottom, the faster the nearer. */
@Composable
internal fun ScrollAtEdges(drag: PageDrag, grid: LazyGridState) {
    val edge = with(LocalDensity.current) { EDGE.toPx() }
    LaunchedEffect(drag, grid) {
        val speed = { edgeSpeed(drag.finger.y, grid.layoutInfo.viewportSize.height, edge) }
        // Frames are asked for only while there is somewhere to scroll to.
        val scrolls = {
            val by = if (drag.isActive) speed() else 0f
            if (by > 0f) grid.canScrollForward else by < 0f && grid.canScrollBackward
        }
        snapshotFlow(scrolls).collectLatest { on ->
            if (!on) return@collectLatest
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val _ = grid.scrollBy(speed() * grid.layoutInfo.viewportSize.height * (now - last) / NANOS_A_SECOND)
                last = now
            }
        }
    }
}

private val EDGE = 72.dp

/** Screen heights a second at the very edge: a document of 1,000 pages passes in half a minute on a phone. */
private const val EDGE_SPEED = 2.5f
private const val NANOS_A_SECOND = 1_000_000_000f
