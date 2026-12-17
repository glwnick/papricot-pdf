// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class PlacementTest {
    @Test
    fun aPlacementMovesAndStretchesPointsWithTheirBox() {
        val placement = Placement(Rect(10f, 10f, 30f, 20f), Rect(100f, 200f, 140f, 230f))
        assertThat(placement.map(Point(10f, 10f))).isEqualTo(Point(100f, 200f))
        assertThat(placement.map(Point(30f, 20f))).isEqualTo(Point(140f, 230f))
        assertThat(placement.map(Point(20f, 15f))).isEqualTo(Point(120f, 215f))
        assertThat(placement.map(Rect(15f, 12f, 25f, 18f))).isEqualTo(Rect(110f, 206f, 130f, 224f))
        assertThat(placement.resizes).isTrue()
        assertThat(placement.moveOnly().resizes).isFalse()
        assertThat(placement.moveOnly().map(Point(30f, 20f))).isEqualTo(Point(120f, 210f))
    }

    @Test
    fun aBoxWithoutWidthOrHeightIsMovedAlongThatSide() {
        // A horizontal line's box has no height.
        val placement = Placement(Rect(0f, 50f, 100f, 50f), Rect(10f, 60f, 210f, 80f))
        assertThat(placement.map(Point(50f, 50f))).isEqualTo(Point(110f, 60f))
        assertThat(Placement.by(5f, -5f).map(Point(1f, 1f))).isEqualTo(Point(6f, -4f))
    }

    @Test
    fun everyPointAnAnnotationIsDrawnThroughGoesWithIt() {
        val placement = Placement(Rect(0f, 0f, 100f, 100f), Rect(0f, 0f, 200f, 50f))
        val content = AnnotationContent(
            kind = AnnotationKind.Ink,
            bounds = Rect(10f, 10f, 50f, 50f),
            borderWidth = 2f,
            ink = listOf(listOf(Point(10f, 10f), Point(50f, 50f))),
            outline = listOf(listOf(Point(10f, 10f), Point(50f, 10f), Point(50f, 50f))),
        )
        val placed = content.placed(placement)
        assertThat(placed.bounds).isEqualTo(Rect(20f, 5f, 100f, 25f))
        assertThat(placed.ink).isEqualTo(listOf(listOf(Point(20f, 5f), Point(100f, 25f))))
        assertThat(placed.outline.single()).containsExactly(Point(20f, 5f), Point(100f, 5f), Point(100f, 25f)).inOrder()
        assertThat(placed.borderWidth).isEqualTo(2f)

        val line = AnnotationContent(
            kind = AnnotationKind.Line,
            bounds = Rect(0f, 0f, 100f, 100f),
            line = LineSegment(Point(0f, 0f), Point(100f, 100f)),
        ).placed(placement)
        assertThat(line.line).isEqualTo(LineSegment(Point(0f, 0f), Point(200f, 50f)))
        val callout = AnnotationContent(kind = AnnotationKind.FreeText, bounds = Rect(50f, 50f, 100f, 60f), callout = Point(0f, 100f))
            .placed(placement)
        assertThat(callout.callout).isEqualTo(Point(0f, 50f))
        assertThat(callout.bounds).isEqualTo(Rect(100f, 25f, 200f, 30f))
    }

    @Test
    fun aNoteMovesWithItsTopLeftAndKeepsItsSize() {
        val note = AnnotationContent(kind = AnnotationKind.Text, bounds = Rect(40f, 40f, 56f, 56f))
        val placed = note.placed(Placement(Rect(0f, 0f, 100f, 100f), Rect(0f, 0f, 200f, 200f)))
        assertThat(placed.bounds).isEqualTo(Rect(80f, 80f, 96f, 96f))
    }

    @Test
    fun marksOnTextStayWithTheirText() {
        for (kind in AnnotationKind.entries) {
            assertThat(kind.canMove).isEqualTo(!kind.hasQuads)
            assertThat(kind.canResize).isEqualTo(kind.canMove && kind != AnnotationKind.Text)
        }
        val highlight = AnnotationContent(kind = AnnotationKind.Highlight, bounds = Rect(0f, 0f, 10f, 10f))
        assertThrows(IllegalArgumentException::class.java) { highlight.placed(Placement.by(1f, 1f)) }
    }

    @Test
    fun distancesAndInsides() {
        assertThat(Point(5f, 5f).distanceToSegment(Point(0f, 0f), Point(10f, 0f))).isEqualTo(5f)
        assertThat(Point(13f, 4f).distanceToSegment(Point(0f, 0f), Point(10f, 0f))).isEqualTo(5f)
        assertThat(Point(0f, 3f).distanceToLine(listOf(Point(0f, 0f)))).isEqualTo(3f)
        assertThat(Point(0f, 3f).distanceToLine(emptyList())).isEqualTo(Float.POSITIVE_INFINITY)
        // Crossing lines touch; parallel ones keep apart.
        assertThat(lineDistance(listOf(Point(0f, 0f), Point(10f, 10f)), listOf(Point(0f, 10f), Point(10f, 0f)))).isEqualTo(0f)
        assertThat(lineDistance(listOf(Point(0f, 0f), Point(10f, 0f)), listOf(Point(0f, 2f), Point(10f, 2f)))).isEqualTo(2f)
        val triangle = listOf(Point(0f, 0f), Point(10f, 0f), Point(0f, 10f))
        assertThat(isInside(Point(2f, 2f), triangle)).isTrue()
        assertThat(isInside(Point(8f, 8f), triangle)).isFalse()
        assertThat(ellipseEdgeDistance(Point(50f, 50f), Rect(0f, 0f, 100f, 100f))).isEqualTo(50f)
        assertThat(ellipseEdgeDistance(Point(110f, 50f), Rect(0f, 0f, 100f, 100f))).isEqualTo(10f)
    }
}
