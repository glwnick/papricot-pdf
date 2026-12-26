// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest

/** The ways to move the row at [index] of [count] without dragging it; [moveTo] puts it at another place. */
internal class RowMoves(val index: Int, val count: Int, val moveTo: (Int) -> Unit)

/** A row in the list: [key] is an [Int] for those that can be dragged; from [top], in pixels, and [height] of them tall. */
internal class RowPlace(val key: Any, val top: Float, val height: Int) {
    val middle: Float get() = top + height / 2f
}

/**
 * The one of [rows] whose place the one called [dragged] takes, held with its middle at [middle]: the furthest whose middle it
 * has passed. Null while it stays.
 */
internal fun rowPassed(rows: List<RowPlace>, dragged: Int, middle: Float): Int? {
    val own = rows.firstOrNull { it.key == dragged } ?: return null
    val others = rows.filter { it.key is Int && it.key != dragged }
    val below = others.lastOrNull { it.top > own.top && middle > it.middle }
    return (below ?: others.firstOrNull { it.top < own.top && middle < it.middle })?.key as Int?
}

/**
 * One row of [list] being dragged by its handle; the others make room as it comes over them, which [moveTo] does: it puts the
 * row called by the first key where the one called by the second is.
 */
@Stable
internal class RowDrag(private val list: LazyListState, private val moveTo: (key: Int, other: Int) -> Unit) {
    /** The key of the row dragged; null while none is. */
    var dragged: Int? by mutableStateOf(null)
        private set

    /** Where the top of the row dragged is, in the list. */
    private var top by mutableFloatStateOf(0f)

    fun start(key: Int) {
        top = (rows().firstOrNull { it.key == key } ?: return).top
        dragged = key
    }

    fun dragBy(pixels: Float) {
        top += pixels
    }

    /** Leaves the row where it is held, also if the finger was gone before the others could make room. */
    fun end() {
        settle()
        dragged = null
    }

    /** How far from its place in the list the row called [key] is drawn. */
    fun offsetOf(key: Int): Float = if (key == dragged) rows().firstOrNull { it.key == key }?.let { top - it.top } ?: 0f else 0f

    /** Where the row dragged belongs now, among those shown. */
    fun place(): Int = rows().indexOfFirst { it.key == dragged }

    /** The row whose place the one dragged is to take now. */
    fun passed(): Int? {
        val key = dragged ?: return null
        val rows = rows()
        return rows.firstOrNull { it.key == key }?.let { rowPassed(rows, key, top + it.height / 2f) }
    }

    /** Moves the row to where it is held now. */
    fun settle() {
        val key = dragged ?: return
        passed()?.let { moveTo(key, it) }
    }

    /** How fast the list scrolls, in pixels a second: faster the further the row dragged is over its [edge]. */
    fun speed(edge: Float): Float {
        val own = rows().firstOrNull { it.key == dragged } ?: return 0f
        val info = list.layoutInfo
        val above = info.viewportStartOffset + info.beforeContentPadding + edge - top
        val below = top + own.height - (info.viewportEndOffset - info.afterContentPadding - edge)
        return when {
            above > 0f && list.canScrollBackward -> -above / edge * EDGE_SPEED * info.viewportSize.height
            below > 0f && list.canScrollForward -> below / edge * EDGE_SPEED * info.viewportSize.height
            else -> 0f
        }
    }

    private fun rows() = list.layoutInfo.visibleItemsInfo.map { RowPlace(it.key, it.offset.toFloat(), it.size) }

    private companion object {
        const val EDGE_SPEED = 1f
    }
}

/** Drags the row called [key] with the element this is on. */
internal fun Modifier.dragsRow(drag: RowDrag, key: Int): Modifier = pointerInput(drag, key) {
    detectVerticalDragGestures(
        onDragStart = { drag.start(key) },
        onDragEnd = drag::end,
        onDragCancel = drag::end,
        onVerticalDrag = { change, amount ->
            change.consume()
            drag.dragBy(amount)
        },
    )
}

/** Has the rows make room for the one [drag] holds, and scrolls [list] while that is at its top or bottom. */
@Composable
internal fun FollowDrag(drag: RowDrag, list: LazyListState) {
    val edge = with(LocalDensity.current) { EDGE.toPx() }
    // After each move and layout, as a quick finger may be further by the time the rows have moved, or back over the same one.
    LaunchedEffect(drag, list) { snapshotFlow { drag.passed() to drag.place() }.collect { drag.settle() } }
    LaunchedEffect(drag, list, edge) {
        // Frames are asked for only while there is somewhere to scroll to.
        snapshotFlow { drag.speed(edge) != 0f }.collectLatest { scrolls ->
            if (!scrolls) return@collectLatest
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val _ = list.scrollBy(drag.speed(edge) * (now - last) / NANOS_A_SECOND)
                last = now
            }
        }
    }
}

private val EDGE = 24.dp
private const val NANOS_A_SECOND = 1_000_000_000f
