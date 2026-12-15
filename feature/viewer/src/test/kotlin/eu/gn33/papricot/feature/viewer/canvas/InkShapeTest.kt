// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import org.junit.Test

class InkShapeTest {
    @Test
    fun pointsOnTheLineBetweenTheirNeighboursAreLeftOutAndCornersKept() {
        val line = listOf(Point(0f, 0f), Point(5f, 0f), Point(10f, 0.001f), Point(10f, 10f), Point(10f, 20f), Point(0f, 20f))

        assertThat(simplified(line, tolerance = 0.01f)).containsExactly(Point(0f, 0f), Point(10f, 0.001f), Point(10f, 20f), Point(0f, 20f))
            .inOrder()
    }

    @Test
    fun aPointFartherThanTheToleranceIsKept() {
        val line = listOf(Point(0f, 0f), Point(5f, 0.02f), Point(10f, 0f))

        assertThat(simplified(line, tolerance = 0.01f)).isEqualTo(line)
        assertThat(simplified(line, tolerance = 0.05f)).containsExactly(Point(0f, 0f), Point(10f, 0f)).inOrder()
    }

    @Test
    fun aDotAndALineOfTwoPointsStayAsTheyAre() {
        assertThat(simplified(listOf(Point(3f, 3f)), tolerance = 1f)).containsExactly(Point(3f, 3f))
        assertThat(simplified(listOf(Point(3f, 3f), Point(3f, 3f)), tolerance = 1f)).hasSize(2)
    }

    @Test
    fun aLongStraightStrokeKeepsItsEnds() {
        val line = List(100_000) { Point(it / 10f, 50f) }

        assertThat(simplified(line, tolerance = 0.01f)).containsExactly(Point(0f, 50f), Point(9_999.9f, 50f)).inOrder()
    }

    @Test
    fun anOutlineTooLargeForOneAnnotationIsLeftOutAndTheLineDrawsTheStroke() {
        val line = listOf(Point(0f, 0f), Point(10f, 10f))
        val zigzag = List(40) { Point(it.toFloat(), if (it % 2 == 0) 0f else 5f) }

        assertThat(InkShape.of(line, listOf(zigzag), maxPoints = 42).outline).hasSize(1)
        assertThat(InkShape.of(line, listOf(zigzag), maxPoints = 41).outline).isEmpty()
    }

    @Test
    fun shapesWithoutAnInsideAreLeftOut() {
        val shape = InkShape.of(listOf(Point(0f, 0f)), listOf(listOf(Point(0f, 0f), Point(1f, 1f)), emptyList()))

        assertThat(shape.outline).isEmpty()
    }

    @Test
    fun aStrokeCoversItsOutlineOrWithoutOneItsLineAndHalfItsWidth() {
        val line = listOf(Point(10f, 20f), Point(30f, 20f))
        val outline = listOf(listOf(Point(9f, 15f), Point(31f, 18f), Point(31f, 22f), Point(9f, 25f)))

        assertThat(InkShape(line, outline).bounds(width = 2f)).isEqualTo(Rect(9f, 15f, 31f, 25f))
        assertThat(InkShape(line, emptyList()).bounds(width = 2f)).isEqualTo(Rect(9f, 19f, 31f, 21f))
    }

    @Test
    fun aStrokeMakesInkWithItsLineOutlineAndStyle() {
        val shape = InkShape(listOf(Point(10f, 20f), Point(30f, 20f)), listOf(listOf(Point(9f, 15f), Point(31f, 18f), Point(9f, 25f))))
        val stroke = Stroke(page = 2, shape, StrokeStyle(0x1565C0, width = 3f, opacity = 0.5f, followsPressure = true))

        val content = stroke.content(author = "Ana")

        assertThat(content.kind).isEqualTo(AnnotationKind.Ink)
        assertThat(content.ink).containsExactly(shape.line)
        assertThat(content.outline).isEqualTo(shape.outline)
        assertThat(content.bounds).isEqualTo(Rect(9f, 15f, 31f, 25f))
        assertThat(listOf(content.color, content.opacity, content.borderWidth, content.author)).containsExactly(0x1565C0, 0.5f, 3f, "Ana")
            .inOrder()
    }
}
