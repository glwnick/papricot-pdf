// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlin.math.abs
import kotlin.math.pow

/**
 * Drag to scroll and pinch to zoom, as one gesture: zooming follows the fingers' spread around their center, and a
 * drag that lets go keeps moving (a fling). A pinch ends without a fling, so lifting the fingers does not throw the
 * page. [onMove] runs when the fingers start moving the document; [touches] tells taps that stopped a fling.
 */
internal suspend fun PointerInputScope.dragAndPinch(
    state: DocumentCanvasState,
    scope: CoroutineScope,
    decay: DecayAnimationSpec<Offset>,
    touches: TouchRecord,
    onMove: () -> Unit,
) {
    val maxVelocity = viewConfiguration.maximumFlingVelocity
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        touches.stoppedMotion = state.stopAnimation()
        touches.isTouching = true
        val velocity = FingerVelocity(down)
        val slop = GestureSlop(viewConfiguration.touchSlop)
        var pinched = false
        do {
            val event = awaitPointerEvent()
            if (touches.isSelecting || touches.isDrawing) continue
            val wasPassed = slop.passed
            val zoom = slop.zoomToApply(event)
            if (zoom != null) {
                if (!wasPassed) onMove()
                if (zoom != 1f) {
                    pinched = true
                    state.zoomBy(zoom, event.calculateCentroid(useCurrent = false))
                }
                val pan = event.calculatePan()
                if (pan != Offset.Zero) state.scrollBy(-pan.x, -pan.y)
                // Also of a finger that rests: what is under it must not take its going for a tap.
                event.changes.forEach { it.consume() }
            }
            velocity.add(event)
        } while (event.changes.any { it.pressed })
        touches.isTouching = false
        if (touches.isSelecting) {
            // The text selection moves the document itself, where it has to.
        } else if (pinched) {
            state.endZoom()
            // In paged flow a pinch that ends between two rows settles on one, as a drag does.
            if (state.layout?.axis == DocumentLayout.Axis.Horizontal) state.release(scope, Velocity.Zero, decay)
        } else if (slop.passed) {
            val fling = velocity.calculate(maxVelocity)
            state.release(scope, Velocity(-fling.x, -fling.y), decay)
        }
    }
}

/** Whether the latest touch stopped a fling or zoom animation: such a touch is not a tap on the document. */
internal class TouchRecord {
    var stoppedMotion: Boolean = false

    /** Whether fingers are on the canvas, so what is clicked now is clicked by them, not by a key or TalkBack. */
    var isTouching: Boolean = false

    /** Whether the touch selects text, so it does not move the document. */
    var isSelecting: Boolean = false

    /** Whether the touch draws a stroke, so it does not move the document (docs/adr/0038-annotate-mode.md). */
    var isDrawing: Boolean = false
}

/**
 * Whether the fingers have moved far enough to be a gesture rather than a tap. The page stays under the fingers: the
 * spread before the slop counts once it is passed. A drag, like any scrollable, starts only after it, so the page
 * does not jump.
 */
private class GestureSlop(private val slop: Float) {
    var passed = false
        private set
    private var zoomSoFar = 1f
    private var panSoFar = Offset.Zero

    /** The zoom [event] applies, or null while the fingers are still within the slop. */
    fun zoomToApply(event: PointerEvent): Float? {
        val zoom = event.calculateZoom()
        if (passed) return zoom
        zoomSoFar *= zoom
        panSoFar += event.calculatePan()
        passed = abs(1 - zoomSoFar) * event.calculateCentroidSize(useCurrent = false) > slop || panSoFar.getDistance() > slop
        return if (passed) zoomSoFar else null
    }
}

/** The velocity of one finger; when it lifts, another one takes over from scratch. */
private class FingerVelocity(down: PointerInputChange) {
    private val tracker = VelocityTracker().apply { addPointerInputChange(down) }
    private var tracked = down.id

    fun add(event: PointerEvent) {
        val pressed = event.changes.filter { it.pressed }
        if (pressed.isNotEmpty() && pressed.none { it.id == tracked }) {
            tracked = pressed.first().id
            tracker.resetTracking()
        }
        event.changes.firstOrNull { it.id == tracked }?.let(tracker::addPointerInputChange)
    }

    fun calculate(maximum: Float): Velocity = tracker.calculateVelocity(Velocity(maximum, maximum))
}

/** Mouse wheel and touchpad scrolling; with Ctrl held, zooming around the pointer. [onMove] runs on every notch. */
internal suspend fun PointerInputScope.mouseWheel(state: DocumentCanvasState, scrollFactor: Float, onMove: () -> Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull()
            if (event.type == PointerEventType.Scroll && change != null) {
                onMove()
                val delta = change.scrollDelta
                if (event.keyboardModifiers.isCtrlPressed) {
                    state.zoomBy(WHEEL_ZOOM_STEP.pow(-delta.y), change.position)
                    state.endZoom()
                } else {
                    state.wheel(delta.x * scrollFactor, delta.y * scrollFactor)
                }
                change.consume()
            }
        }
    }
}

/** Zoom change per mouse wheel notch with Ctrl held. */
private const val WHEEL_ZOOM_STEP = 1.1f

/**
 * A mouse wheel or touchpad scroll of ([dx], [dy]) screen pixels: it scrolls, except in paged flow, where a wheel
 * that cannot scroll the row on screen any further turns it instead.
 */
private fun DocumentCanvasState.wheel(dx: Float, dy: Float) {
    val layout = layout ?: return
    val moved = scrollBy(dx, dy)
    if (layout.axis == DocumentLayout.Axis.Horizontal && dy != 0f && abs(moved.y) < WHEEL_STOPPED) scrollByScreen(forward = dy > 0)
}

/** Below this many pixels, a wheel scroll did not move the row. */
private const val WHEEL_STOPPED = 0.5f
