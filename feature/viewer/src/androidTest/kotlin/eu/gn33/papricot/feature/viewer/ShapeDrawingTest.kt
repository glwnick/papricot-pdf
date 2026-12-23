// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Shapes drawn with the shape tool of annotate mode, by dragging and by tapping corners (docs/adr/0041-shapes.md). */
@RunWith(AndroidJUnit4::class)
class ShapeDrawingTest {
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
    private var annotating by mutableStateOf(Annotating(author = AUTHOR))
    private val hands = Hands(composeRule)

    private val pageOne get() = composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_page_of, 1, PAGES))

    @Before
    fun open() {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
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
                    onAnnotatingChange = { change -> annotating = change(annotating) },
                )
            }
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_page_of, 1, PAGES)), TIMEOUT_MS)
        composeRule.onNodeWithTag(ANNOTATE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ANNOTATE_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_shapes)).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    @After
    fun release() {
        hands.liftAll()
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    @Test
    fun draggingDrawsARectangleBetweenWhereItWentDownAndLiftedInTheShippedStyle() {
        val page = pageBounds()
        hands.new().stroke(FINGER, at(page, 0.6f, 0.4f), at(page, 0.2f, 0.2f))

        val drawn = awaitAnnotations(1).single().content
        assertThat(drawn.kind).isEqualTo(AnnotationKind.Square)
        assertNearPoint(Point(drawn.bounds.left, drawn.bounds.top), pointsOf(page, at(page, 0.2f, 0.2f)))
        assertNearPoint(Point(drawn.bounds.right, drawn.bounds.bottom), pointsOf(page, at(page, 0.6f, 0.4f)))
        val shipped = AnnotatingTool.Rectangle.shipped
        assertThat(drawn.color).isEqualTo(shipped.color)
        assertThat(drawn.borderWidth).isEqualTo(shipped.width)
        assertThat(drawn.interiorColor).isNull()
        assertThat(drawn.author).isEqualTo(AUTHOR)
    }

    @Test
    fun aTapDrawsNoDraggedShape() {
        val page = pageBounds()
        hands.new().tap(FINGER, at(page, 0.5f, 0.3f))
        hands.new().stroke(FINGER, at(page, 0.2f, 0.6f), at(page, 0.4f, 0.7f))

        // Shapes are added in order: the dragged one alone means the tap made none.
        assertThat(awaitAnnotations(1).single().content.kind).isEqualTo(AnnotationKind.Square)
    }

    @Test
    fun anArrowGetsTheEndsTheStyleSheetGivesIt() {
        openStyleSheet()
        choose(string(R.string.viewer_shape_arrow))
        // Line start comes before line end, and each offers every ending.
        val closed = composeRule.onAllNodesWithContentDescription(string(R.string.viewer_ending_closed_arrow))
        closed[0].performScrollTo().performClick()
        composeRule.onAllNodesWithContentDescription(string(R.string.viewer_ending_slash))[1].performScrollTo().performClick()
        closeStyleSheet()

        val page = pageBounds()
        hands.new().stroke(FINGER, at(page, 0.2f, 0.5f), at(page, 0.7f, 0.3f))

        val drawn = awaitAnnotations(1).single().content
        assertThat(drawn.kind).isEqualTo(AnnotationKind.Line)
        assertThat(drawn.lineStart).isEqualTo(LineEnding.ClosedArrow)
        assertThat(drawn.lineEnd).isEqualTo(LineEnding.Slash)
        assertNearPoint(checkNotNull(drawn.line).start, pointsOf(page, at(page, 0.2f, 0.5f)))
        assertNearPoint(checkNotNull(drawn.line).end, pointsOf(page, at(page, 0.7f, 0.3f)))
    }

    @Test
    fun aFilledCloudIsDrawnCornerByCornerAndClosedOnItsFirstCorner() {
        openStyleSheet()
        choose(string(R.string.viewer_shape_cloud))
        // The second "Yellow" is the fill's, after the border's colors.
        composeRule.onAllNodesWithContentDescription(string(R.string.viewer_color_yellow))[1].performScrollTo().performClick()
        closeStyleSheet()
        assertThat(annotating.shape).isEqualTo(AnnotatingTool.Cloud)

        val page = pageBounds()
        val corners = listOf(at(page, 0.2f, 0.2f), at(page, 0.7f, 0.25f), at(page, 0.5f, 0.6f))
        assertHint(R.string.viewer_shape_hint_corners)
        for (corner in corners) hands.new().tap(FINGER, corner)
        composeRule.waitForIdle()
        assertHint(R.string.viewer_shape_hint_close)
        assertThat(annotations()).isEmpty()
        hands.new().tap(FINGER, corners.first())

        val drawn = awaitAnnotations(1).single().content
        assertThat(drawn.kind).isEqualTo(AnnotationKind.Polygon)
        assertThat(drawn.cloudiness).isGreaterThan(0f)
        assertThat(drawn.interiorColor).isEqualTo(YELLOW)
        assertThat(drawn.vertices).hasSize(corners.size)
        for ((vertex, corner) in drawn.vertices.zip(corners)) assertNearPoint(vertex, pointsOf(page, corner))
    }

    @Test
    fun connectedLinesFinishOnTheirLastCornerAndUndoTakesBackACornerFirst() {
        openStyleSheet()
        choose(string(R.string.viewer_shape_polyline))
        closeStyleSheet()

        val page = pageBounds()
        val corners = listOf(at(page, 0.2f, 0.2f), at(page, 0.4f, 0.5f), at(page, 0.6f, 0.2f), at(page, 0.8f, 0.5f))
        for (corner in corners) hands.new().tap(FINGER, corner)
        composeRule.waitForIdle()
        assertHint(R.string.viewer_shape_hint_finish)
        // Undo takes back the last corner, not the edit before it.
        composeRule.onNodeWithContentDescription(string(R.string.viewer_undo)).performClick()
        hands.new().tap(FINGER, corners[2])

        val drawn = awaitAnnotations(1).single().content
        assertThat(drawn.kind).isEqualTo(AnnotationKind.PolyLine)
        assertThat(drawn.vertices).hasSize(3)
        for ((vertex, corner) in drawn.vertices.zip(corners)) assertNearPoint(vertex, pointsOf(page, corner))
    }

    @Test
    fun choosingAnotherToolFinishesThePolygonBeingDrawn() {
        openStyleSheet()
        choose(string(R.string.viewer_shape_polygon))
        closeStyleSheet()

        val page = pageBounds()
        for (corner in listOf(at(page, 0.2f, 0.2f), at(page, 0.7f, 0.25f), at(page, 0.5f, 0.6f))) hands.new().tap(FINGER, corner)
        composeRule.waitForIdle()
        assertThat(annotations()).isEmpty()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_pen)).performScrollTo().performClick()

        val drawn = awaitAnnotations(1).single().content
        assertThat(drawn.kind).isEqualTo(AnnotationKind.Polygon)
        assertThat(drawn.cloudiness).isEqualTo(0f)
        assertThat(drawn.vertices).hasSize(3)
    }

    @Test
    fun undoingEveryCornerLeavesNothingToDraw() {
        openStyleSheet()
        choose(string(R.string.viewer_shape_polygon))
        closeStyleSheet()
        val undo = composeRule.onNodeWithContentDescription(string(R.string.viewer_undo))
        assertThat(isEnabled(undo)).isFalse()

        val page = pageBounds()
        hands.new().tap(FINGER, at(page, 0.2f, 0.2f))
        hands.new().tap(FINGER, at(page, 0.6f, 0.2f))
        composeRule.waitForIdle()
        assertThat(isEnabled(undo)).isTrue()
        undo.performClick()
        undo.performClick()
        composeRule.waitForIdle()
        assertThat(isEnabled(undo)).isFalse()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_pen)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertThat(annotations()).isEmpty()
    }

    private fun openStyleSheet() {
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_style_shape)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(TOOL_STYLE_SHEET_TAG), TIMEOUT_MS)
    }

    private fun choose(label: String) {
        composeRule.onNodeWithContentDescription(label).performScrollTo().performClick()
    }

    private fun closeStyleSheet() {
        UiDevice.getInstance(instrumentation).pressBack()
        composeRule.waitUntilDoesNotExist(hasTestTag(TOOL_STYLE_SHEET_TAG), TIMEOUT_MS)
    }

    private fun assertHint(id: Int) {
        composeRule.waitUntilExactlyOneExists(hasText(string(id)), TIMEOUT_MS)
    }

    private fun isEnabled(node: androidx.compose.ui.test.SemanticsNodeInteraction): Boolean =
        !node.fetchSemanticsNode().config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled)

    /** The place [x] and [y] of the way across and down [page], in the root's coordinates. */
    private fun at(page: Rect, x: Float, y: Float) = Offset(page.left + page.width * x, page.top + page.height * y)

    /** [place] on [page] in points of the page. */
    private fun pointsOf(page: Rect, place: Offset): Point = ((place - page.topLeft) / (page.width / A4_WIDTH)).let { Point(it.x, it.y) }

    private fun pageBounds(): Rect = pageOne.fetchSemanticsNode().boundsInRoot

    /** The annotations on every page, in page order. */
    private fun annotations(): List<Annotation> = runBlocking { (0 until PAGES).flatMap { sessions.single().annotations(PageIndex(it)) } }

    private fun awaitAnnotations(count: Int): List<Annotation> {
        composeRule.waitUntil(TIMEOUT_MS) { annotations().size >= count }
        composeRule.waitForIdle()
        return annotations().also { assertThat(it).hasSize(count) }
    }

    private fun assertNearPoint(actual: Point, expected: Point) {
        assertWithMessage("$actual is near $expected").that(abs(actual.x - expected.x)).isLessThan(POINT_TOLERANCE)
        assertWithMessage("$actual is near $expected").that(abs(actual.y - expected.y)).isLessThan(POINT_TOLERANCE)
    }

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private companion object {
        const val NAME = "shapes.pdf"
        const val AUTHOR = "Ana"
        const val PAGES = 3
        const val YELLOW = 0xFFEB3B
        const val A4_WIDTH = 595f
        const val POINT_TOLERANCE = 1f
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
