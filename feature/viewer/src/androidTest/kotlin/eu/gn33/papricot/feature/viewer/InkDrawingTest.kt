// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.settings.ToolStyle
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Ink as a hand draws it (docs/adr/0040-ink.md): a stylus's pressure, a hand resting on the screen while a stylus draws,
 * touches the system takes back, and the stroke on screen while the stylus is still down. Events are injected as
 * Android's input sends them, several pointers in one stream.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class InkDrawingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fake = FakeDocumentEngine()
    private val sessions = mutableListOf<DocumentSession>()

    /** The fake engine, keeping the sessions it opens, so the tests can read their annotations. */
    private val engine = object : DocumentEngine by fake {
        override suspend fun open(source: DocumentSource, password: DocumentPassword?) =
            fake.open(source, password).also { if (it is OpenResult.Opened) sessions += it.session }
    }
    private lateinit var viewModel: ViewerViewModel
    private val annotating = Annotating(author = "", styles = mapOf(AnnotatingTool.Pen to PEN))

    private val pageOne get() = composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_page_of, 1, PAGES))

    @Before
    fun open() {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            BUDGET_BYTES,
        )
        composeRule.runOnIdle { viewModel.open { FakeDocument(List(PAGES) { FakePage() }).asSource(NAME) } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(
                    state = state,
                    onOpenClick = {},
                    onPasswordSubmit = {},
                    onPasswordCancel = {},
                    onRetry = {},
                    annotating = annotating,
                    onAnnotatingChange = {},
                )
            }
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_page_of, 1, PAGES)), TIMEOUT_MS)
        composeRule.onNodeWithTag(ANNOTATE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ANNOTATE_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
    }

    /** Every hand a test used, lifted afterwards: a pointer left down would make the next test's events refused. */
    private val hands = mutableListOf<Hand>()

    @After
    fun release() {
        for (hand in hands) hand.lift()
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    @Test
    fun aStylusPressingHardDrawsAWiderPenStrokeThanPressingLightly() {
        val page = pageBounds()
        Hand().stroke(STYLUS, at(page, 0.2f, 0.3f), at(page, 0.7f, 0.3f), pressure = 0.2f)
        Hand().stroke(STYLUS, at(page, 0.2f, 0.5f), at(page, 0.7f, 0.5f), pressure = 1f)

        val (light, hard) = awaitAnnotations(2).map { it.content.bounds.height }
        // Pressed hard, a pen is half as wide again.
        assertNear(light, PEN.width)
        assertNear(hard, PEN.width * 1.5f)
    }

    @Test
    fun aFingerDrawsThePensWidthHoweverHardItPresses() {
        val page = pageBounds()
        Hand().stroke(FINGER, at(page, 0.2f, 0.3f), at(page, 0.7f, 0.3f), pressure = 0.2f)
        Hand().stroke(FINGER, at(page, 0.2f, 0.5f), at(page, 0.7f, 0.5f), pressure = 1f)

        for (ink in awaitAnnotations(2)) assertNear(ink.content.bounds.height, PEN.width)
    }

    @Test
    fun aStylusComingDownTakesOverFromAHandThatWasDrawing() {
        val page = pageBounds()
        val hand = Hand()
        hand.down(FINGER, at(page, 0.3f, 0.8f))
        hand.move(FINGER, at(page, 0.35f, 0.82f))
        hand.down(STYLUS, at(page, 0.2f, 0.3f))
        hand.drag(STYLUS, at(page, 0.2f, 0.3f), at(page, 0.7f, 0.3f))
        hand.up(STYLUS)
        hand.move(FINGER, at(page, 0.5f, 0.6f))
        hand.up(FINGER)

        val ink = awaitAnnotations(1).single()
        assertNear(ink.content.bounds.let { (it.top + it.bottom) / 2f }, pointsOf(page, at(page, 0f, 0.3f)).y)
        assertThat(pageBounds()).isEqualTo(page)
    }

    @Test
    fun aHandTouchingWhileAStylusDrawsMovesNothingUntilItLifts() {
        val page = pageBounds()
        val hand = Hand()
        hand.down(STYLUS, at(page, 0.2f, 0.3f))
        hand.drag(STYLUS, at(page, 0.2f, 0.3f), at(page, 0.4f, 0.3f))
        hand.down(FINGER, at(page, 0.5f, 0.8f))
        hand.drag(STYLUS, at(page, 0.4f, 0.3f), at(page, 0.7f, 0.3f))
        hand.drag(FINGER, at(page, 0.5f, 0.8f), at(page, 0.5f, 0.2f))
        hand.up(STYLUS)
        hand.drag(FINGER, at(page, 0.5f, 0.2f), at(page, 0.5f, 0.9f))
        hand.up(FINGER)

        val ink = awaitAnnotations(1).single()
        // The stylus's line, from where it went down to where it lifted, and nothing of the hand's.
        val line = ink.content.ink.single()
        assertNear(line.first().x, pointsOf(page, at(page, 0.2f, 0f)).x)
        assertNear(line.last().x, pointsOf(page, at(page, 0.7f, 0f)).x)
        for (point in line) assertNear(point.y, pointsOf(page, at(page, 0f, 0.3f)).y)
        assertThat(pageBounds()).isEqualTo(page)
    }

    @Test
    fun aStrokeTheSystemTakesBackLeavesNothing() {
        val page = pageBounds()
        val cancelled = Hand()
        cancelled.down(FINGER, at(page, 0.2f, 0.3f))
        cancelled.drag(FINGER, at(page, 0.2f, 0.3f), at(page, 0.7f, 0.3f))
        cancelled.cancel()
        // Android marks a lift it finds was a palm from Android 13 on; before, the flag is never sent.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val palm = Hand()
            palm.down(FINGER, at(page, 0.2f, 0.4f))
            palm.drag(FINGER, at(page, 0.2f, 0.4f), at(page, 0.7f, 0.4f))
            palm.up(FINGER, flags = MotionEvent.FLAG_CANCELED)
        }
        Hand().stroke(FINGER, at(page, 0.2f, 0.5f), at(page, 0.7f, 0.5f))

        // Strokes are added in order: the last one alone means the others never were.
        val ink = awaitAnnotations(1).single()
        assertNear(ink.content.bounds.let { (it.top + it.bottom) / 2f }, pointsOf(page, at(page, 0f, 0.5f)).y)
    }

    @Test
    fun whileTheStylusIsStillDownItsStrokeIsOnScreen() {
        val page = pageBounds()
        val hand = Hand()
        val from = at(page, 0.2f, 0.4f)
        val to = at(page, 0.7f, 0.4f)
        hand.down(STYLUS, from)
        hand.drag(STYLUS, from, to)
        composeRule.waitForIdle()

        // Drawn by ink's own thread, which the test's idling does not wait for.
        val middle = hand.onScreen((from + to) / 2f)
        composeRule.waitUntil(TIMEOUT_MS) { inkAround(middle) }
        hand.up(STYLUS)
        assertThat(awaitAnnotations(1)).hasSize(1)
    }

    @Test
    fun aStrokeStillBeingDrawnStaysOffTheBarOverThePage() {
        // Two fingers move the document up, so the first page lies under the top bar.
        composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performTouchInput {
            down(0, center)
            down(1, center + Offset(SPREAD, 0f))
            repeat(STEPS) {
                moveBy(0, Offset(0f, -SCROLL_STEP), delayMillis = 0)
                moveBy(1, Offset(0f, -SCROLL_STEP))
            }
            up(0)
            up(1)
        }
        composeRule.waitForIdle()
        val bar = composeRule.onNodeWithTag(ANNOTATE_TOP_BAR_TAG).fetchSemanticsNode().boundsInRoot
        val page = pageBounds()
        // Bounds on screen are cut where the canvas ends: the page reaches up into the bar.
        assertThat(page.top).isLessThan(bar.bottom)
        val hand = Hand()
        val from = Offset(page.left + page.width * 0.3f, bar.bottom + BELOW_BAR)
        val under = Offset(page.left + page.width * 0.5f, (bar.top + bar.bottom) / 2f)
        hand.down(STYLUS, from)
        hand.drag(STYLUS, from, under)
        composeRule.waitForIdle()

        // Drawn up to the bar's edge, and not over it.
        val edge = from + (under - from) * ((from.y - bar.bottom - RADIUS * 2) / (from.y - under.y))
        composeRule.waitUntil(TIMEOUT_MS) { inkAround(hand.onScreen(edge)) }
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val inBar = (bar.top.toInt() until bar.bottom.toInt()).flatMap { y ->
            (page.left.toInt() until page.right.toInt()).map { x -> hand.onScreen(Offset(x.toFloat(), y.toFloat())) }
        }.count { isNear(shot.getPixel(it.x, it.y), OPAQUE or PEN.color) }
        shot.recycle()
        assertWithMessage("pixels of the stroke over the bar").that(inBar).isEqualTo(0)
        hand.up(STYLUS)
        assertThat(awaitAnnotations(1)).hasSize(1)
    }

    /** Whether the screen shows the pen's color within [RADIUS] pixels of [place]. */
    private fun inkAround(place: android.graphics.Point): Boolean {
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val near = (-RADIUS..RADIUS).flatMap { dy -> (-RADIUS..RADIUS).map { dx -> shot.getPixel(place.x + dx, place.y + dy) } }
        shot.recycle()
        return near.any { isNear(it, OPAQUE or PEN.color) }
    }

    /**
     * Pointers on the screen, injected in one stream as Android's input sends them: [FINGER] and [STYLUS] say which,
     * each gets the lowest id free as it goes down, and places are in the root's coordinates.
     */
    private inner class Hand {
        init {
            hands += this
        }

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
                    toolType = if (pointer == STYLUS) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER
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

    /** The place [x] and [y] of the way across and down [page], in the root's coordinates. */
    private fun at(page: Rect, x: Float, y: Float) = Offset(page.left + page.width * x, page.top + page.height * y)

    /** [place] on [page] in points of the page. */
    private fun pointsOf(page: Rect, place: Offset): Offset = (place - page.topLeft) / (page.width / A4_WIDTH)

    private fun pageBounds(): Rect = pageOne.fetchSemanticsNode().boundsInRoot

    /** The annotations on every page, in page order. */
    private fun annotations(): List<Annotation> = runBlocking { (0 until PAGES).flatMap { sessions.single().annotations(PageIndex(it)) } }

    private fun awaitAnnotations(count: Int): List<Annotation> {
        composeRule.waitUntil(TIMEOUT_MS) { annotations().size >= count }
        composeRule.waitForIdle()
        return annotations().also { assertThat(it).hasSize(count) }
    }

    private fun assertNear(actual: Float, expected: Float) {
        assertWithMessage("$actual is near $expected").that(abs(actual - expected)).isLessThan(POINT_TOLERANCE)
    }

    private fun isNear(color: Int, expected: Int): Boolean =
        (0..16 step 8).all { shift -> abs((color ushr shift and BYTE) - (expected ushr shift and BYTE)) <= COLOR_TOLERANCE }

    private companion object {
        const val NAME = "ink.pdf"
        const val PAGES = 3
        const val FINGER = 0
        const val STYLUS = 1
        val PEN = ToolStyle(color = 0x1565C0, width = 8f, opacity = 1f)
        const val STEPS = 12
        const val EVENT_GAP_MS = 8L
        const val A4_WIDTH = 595f
        const val POINT_TOLERANCE = 1f
        const val RADIUS = 3
        const val SPREAD = 200f
        const val SCROLL_STEP = 40f
        const val BELOW_BAR = 120f
        const val OPAQUE = -0x1000000
        const val BYTE = 0xFF
        const val COLOR_TOLERANCE = 24
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
