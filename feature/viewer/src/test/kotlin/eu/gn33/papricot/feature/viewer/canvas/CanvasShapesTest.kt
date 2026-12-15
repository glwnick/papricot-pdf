// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import org.junit.Test

class CanvasShapesTest {
    @Test
    fun aRectangleOrEllipseIsTheBoxBetweenTheCornersItWasDraggedBetween() {
        for ((kind, annotation) in listOf(ShapeKind.Rectangle to AnnotationKind.Square, ShapeKind.Ellipse to AnnotationKind.Circle)) {
            val content = checkNotNull(DrawnShape(2, kind, listOf(Point(300f, 50f), Point(100f, 250f)), FILLED).content("Ana"))
            assertThat(content.kind).isEqualTo(annotation)
            assertThat(content.bounds).isEqualTo(Rect(100f, 50f, 300f, 250f))
            assertThat(content.color).isEqualTo(RED)
            assertThat(content.interiorColor).isEqualTo(YELLOW)
            assertThat(content.borderWidth).isEqualTo(3f)
            assertThat(content.opacity).isEqualTo(0.5f)
            assertThat(content.author).isEqualTo("Ana")
        }
    }

    @Test
    fun aLineOrArrowGoesFromWhereItWasDraggedFromWithItsEndsFilledInItsColor() {
        val style = PLAIN.copy(lineStart = LineEnding.Circle, lineEnd = LineEnding.ClosedArrow, fill = YELLOW)
        for (kind in listOf(ShapeKind.Line, ShapeKind.Arrow)) {
            val content = checkNotNull(DrawnShape(0, kind, listOf(Point(10f, 20f), Point(110f, 70f)), style).content(""))
            assertThat(content.kind).isEqualTo(AnnotationKind.Line)
            assertThat(content.line).isEqualTo(LineSegment(Point(10f, 20f), Point(110f, 70f)))
            assertThat(listOf(content.lineStart, content.lineEnd)).containsExactly(LineEnding.Circle, LineEnding.ClosedArrow).inOrder()
            assertThat(content.interiorColor).isEqualTo(RED)
        }
    }

    @Test
    fun shapesDrawnByTheirCornersGoThroughThemInOrder() {
        val corners = listOf(Point(10f, 10f), Point(90f, 10f), Point(50f, 80f))
        val polygon = checkNotNull(DrawnShape(0, ShapeKind.Polygon, corners, FILLED).content(""))
        assertThat(polygon.kind).isEqualTo(AnnotationKind.Polygon)
        assertThat(polygon.vertices).isEqualTo(corners)
        assertThat(polygon.interiorColor).isEqualTo(YELLOW)
        assertThat(polygon.cloudiness).isEqualTo(0f)

        val cloud = checkNotNull(DrawnShape(0, ShapeKind.Cloud, corners, FILLED).content(""))
        assertThat(cloud.kind).isEqualTo(AnnotationKind.Polygon)
        assertThat(cloud.cloudiness).isEqualTo(DrawnShape.CLOUDINESS)

        val ends = FILLED.copy(lineStart = LineEnding.Slash, lineEnd = LineEnding.OpenArrow)
        val polyline = checkNotNull(DrawnShape(0, ShapeKind.Polyline, corners, ends).content(""))
        assertThat(polyline.kind).isEqualTo(AnnotationKind.PolyLine)
        assertThat(polyline.interiorColor).isEqualTo(RED)
        assertThat(listOf(polyline.lineStart, polyline.lineEnd)).containsExactly(LineEnding.Slash, LineEnding.OpenArrow).inOrder()
    }

    @Test
    fun aShapeTooSmallOrWithTooFewCornersIsNone() {
        val flat = listOf(Point(10f, 10f), Point(90f, 10f))
        assertThat(DrawnShape(0, ShapeKind.Rectangle, flat, PLAIN).content("")).isNull()
        assertThat(DrawnShape(0, ShapeKind.Line, listOf(Point(5f, 5f), Point(5f, 5f)), PLAIN).content("")).isNull()
        assertThat(DrawnShape(0, ShapeKind.Polygon, flat, PLAIN).content("")).isNull()
        assertThat(DrawnShape(0, ShapeKind.Cloud, flat + flat, PLAIN).content("")).isNull()
        assertThat(DrawnShape(0, ShapeKind.Polyline, flat, PLAIN).content("")).isNotNull()
        assertThat(DrawnShape(0, ShapeKind.Polyline, flat.take(1), PLAIN).content("")).isNull()
    }

    @Test
    fun aDraftWithCornersEnoughIsMadeWhenFinished() {
        val draft = ShapeDraft()
        draft.startOn(3)
        draft.corners += listOf(Point(10f, 10f), Point(90f, 10f), Point(50f, 80f))
        draft.placing = Point(1f, 1f)
        val made = mutableListOf<DrawnShape>()
        draft.finish(ShapeKind.Polygon, PLAIN, made::add)
        val shape = made.single()
        assertThat(shape.page).isEqualTo(3)
        // The corner a pointer was still placing is not one.
        assertThat(shape.points).hasSize(3)
        assertThat(draft.isEmpty).isTrue()
        assertThat(draft.page).isNull()
    }

    @Test
    fun aDraftWithTooFewCornersIsLetGoWhenFinished() {
        val draft = ShapeDraft()
        draft.startOn(0)
        draft.corners += listOf(Point(10f, 10f), Point(90f, 10f))
        val made = mutableListOf<DrawnShape>()
        draft.finish(ShapeKind.Cloud, PLAIN, made::add)
        assertThat(made).isEmpty()
        assertThat(draft.isEmpty).isTrue()
    }

    @Test
    fun aDraftShowsTheCornerBeingPlaced() {
        val draft = ShapeDraft()
        assertThat(draft.shape(ShapeKind.Polyline, PLAIN)).isNull()
        draft.startOn(1)
        draft.corners += Point(10f, 10f)
        draft.placing = Point(20f, 30f)
        assertThat(draft.shape(ShapeKind.Polyline, PLAIN)?.points).containsExactly(Point(10f, 10f), Point(20f, 30f)).inOrder()
    }

    private companion object {
        const val RED = 0xD32F2F
        const val YELLOW = 0xFFEB3B
        val PLAIN = ShapeStyle(RED, 2f, 1f)
        val FILLED = ShapeStyle(RED, 3f, 0.5f, fill = YELLOW)
    }
}
