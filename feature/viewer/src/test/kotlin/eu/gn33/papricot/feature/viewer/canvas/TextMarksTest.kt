// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import org.junit.Test

class TextMarksTest {
    /** A line 14 points high, from x 10 to 110, read left to right. */
    private val line = Quad.of(Rect(10f, 100f, 110f, 114f))

    @Test
    fun aHighlightFillsItsQuad() {
        val shape = markShape(AnnotationKind.Highlight, line)
        assertThat(shape).isEqualTo(MarkShape.Area(listOf(line.lowerLeft, line.upperLeft, line.upperRight, line.lowerRight)))
    }

    @Test
    fun aMarkForRedactionIsAFrameAroundItsText() {
        val shape = markShape(AnnotationKind.Redact, line)
        val corners = with(line) { listOf(lowerLeft, upperLeft, upperRight, lowerRight, lowerLeft) }
        assertThat(shape).isEqualTo(MarkShape.Line(corners, width = 1f))
    }

    @Test
    fun underlineAndStrikeoutAreLinesAsMuPdfDrawsThem() {
        // A seventh and three sevenths of the height up from the bottom, a sixteenth of it wide.
        assertThat(markShape(AnnotationKind.Underline, line))
            .isEqualTo(MarkShape.Line(listOf(Point(10f, 112f), Point(110f, 112f)), width = 14f / 16))
        assertThat(markShape(AnnotationKind.StrikeOut, line))
            .isEqualTo(MarkShape.Line(listOf(Point(10f, 108f), Point(110f, 108f)), width = 14f / 16))
    }

    @Test
    fun aMarkFollowsTheDirectionOfItsText() {
        // Right to left: the quad's left corners are on the right.
        val rightToLeft = line.reversed()
        val underline = markShape(AnnotationKind.Underline, rightToLeft) as MarkShape.Line
        assertThat(underline.points).containsExactly(Point(110f, 112f), Point(10f, 112f)).inOrder()
        // Top to bottom, the top of the letters to the right: the line runs down, a seventh of the width from the left.
        val vertical = Quad(
            upperLeft = Point(114f, 10f),
            upperRight = Point(114f, 110f),
            lowerLeft = Point(100f, 10f),
            lowerRight = Point(100f, 110f)
        )
        val down = markShape(AnnotationKind.Underline, vertical) as MarkShape.Line
        assertThat(down.points).containsExactly(Point(102f, 10f), Point(102f, 110f)).inOrder()
        assertThat(down.width).isEqualTo(14f / 16)
    }

    @Test
    fun aSquigglyLineZigzagsAlongTheBottomOfItsQuad() {
        val shape = markShape(AnnotationKind.Squiggly, line) as MarkShape.Line
        val points = shape.points
        assertThat(points.first()).isEqualTo(line.lowerLeft)
        // A step every seventh of the height, up to a seventh of it and down again, until it passes the end.
        assertThat(points).hasSize(1 + 50)
        points.drop(1).forEachIndexed { index, point ->
            assertThat(point.x).isWithin(1e-3f).of(10f + 2f * (index + 1))
            assertThat(point.y).isWithin(1e-3f).of(if (index % 2 == 0) 112f else 114f)
        }
    }

    @Test
    fun aQuadWithoutHeightHasNoSquiggle() {
        val flat = Quad.of(Rect(10f, 100f, 110f, 100f))
        assertThat((markShape(AnnotationKind.Squiggly, flat) as MarkShape.Line).points).containsExactly(flat.lowerLeft)
    }
}
