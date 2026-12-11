// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/**
 * Selects text: a long press selects the word under the finger and, dragged on, more words; a handle changes its end of the
 * selection letter by letter. Near an edge of the screen the document moves on under the finger. The texts it takes to show the
 * selection on the [visiblePages] are read once the [renderer] has drawn them and they have stayed for a moment, so they cost a
 * fling nothing; while the reader changes the selection, at once.
 */
@Composable
internal fun Modifier.selectText(
    canvas: DocumentCanvasState,
    selection: TextSelection?,
    visiblePages: State<List<Int>>,
    touches: TouchRecord,
    renderer: PageRenderer<*>,
): Modifier {
    if (selection == null) return this
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(selection, canvas, renderer) {
        snapshotFlow { Triple(visiblePages.value, selection.selected?.pages, selection.isDragging) }
            .collectLatest { (pages, selected, isDragging) ->
                if (selected != null && !isDragging) {
                    renderer.awaitView()
                    delay(SETTLED_MS)
                }
                selection.show(pages)
            }
    }
    val drag = remember(canvas, selection, scope, density, haptics) { SelectionDrag(canvas, selection, scope, density, haptics) }
    return pointerInput(drag) { selectText(drag, touches) }
}

private const val SETTLED_MS = 100L

/** Looks at touches before what is on the pages and before the document does, which then leave them alone. */
private suspend fun PointerInputScope.selectText(drag: SelectionDrag, touches: TouchRecord) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, PointerEventPass.Initial)
    touches.isSelecting = false
    drag.giveUpWaiting()
    if (drag.takeHandle(down.position)) down.consume() else drag.awaitLongPress(down.position, viewConfiguration.longPressTimeoutMillis)
    var isLongPress = false
    try {
        do {
            // Before any other finger and any move that others could take for theirs.
            touches.isSelecting = drag.isActive
            val event = awaitPointerEvent(PointerEventPass.Initial)
            touches.isSelecting = drag.isActive
            val change = event.changes.firstOrNull { it.id == down.id }
            val isStill = change != null && event.changes.size == 1 &&
                (change.position - down.position).getDistance() <= viewConfiguration.touchSlop
            if (drag.isActive) {
                if (change?.pressed == true) drag.moveTo(change.position)
                event.changes.forEach { it.consume() }
            } else if (!isStill) {
                break
            } else if (!change.pressed && drag.isFindingWord) {
                // Not a tap: the word comes as soon as the page's text is read.
                isLongPress = true
                change.consume()
            }
        } while (event.changes.any { it.pressed })
    } finally {
        if (!isLongPress) drag.giveUpWaiting()
        drag.end()
    }
}

