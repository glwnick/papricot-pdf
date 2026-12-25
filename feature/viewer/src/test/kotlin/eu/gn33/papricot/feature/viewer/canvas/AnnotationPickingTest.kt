// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import org.junit.Test

class AnnotationPickingTest {
    @Test
    fun aTapTakesWhatIsDrawnNotTheEmptyRoomAroundIt() {
        val square = annotation(1, AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(100f, 100f, 200f, 200f), borderWidth = 2f))
        val annotations = listOf(square)
        assertThat(AnnotationPicking.at(annotations, Point(150f, 150f), REACH)).isNull()
        assertThat(AnnotationPicking.at(annotations, Point(103f, 150f), REACH)).isEqualTo(square)
        assertThat(AnnotationPicking.at(annotations, Point(95f, 150f), REACH)).isEqualTo(square)
        assertThat(AnnotationPicking.at(annotations, Point(90f, 150f), REACH)).isNull()
        // Filled, its whole inside takes the tap.
        val filled = annotation(2, square.content.copy(interiorColor = 0x0000FF))
        assertThat(AnnotationPicking.at(listOf(filled), Point(150f, 150f), REACH)).isEqualTo(filled)
    }

    @Test
    fun linesInkAndCirclesAreTakenAlongWhatTheyDraw() {
        val ink = annotation(
            1,
            AnnotationContent(
                kind = AnnotationKind.Ink,
                bounds = Rect(0f, 0f, 100f, 100f),
                borderWidth = 4f,
                ink = listOf(listOf(Point(0f, 0f), Point(100f, 100f))),
            )
        )
        assertThat(AnnotationPicking.at(listOf(ink), Point(55f, 50f), REACH)).isEqualTo(ink)
        assertThat(AnnotationPicking.at(listOf(ink), Point(90f, 10f), REACH)).isNull()
        val line = annotation(
            2,
            AnnotationContent(
                kind = AnnotationKind.Line,
                bounds = Rect(0f, 0f, 100f, 0f),
                line = LineSegment(Point(0f, 0f), Point(100f, 0f)),
            )
        )
        assertThat(AnnotationPicking.at(listOf(line), Point(50f, 5f), REACH)).isEqualTo(line)
        val circle = annotation(3, AnnotationContent(kind = AnnotationKind.Circle, bounds = Rect(0f, 0f, 100f, 100f)))
        assertThat(AnnotationPicking.at(listOf(circle), Point(100f, 50f), REACH)).isEqualTo(circle)
        assertThat(AnnotationPicking.at(listOf(circle), Point(50f, 50f), REACH)).isNull()
        // The corner of its box is far from an ellipse.
        assertThat(AnnotationPicking.at(listOf(circle), Point(2f, 2f), REACH)).isNull()
        val polygon = annotation(
            4,
            AnnotationContent(
                kind = AnnotationKind.Polygon,
                bounds = Rect(0f, 0f, 100f, 100f),
                interiorColor = 0xFF0000,
                vertices = listOf(Point(0f, 0f), Point(100f, 0f), Point(0f, 100f)),
            )
        )
        assertThat(AnnotationPicking.at(listOf(polygon), Point(20f, 20f), REACH)).isEqualTo(polygon)
        assertThat(AnnotationPicking.at(listOf(polygon), Point(80f, 80f), REACH)).isNull()
    }

    @Test
    fun theOneOnTopIsTakenAndRepliesNever() {
        val box = Rect(0f, 0f, 20f, 20f)
        val note = annotation(1, AnnotationContent(kind = AnnotationKind.Text, bounds = box))
        val reply = annotation(2, AnnotationContent(kind = AnnotationKind.Text, bounds = box, inReplyTo = note.id))
        val highlight = annotation(
            3,
            AnnotationContent(
                kind = AnnotationKind.Highlight,
                bounds = Rect(0f, 5f, 50f, 15f),
                quads = listOf(Quad.of(Rect(0f, 5f, 50f, 15f))),
            )
        )
        assertThat(AnnotationPicking.at(listOf(note, reply), Point(10f, 10f), REACH)).isEqualTo(note)
        assertThat(AnnotationPicking.at(listOf(note, reply, highlight), Point(10f, 10f), REACH)).isEqualTo(highlight)
        assertThat(AnnotationPicking.at(listOf(highlight, note, reply), Point(10f, 10f), REACH)).isEqualTo(note)
        assertThat(AnnotationPicking.at(listOf(highlight), Point(40f, 30f), REACH)).isNull()
    }

    @Test
    fun aLassoTakesWhatHasItsMiddleInside() {
        val inside = annotation(1, AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(10f, 10f, 30f, 30f)))
        val across = annotation(2, AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(40f, 10f, 140f, 30f)))
        val outside = annotation(3, AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(200f, 200f, 220f, 220f)))
        val reply = annotation(4, AnnotationContent(kind = AnnotationKind.Text, bounds = Rect(10f, 10f, 26f, 26f), inReplyTo = inside.id))
        val lasso = listOf(Point(0f, 0f), Point(100f, 0f), Point(100f, 100f), Point(0f, 100f))
        assertThat(AnnotationPicking.inLasso(listOf(inside, across, outside, reply), lasso)).containsExactly(inside, across).inOrder()
        assertThat(AnnotationPicking.inLasso(listOf(inside), lasso.take(2))).isEmpty()
    }

    @Test
    fun anEraserTouchesInkAlongItsPathOnly() {
        val ink = annotation(
            1,
            AnnotationContent(
                kind = AnnotationKind.Ink,
                bounds = Rect(0f, 49f, 100f, 51f),
                borderWidth = 2f,
                ink = listOf(listOf(Point(0f, 50f), Point(100f, 50f))),
            )
        )
        val square = annotation(2, AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(0f, 0f, 100f, 100f)))
        val across = listOf(Point(50f, 0f), Point(50f, 100f))
        assertThat(AnnotationPicking.inkTouched(listOf(square, ink), across, 2f)).containsExactly(ink)
        assertThat(AnnotationPicking.inkTouched(listOf(ink), listOf(Point(50f, 54f)), 2f)).isEmpty()
        assertThat(AnnotationPicking.inkTouched(listOf(ink), listOf(Point(50f, 52.5f)), 2f)).containsExactly(ink)
    }

    @Test
    fun aSelectionMovesAndResizesOnlyWhenEveryOneCan() {
        val square = annotation(1, AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(10f, 10f, 30f, 30f)))
        val note = annotation(2, AnnotationContent(kind = AnnotationKind.Text, bounds = Rect(50f, 50f, 66f, 66f)))
        val highlight = annotation(3, AnnotationContent(kind = AnnotationKind.Highlight, bounds = Rect(0f, 0f, 5f, 5f)))
        val both = checkNotNull(AnnotationSelection.of(0, listOf(square, note)))
        assertThat(both.box).isEqualTo(Rect(10f, 10f, 66f, 66f))
        assertThat(both.canMove to both.canResize).isEqualTo(true to false)
        val marked = checkNotNull(AnnotationSelection.of(0, listOf(square, highlight)))
        assertThat(marked.canMove).isFalse()
        assertThat(AnnotationSelection.of(0, emptyList())).isNull()
    }

    @Test
    fun handlesAreTakenAtCornersAndSidesAndTheBoxMovesInside() {
        val selection = AnnotationSelection(0, listOf(AnnotationId(1)), Rect(100f, 100f, 300f, 200f), canMove = true, canResize = true)
        assertThat(SelectionFrame.handleAt(selection, Point(98f, 103f), REACH)).isEqualTo(FrameHandle.TopLeft)
        assertThat(SelectionFrame.handleAt(selection, Point(200f, 205f), REACH)).isEqualTo(FrameHandle.Bottom)
        assertThat(SelectionFrame.handleAt(selection, Point(302f, 150f), REACH)).isEqualTo(FrameHandle.Right)
        assertThat(SelectionFrame.handleAt(selection, Point(150f, 150f), REACH)).isEqualTo(FrameHandle.Move)
        assertThat(SelectionFrame.handleAt(selection, Point(150f, 250f), REACH)).isNull()
        // A note's frame only moves; one with a mark on text does neither.
        assertThat(SelectionFrame.handleAt(selection.copy(canResize = false), Point(98f, 103f), REACH)).isEqualTo(FrameHandle.Move)
        assertThat(SelectionFrame.handleAt(selection.copy(canMove = false, canResize = false), Point(150f, 150f), REACH)).isNull()
        // Too small for every handle: its inside moves it, its corners outside resize it.
        val small = selection.copy(box = Rect(100f, 100f, 110f, 110f))
        assertThat(SelectionFrame.handleAt(small, Point(105f, 105f), REACH)).isEqualTo(FrameHandle.Move)
        assertThat(SelectionFrame.handleAt(small, Point(112f, 112f), REACH)).isEqualTo(FrameHandle.BottomRight)
    }

    @Test
    fun aFrameIsDraggedWithinItsPageAndNeverTurnedInsideOut() {
        val page = PageSize(400f, 400f)
        val box = Rect(100f, 100f, 300f, 200f)
        assertThat(SelectionFrame.dragged(box, FrameHandle.Move, 50f, -20f, page)).isEqualTo(Rect(150f, 80f, 350f, 180f))
        assertThat(SelectionFrame.dragged(box, FrameHandle.Move, 500f, 500f, page)).isEqualTo(Rect(200f, 300f, 400f, 400f))
        assertThat(SelectionFrame.dragged(box, FrameHandle.TopLeft, -10f, 20f, page)).isEqualTo(Rect(90f, 120f, 300f, 200f))
        assertThat(SelectionFrame.dragged(box, FrameHandle.Right, -500f, 0f, page))
            .isEqualTo(Rect(100f, 100f, 100f + SelectionFrame.MIN_SIDE, 200f))
        assertThat(SelectionFrame.dragged(box, FrameHandle.Bottom, 0f, 500f, page)).isEqualTo(Rect(100f, 100f, 300f, 400f))
        // A level line has no height to keep.
        val line = Rect(100f, 100f, 300f, 100f)
        assertThat(SelectionFrame.dragged(line, FrameHandle.Top, 0f, 30f, page)).isEqualTo(Rect(100f, 100f, 300f, 100f))
    }

    @Test
    fun aStampKeepsItsProportionsWhicheverWayACornerIsDragged() {
        val page = PageSize(400f, 400f)
        val box = Rect(100f, 100f, 300f, 200f)
        fun dragged(handle: FrameHandle, dx: Float, dy: Float) =
            SelectionFrame.inShape(box, handle, SelectionFrame.dragged(box, handle, dx, dy, page), page)
        // Across alone or down alone, as large as the longer way; the corner across from it stays.
        assertThat(dragged(FrameHandle.BottomRight, 50f, 0f)).isEqualTo(Rect(100f, 100f, 350f, 225f))
        assertThat(dragged(FrameHandle.TopLeft, 0f, -50f)).isEqualTo(Rect(0f, 50f, 300f, 200f))
        assertThat(dragged(FrameHandle.BottomRight, -100f, -50f)).isEqualTo(Rect(100f, 100f, 200f, 150f))
        // Never past the page's edge.
        assertThat(dragged(FrameHandle.BottomRight, 0f, 200f)).isEqualTo(Rect(100f, 100f, 400f, 250f))
        assertThat(dragged(FrameHandle.Move, 50f, -20f)).isEqualTo(Rect(150f, 80f, 350f, 180f))
        // Only its corners are handles.
        val stamp = annotation(1, AnnotationContent(kind = AnnotationKind.Stamp, bounds = box))
        val selection = checkNotNull(AnnotationSelection.of(0, listOf(stamp)))
        assertThat(selection.keepsShape).isTrue()
        assertThat(SelectionFrame.handleAt(selection, Point(302f, 150f), REACH)).isEqualTo(FrameHandle.Move)
        assertThat(SelectionFrame.handleAt(selection, Point(302f, 202f), REACH)).isEqualTo(FrameHandle.BottomRight)
    }

    private fun annotation(id: Int, content: AnnotationContent) = Annotation(AnnotationId(id), content)

    private companion object {
        const val REACH = 6f
    }
}
