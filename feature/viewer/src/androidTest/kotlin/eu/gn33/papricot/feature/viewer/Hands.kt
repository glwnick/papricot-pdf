// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat

/** A finger, a stylus and a stylus's other end, its eraser, as [Hand]s name them. */
internal const val FINGER: Int = 0
internal const val STYLUS: Int = 1
internal const val ERASER: Int = 2

/**
 * The hands a test uses on [composeRule]'s screen, lifted afterwards: a pointer left down would make the next test's events
 * refused.
 */
internal class Hands(private val composeRule: ComposeContentTestRule) {
    private val made = mutableListOf<Hand>()

    fun new(): Hand = Hand(composeRule).also { made += it }

    fun liftAll() {
        for (hand in made) hand.lift()
    }
}

/**
 * Pointers on the screen, injected in one stream as Android's input sends them: [FINGER], [STYLUS] and [ERASER] say which,
 * each gets the lowest id free as it goes down, and places are in the root's coordinates.
 */
internal class Hand(composeRule: ComposeContentTestRule) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val origin = composeRule.onRoot().fetchSemanticsNode().positionOnScreen
    private val downTime = SystemClock.uptimeMillis()
    private var time = downTime
    private val places = linkedMapOf<Int, Offset>()
    private val pressures = mutableMapOf<Int, Float>()
    private val ids = mutableMapOf<Int, Int>()

    fun stroke(id: Int, from: Offset, to: Offset, pressure: Float = 1f) {
        down(id, from, pressure)
        drag(id, from, to, pressure)
        up(id)
    }

    /** A tap at [at], as short as Android's own. */
    fun tap(id: Int, at: Offset) {
        down(id, at)
        up(id)
    }

    fun down(id: Int, at: Offset, pressure: Float = 1f) {
        ids[id] = generateSequence(0) { it + 1 }.first { it !in ids.values }
        places[id] = at
        pressures[id] = pressure
        send(if (places.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN, id)
    }

    fun drag(id: Int, from: Offset, to: Offset, pressure: Float = pressures.getValue(id)) {
        for (step in 1..STEPS) move(id, from + (to - from) * (step / STEPS.toFloat()), pressure)
    }

    fun move(id: Int, to: Offset, pressure: Float = pressures.getValue(id)) {
        places[id] = to
        pressures[id] = pressure
        send(MotionEvent.ACTION_MOVE, id)
    }

    fun up(id: Int, flags: Int = 0) {
        send(if (places.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, id, flags)
        places.remove(id)
        ids.remove(id)
    }

    /** Lifts every pointer still down, taken back as Android does when a window loses them. */
    fun lift() {
        if (places.isNotEmpty()) cancel()
    }

    fun cancel() {
        send(MotionEvent.ACTION_CANCEL, places.keys.first())
        places.clear()
        ids.clear()
    }

    fun onScreen(at: Offset): android.graphics.Point = android.graphics.Point((origin.x + at.x).toInt(), (origin.y + at.y).toInt())

    private fun send(action: Int, id: Int, flags: Int = 0) {
        time += EVENT_GAP_MS
        val pointers = places.keys.sortedBy { ids.getValue(it) }
        val properties = pointers.map { pointer ->
            MotionEvent.PointerProperties().apply {
                this.id = ids.getValue(pointer)
                toolType = when (pointer) {
                    STYLUS -> MotionEvent.TOOL_TYPE_STYLUS
                    ERASER -> MotionEvent.TOOL_TYPE_ERASER
                    else -> MotionEvent.TOOL_TYPE_FINGER
                }
            }
        }
        val coords = pointers.map { pointer ->
            MotionEvent.PointerCoords().apply {
                x = origin.x + places.getValue(pointer).x
                y = origin.y + places.getValue(pointer).y
                pressure = pressures.getValue(pointer)
                size = 1f
            }
        }
        val indexed = action or (pointers.indexOf(id) shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        // One source for every pointer, as a screen that takes a stylus sends: a new source would cancel the gesture.
        val source = InputDevice.SOURCE_TOUCHSCREEN or InputDevice.SOURCE_STYLUS
        val event = MotionEvent.obtain(
            downTime, time, indexed, pointers.size, properties.toTypedArray(), coords.toTypedArray(),
            0, 0, 1f, 1f, 0, 0, source, flags,
        )
        assertThat(instrumentation.uiAutomation.injectInputEvent(event, true)).isTrue()
        event.recycle()
    }
}

private const val STEPS = 12
private const val EVENT_GAP_MS = 8L