/** One touch that selects text. */
private class SelectionDrag(
    private val canvas: DocumentCanvasState,
    private val selection: TextSelection,
    private val scope: CoroutineScope,
    private val density: Density,
    private val haptics: HapticFeedback,
) {
    /** The word the drag began with, which stays selected; null when it is of a handle. */
    private var firstWord: SelectedText? = null

    /** The end that stays where it is while the reader drags the other one's handle. */
    private var fixed = TextPlace(0, 0)

    /** From the finger to the middle of the line at the handle, so the selection does not jump as the finger takes hold. */
    private var toText = Offset.Zero
    private var from = Offset.Zero
    private var finger: Offset by mutableStateOf(Offset.Zero)
    private var waiting: Job? = null
    private var dragging: Job? = null

    val isActive: Boolean get() = dragging != null

    /** Whether the touch was long enough to select a word, which is still to be found. */
    var isFindingWord = false
        private set
    private var isTouching = false

    /** Whether there is a handle at [position], which then follows the finger. */
    fun takeHandle(position: Offset): Boolean {
        val selected = selection.selected ?: return false
        val places = SelectionEnd.entries.mapNotNull { with(density) { handlePlace(selection, canvas, it) } }
        val place = places.minByOrNull { (it.middle - position).getDistance() }
        if (place == null || (place.middle - position).getDistance() > with(density) { HANDLE_TOUCH_SIZE.toPx() } / 2) return false
        isTouching = true
        firstWord = null
        fixed = if (place.end == SelectionEnd.Start) selected.end else selected.start
        selection.heldEnd = place.end
        begin(position, place.text - position)
        return true
    }

    /** Selects the word at [position] after [timeout] milliseconds, unless the touch ends or moves on before ([giveUpWaiting]). */
    fun awaitLongPress(position: Offset, timeout: Long) {
        isTouching = true
        waiting = scope.launch {
            delay(timeout)
            isFindingWord = true
            val word = wordAt(position)
            isFindingWord = false
            if (word == null) return@launch
            firstWord = word
            selection.select(word)
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            if (isTouching) begin(position, Offset.Zero)
        }
    }

    private suspend fun wordAt(position: Offset): SelectedText? {
        val (page, point) = canvas.pagePointAt(position) ?: return null
        return selection.wordAt(page, point, with(density) { REACH.toPx() } / canvas.pointScale(page))
    }

    /** The touch is none that selects a word, or another one begins. */
    fun giveUpWaiting() {
        waiting?.cancel()
        isFindingWord = false
    }

    private fun begin(position: Offset, toText: Offset) {
        canvas.stopAnimation()
        from = position
        finger = position
        this.toText = toText
        selection.isDragging = true
        val start = canvas.camera
        dragging = scope.launch {
            launch { moveAtEdges() }
            // The text under a finger that rests changes as the document moves.
            snapshotFlow { finger to canvas.camera }.collect { (finger, _) -> if (finger != from || canvas.camera != start) follow() }
        }
    }

    fun moveTo(position: Offset) {
        finger = position
    }

    /** The selection goes to where the finger is now. */
    private suspend fun follow() {
        val (page, point) = canvas.pagePointAt(finger + toText) ?: return
        val word = firstWord
        if (word != null) {
            selection.wordAt(page, point, Float.MAX_VALUE)?.let { selection.select(word + it) }
            return
        }
        val place = selection.placeAt(page, point)
        val selected = SelectedText.between(fixed, place) ?: return
        if (selected == selection.selected) return
        selection.select(selected)
        selection.heldEnd = if (place < fixed) SelectionEnd.Start else SelectionEnd.End
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    /** Near an edge of the screen, the faster the nearer, but only if the finger went there. */
    private suspend fun moveAtEdges() = snapshotFlow { pull() }.collectLatest { pull ->
        if (pull == Offset.Zero) return@collectLatest
        val speed = with(density) { MAX_SPEED.toPx() }
        var last = withFrameNanos { it }
        var stopped = 0f
        while (true) {
            val now = withFrameNanos { it }
            val seconds = (now - last) / NANOS_PER_SECOND
            last = now
            val moved = canvas.scrollWithinRow(pull.x * speed * seconds, pull.y * speed * seconds)
            // In paged flow, the bottom of a row leads to the next one, after a moment to stop there.
            stopped = if (pull.y == 0f || moved.y != 0f) 0f else stopped + seconds
            if (stopped > TURN_AFTER_SECONDS && canvas.layout?.axis == DocumentLayout.Axis.Horizontal) {
                canvas.scrollByScreen(forward = pull.y > 0)
                stopped = 0f
            }
        }
    }

    /** How strongly the edges near the finger pull, from -1 to 1. */
    private fun pull(): Offset {
        val viewport = canvas.viewport
        val zone = with(density) { EDGE.toPx() }
        return Offset(
            pull(finger.x, from.x, 0f, viewport.width.toFloat(), min(zone, viewport.width * MAX_EDGE)),
            pull(
                finger.y,
                from.y,
                viewport.topPadding.toFloat(),
                viewport.clearBottom.toFloat(),
                min(zone, max(1f, (viewport.clearBottom - viewport.topPadding) * MAX_EDGE))
            ),
        )
    }

    private fun pull(at: Float, from: Float, start: Float, end: Float, zone: Float): Float {
        val startZone = min(start + zone, from)
        val endZone = max(end - zone, from)
        return when {
            at < startZone -> -min(1f, (startZone - at) / zone)
            at > endZone -> min(1f, (at - endZone) / zone)
            else -> 0f
        }
    }

    /** The touch is over, or was for something else. */
    fun end() {
        isTouching = false
        val wasDragging = dragging ?: return
        dragging = null
        wasDragging.cancel()
        selection.heldEnd = null
        scope.launch {
            // Where the finger left, if that was not reached yet.
            if (finger != from) follow()
            selection.heldEnd = null
            if (!isActive) selection.isDragging = false
        }
    }

    private companion object {
        /** How far from a word a long press still selects it. */
        val REACH = 12.dp

        /** At the edges of the screen, where the document moves on, at most this share of it. */
        val EDGE = 48.dp
        const val MAX_EDGE = 0.2f

        /** In a second. */
        val MAX_SPEED = 900.dp
        const val TURN_AFTER_SECONDS = 0.7f
        const val NANOS_PER_SECOND = 1e9f
    }
}
