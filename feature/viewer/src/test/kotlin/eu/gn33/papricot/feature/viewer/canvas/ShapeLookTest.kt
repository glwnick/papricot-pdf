// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class ShapeLookTest {
    @Test
    fun aRectanglesBorderRunsAlongItsBoundsAndIsFilled() {
        val look = shapeLook(BOX.copy(interiorColor = 0xFFFF00))
        val figure = look.figures.single()
        assertThat(figure.stroked).isTrue()
        assertThat(figure.filled).isTrue()
        assertThat(figure.steps.last()).isEqualTo(PathStep.Close)
        assertThat(figure.points().toSet()).containsExactly(
            Point(100f, 200f),
            Point(300f, 200f),
            Point(300f, 300f),
            Point(100f, 300f),
        )
        assertThat(look.beveled).isFalse()
    }

    @Test
    fun aShapeWithoutAnInteriorColorIsNotFilled() {
        assertThat(shapeLook(BOX).figures.single().filled).isFalse()
    }

    @Test
    fun anEllipseStartsAtTheTopOfItsBoundsAndTouchesEachSide() {
        val points = shapeLook(BOX.copy(kind = AnnotationKind.Circle)).figures.single().steps.map { it.end() }
        assertThat(points.first()).isEqualTo(Point(200f, 200f))
        assertThat(points).containsAtLeast(Point(300f, 250f), Point(200f, 300f), Point(100f, 250f))
    }

    @Test
    fun aPlainLineIsOneStroke() {
        val figure = shapeLook(LINE).figures.single()
        assertThat(figure.points()).containsExactly(Point(100f, 100f), Point(200f, 100f)).inOrder()
        assertThat(figure.filled).isFalse()
    }

    @Test
    fun anOpenArrowAtTheEndPointsAwayFromTheLine() {
        val look = shapeLook(LINE.copy(lineEnd = LineEnding.OpenArrow))
        val arrow = look.figures[1]
        assertThat(arrow.filled).isFalse()
        val (a, tip, b) = arrow.points()
        assertThat(tip).isEqualTo(Point(200f, 100f))
        // Its arms reach back along the line, 8.8 widths, and 4.5 widths to each side.
        for (arm in listOf(a, b)) {
            assertThat(arm.x).isWithin(TOLERANCE).of(200f - 8.8f * WIDTH)
            assertThat(abs(arm.y - 100f)).isWithin(TOLERANCE).of(4.5f * WIDTH)
        }
    }

    @Test
    fun aClosedArrowAtTheStartIsFilledAndPointsAwayFromTheLine() {
        val arrow = shapeLook(LINE.copy(lineStart = LineEnding.ClosedArrow, interiorColor = 0)).figures[1]
        assertThat(arrow.filled).isTrue()
        assertThat(arrow.steps.last()).isEqualTo(PathStep.Close)
        assertThat(arrow.points()[1]).isEqualTo(Point(100f, 100f))
        assertThat(arrow.points()[0].x).isWithin(TOLERANCE).of(100f + 8.8f * WIDTH)
    }

    @Test
    fun endingsAreSizedByTheLinesWidthAndNeverTiny() {
        fun reach(ending: LineEnding, width: Float): Float {
            val content = LINE.copy(borderWidth = width, lineEnd = ending)
            return shapeLook(content).figures[1].points().maxOf { hypot(it.x - 200f, it.y - 100f) }
        }
        assertThat(reach(LineEnding.Square, 2f)).isWithin(TOLERANCE).of(6f * kotlin.math.sqrt(2f))
        assertThat(reach(LineEnding.Square, 0.5f)).isWithin(TOLERANCE).of(3f * kotlin.math.sqrt(2f))
        assertThat(reach(LineEnding.Diamond, 2f)).isWithin(TOLERANCE).of(6f)
        assertThat(reach(LineEnding.Butt, 2f)).isWithin(TOLERANCE).of(6f)
        assertThat(reach(LineEnding.Slash, 2f)).isWithin(TOLERANCE).of(10f)
    }

    @Test
    fun aPolylinesEndingsFollowItsFirstAndLastLines() {
        val content = AnnotationContent(
            kind = AnnotationKind.PolyLine,
            bounds = Rect(0f, 0f, 400f, 400f),
            color = 0,
            borderWidth = WIDTH,
            vertices = listOf(Point(100f, 100f), Point(100f, 300f), Point(300f, 300f)),
            lineStart = LineEnding.OpenArrow,
            lineEnd = LineEnding.OpenArrow,
        )
        val (line, start, end) = shapeLook(content).figures
        assertThat(line.points()).hasSize(3)
        // The first line goes down from the start: the arrow's arms reach down; the last goes right: its arms reach left.
        assertThat(start.points()[0].y).isWithin(TOLERANCE).of(100f + 8.8f * WIDTH)
        assertThat(end.points()[0].x).isWithin(TOLERANCE).of(300f - 8.8f * WIDTH)
    }

    @Test
    fun aPolygonIsClosedAndFilledAndAPolylineIsNeither() {
        val polygon = AnnotationContent(
            kind = AnnotationKind.Polygon,
            bounds = Rect(0f, 0f, 400f, 400f),
            color = 0,
            interiorColor = 0xFF0000,
            vertices = listOf(Point(100f, 100f), Point(300f, 100f), Point(200f, 300f)),
        )
        val closed = shapeLook(polygon).figures.single()
        assertThat(closed.filled).isTrue()
        assertThat(closed.steps.last()).isEqualTo(PathStep.Close)
        val open = shapeLook(polygon.copy(kind = AnnotationKind.PolyLine)).figures.single()
        assertThat(open.filled).isFalse()
        assertThat(open.steps.last()).isNotEqualTo(PathStep.Close)
    }

    @Test
    fun aCloudyRectangleBulgesOutOfItsBoundsByItsArcsRadius() {
        // Cloudiness 1 and a border 2 wide: arcs of radius 5, every 8.33 points.
        val look = shapeLook(BOX.copy(cloudiness = 1f))
        assertThat(look.beveled).isTrue()
        val points = look.figures.flatMap { it.points() }
        assertThat(points.minOf { it.x }).isWithin(RADIUS_TOLERANCE).of(100f - 5f)
        assertThat(points.maxOf { it.x }).isWithin(RADIUS_TOLERANCE).of(300f + 5f)
        assertThat(points.minOf { it.y }).isWithin(RADIUS_TOLERANCE).of(200f - 5f)
        assertThat(points.maxOf { it.y }).isWithin(RADIUS_TOLERANCE).of(300f + 5f)
        // About one arc for each step along the 600 points round.
        val arcs = look.figures.flatMap { it.steps }.count { it is PathStep.MoveTo }
        assertThat(arcs).isIn(60..80)
    }

    @Test
    fun aFilledCloudIsOnePathRoundAndAnUnfilledOneAnArcAtATime() {
        val filled = shapeLook(BOX.copy(cloudiness = 1f, interiorColor = 0xFFFF00)).figures.single()
        assertThat(filled.steps.count { it is PathStep.MoveTo }).isEqualTo(1)
        assertThat(filled.filled).isTrue()
    }

    @Test
    fun aCloudyPolygonBulgesOutwardWhicheverWayItIsDrawn() {
        val corners = listOf(Point(100f, 100f), Point(300f, 100f), Point(300f, 300f), Point(100f, 300f))
        for (vertices in listOf(corners, corners.reversed())) {
            val content = AnnotationContent(
                kind = AnnotationKind.Polygon,
                bounds = Rect(0f, 0f, 400f, 400f),
                color = 0,
                borderWidth = WIDTH,
                vertices = vertices,
                cloudiness = 2f,
            )
            val points = shapeLook(content).figures.flatMap { it.points() }
            // Radius 2 * 4 + 1 = 9, beyond the corners, never inside them by as much.
            assertWithMessage("$vertices").that(points.minOf { it.x }).isWithin(RADIUS_TOLERANCE).of(100f - 9f)
            assertWithMessage("$vertices").that(points.maxOf { it.y }).isWithin(RADIUS_TOLERANCE).of(300f + 9f)
        }
    }

    @Test
    fun aKindThatIsNotAShapeLooksLikeNothing() {
        assertThat(shapeLook(BOX.copy(kind = AnnotationKind.Text)).figures).isEmpty()
    }

    private fun Figure.points(): List<Point> = steps.mapNotNull { it.end() }

    private fun PathStep.end(): Point? = when (this) {
        is PathStep.MoveTo -> to
        is PathStep.LineTo -> to
        is PathStep.CubicTo -> to
        PathStep.Close -> null
    }

    private companion object {
        const val WIDTH = 2f
        const val TOLERANCE = 0.001f

        /** Arcs' ends are where neighbouring circles meet, a little inside their outermost point. */
        const val RADIUS_TOLERANCE = 1.5f

        val BOX = AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(100f, 200f, 300f, 300f), color = 0, borderWidth = WIDTH)
        val LINE = AnnotationContent(
            kind = AnnotationKind.Line,
            bounds = Rect(0f, 0f, 300f, 300f),
            color = 0,
            borderWidth = WIDTH,
            line = LineSegment(Point(100f, 100f), Point(200f, 100f)),
        )
    }
}
