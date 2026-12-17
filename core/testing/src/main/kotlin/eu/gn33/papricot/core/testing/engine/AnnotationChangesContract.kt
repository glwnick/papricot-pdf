// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.placed
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import kotlin.math.abs

/**
 * How every [DocumentEngine] moves, resizes, restyles, deletes and erases annotations already on a page
 * (docs/adr/0044-selecting-and-erasing.md), checked against `annotations.pdf` ([AnnotationsDocument]) and `smoke.pdf`.
 * Subclass it once per engine, like [DocumentEditingContract].
 */
@Suppress("TooManyFunctions")
abstract class AnnotationChangesContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of `smoke.pdf`. */
    protected abstract fun smokeSource(): DocumentSource

    /** A new source with the content of `annotations.pdf`. */
    protected abstract fun annotationsSource(): DocumentSource

    /** Runs after each test once its sources are closed. */
    protected open fun verifyAfterTest() = Unit

    protected val engine: DocumentEngine by lazy { createEngine() }

    private val sources = mutableListOf<DocumentSource>()

    @After
    fun closeSourcesAndVerify() {
        sources.forEach { it.close() }
        verifyAfterTest()
    }

    @Test
    fun everyKindThatMovesMovesWithAllItsPointsAsOneStep() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val moving = listOf(
                AnnotationsDocument.SQUARE,
                AnnotationsDocument.INK,
                AnnotationsDocument.NOTE,
                AnnotationsDocument.TEXT_BOX,
                AnnotationsDocument.LINE,
                AnnotationsDocument.POLYGON
            )
            val by = Placement.by(DX, DY)
            val result = session.edit(DocumentEdit.MoveAnnotations(PAGE, moving.map { it.id }, by))

            for (annotation in moving) {
                assertRedraws(result, annotation.content.bounds)
                assertRedraws(result, by.map(annotation.content.bounds))
            }
            // The note's thread goes with it; the highlight stays with its text.
            val thread = listOf(AnnotationsDocument.REPLY, AnnotationsDocument.STATUS)
            val read = session.annotations(PAGE).associateBy { it.id }
            for (annotation in moving + thread) {
                val content = annotation.content
                assertContentNear(
                    read.getValue(annotation.id).content,
                    content.placed(by),
                    "${content.kind}",
                    boundsFromPoints = content.pointCount > 0
                )
            }
            val highlight = AnnotationsDocument.HIGHLIGHT.content
            assertContentNear(read.getValue(AnnotationsDocument.HIGHLIGHT.id).content, highlight, "highlight", boundsFromPoints = true)

            val _ = session.undo()
            assertNear(session.annotations(PAGE), AnnotationsDocument.PAGE_ONE)
            val _ = session.redo()
            assertContentNear(
                session.annotations(PAGE).single { it.id == AnnotationsDocument.LINE.id }.content,
                AnnotationsDocument.LINE.content.placed(by),
                "line after redo",
                boundsFromPoints = true,
            )
        }
    }

    @Test
    fun resizingStretchesShapesButNotTheirBorders() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val resizing = listOf(
                AnnotationsDocument.SQUARE,
                AnnotationsDocument.INK,
                AnnotationsDocument.LINE,
                AnnotationsDocument.POLYGON
            )
            // Twice as wide and half as high, from the top left of the page's annotations.
            val placement = Placement(Rect(100f, 140f, 500f, 740f), Rect(50f, 100f, 850f, 400f))
            val _ = session.edit(DocumentEdit.MoveAnnotations(PAGE, resizing.map { it.id }, placement))

            val read = session.annotations(PAGE).associateBy { it.id }
            for (annotation in resizing) {
                val wanted = annotation.content.placed(placement)
                val actual = read.getValue(annotation.id).content
                assertContentNear(actual, wanted, "${annotation.content.kind}", boundsFromPoints = annotation.content.pointCount > 0)
                assertWithMessage("${annotation.content.kind} border").that(actual.borderWidth).isEqualTo(annotation.content.borderWidth)
            }
            assertThat(session.editState().canUndo).isTrue()
            val _ = session.undo()
            assertNear(session.annotations(PAGE), AnnotationsDocument.PAGE_ONE)
        }
    }

    @Test
    fun aResizedTextBoxKeepsTheBoxItIsGivenRatherThanItsTextsSize() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val box = AnnotationsDocument.TEXT_BOX
            val bounds = box.content.bounds
            // Wider and taller than its one short line needs.
            val wanted = Rect(bounds.left, bounds.top, bounds.right + 100f, bounds.bottom + 60f)
            val _ = session.edit(DocumentEdit.MoveAnnotations(PAGE, listOf(box.id), Placement(bounds, wanted)))

            val actual = session.annotations(PAGE).first { it.id == box.id }.content.bounds
            val sides = listOf(
                actual.left - wanted.left,
                actual.top - wanted.top,
                actual.right - wanted.right,
                actual.bottom - wanted.bottom
            )
            assertWithMessage("$actual is the box given, $wanted").that(sides.all { abs(it) <= BOX_TOLERANCE }).isTrue()
        }
    }

    @Test
    fun aNoteMovesButKeepsItsSize() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val note = AnnotationsDocument.NOTE
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.MoveAnnotations(PAGE, listOf(note.id), Placement(note.content.bounds, Rect(0f, 0f, 100f, 100f))))
            }
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
            val by = Placement.by(-DX, DY)
            val _ = session.edit(DocumentEdit.MoveAnnotations(PAGE, listOf(note.id), by))
            val moved = session.annotations(PAGE).single { it.id == note.id }.content.bounds
            assertWithMessage("$moved").that(moved.isNear(by.map(note.content.bounds))).isTrue()
        }
    }

    @Test
    fun marksOnTextDoNotMoveAndARefusedEditLeavesNoStep() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val ids = listOf(AnnotationsDocument.SQUARE.id, AnnotationsDocument.HIGHLIGHT.id)
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.MoveAnnotations(PAGE, ids, Placement.by(DX, DY)))
            }
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.MoveAnnotations(PAGE, listOf(AnnotationId(9_999)), Placement.by(DX, DY)))
            }
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.RestyleAnnotations(PAGE, listOf(AnnotationId(9_999)), color = BLUE))
            }
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(AnnotationsDocument.SQUARE.id, AnnotationId(9_999))))
            }
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
            assertNear(session.annotations(PAGE), AnnotationsDocument.PAGE_ONE)
        }
    }

    @Test
    fun restylingChangesOnlyColorAndOpacity() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val restyled = listOf(
                AnnotationsDocument.SQUARE,
                AnnotationsDocument.INK,
                AnnotationsDocument.HIGHLIGHT,
                AnnotationsDocument.TEXT_BOX
            )
            val result = session.edit(DocumentEdit.RestyleAnnotations(PAGE, restyled.map { it.id }, color = BLUE, opacity = HALF))
            for (annotation in restyled) assertRedraws(result, annotation.content.bounds)
            val read = session.annotations(PAGE).associateBy { it.id }
            for (annotation in restyled) {
                val wanted = annotation.content.copy(color = BLUE, opacity = HALF)
                assertContentNear(read.getValue(annotation.id).content, wanted, "${wanted.kind}", boundsFromPoints = wanted.pointCount > 0)
            }
            // Only the opacity, of a note and its thread.
            val _ = session.edit(DocumentEdit.RestyleAnnotations(PAGE, listOf(AnnotationsDocument.NOTE.id), opacity = HALF))
            for (annotation in listOf(AnnotationsDocument.NOTE, AnnotationsDocument.REPLY)) {
                val wanted = annotation.content.copy(opacity = HALF)
                assertContentNear(session.annotations(PAGE).single { it.id == annotation.id }.content, wanted, "note ${annotation.id}")
            }
            val _ = session.undo()
            val _ = session.undo()
            assertNear(session.annotations(PAGE), AnnotationsDocument.PAGE_ONE)
        }
    }

    @Test
    fun deletingSeveralTakesTheirThreadsAndComesBackAsOneStep() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val gone = listOf(AnnotationsDocument.SQUARE.id, AnnotationsDocument.NOTE.id, AnnotationsDocument.LINE.id)
            val result = session.edit(DocumentEdit.DeleteAnnotations(PAGE, gone))
            assertRedraws(result, AnnotationsDocument.SQUARE.content.bounds)
            assertRedraws(result, AnnotationsDocument.LINE.content.bounds)
            val thread = gone + AnnotationsDocument.REPLY.id + AnnotationsDocument.STATUS.id
            assertThat(session.annotations(PAGE).map { it.id })
                .containsExactlyElementsIn(AnnotationsDocument.PAGE_ONE.map { it.id } - thread.toSet()).inOrder()

            val _ = session.undo()
            assertNear(session.annotations(PAGE), AnnotationsDocument.PAGE_ONE)
        }
    }

    @Test
    fun anEraserSplitsTheInkItCrossesAndDeletesInkItTakesWhole() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val crossed = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, STROKE)).added)
            val dot = STROKE.copy(bounds = Rect(390f, 290f, 410f, 310f), ink = listOf(listOf(Point(400f, 300f))), outline = emptyList())
            val taken = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, dot)).added)
            val far = STROKE.copy(ink = listOf(listOf(Point(100f, 500f), Point(300f, 500f))), outline = emptyList())
            val untouched = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, far)).added)
            val before = session.annotations(PAGE)

            val result = session.edit(DocumentEdit.EraseInk(PAGE, listOf(Point(200f, 280f), Point(200f, 320f), Point(400f, 300f)), RADIUS))
            assertRedraws(result, Rect(195f, 297f, 205f, 303f))
            val read = session.annotations(PAGE).associateBy { it.id }
            assertThat(read.keys).containsExactly(crossed, untouched)
            val pieces = read.getValue(crossed).content.ink
            assertWithMessage("$pieces").that(pieces).hasSize(2)
            assertWithMessage("${pieces[0]}").that(pieces[0].first().isNear(Point(100f, 300f))).isTrue()
            assertWithMessage(
                "${pieces[0]}"
            ).that(abs(pieces[0].last().x - (200f - RADIUS - STROKE.borderWidth / 2))).isAtMost(EDGE_TOLERANCE)
            assertWithMessage(
                "${pieces[1]}"
            ).that(abs(pieces[1].first().x - (200f + RADIUS + STROKE.borderWidth / 2))).isAtMost(EDGE_TOLERANCE)
            assertWithMessage("${pieces[1]}").that(pieces[1].last().isNear(Point(300f, 300f))).isTrue()
            assertThat(read.getValue(crossed).content.bounds.right).isAtMost(STROKE.bounds.right + EDGE_TOLERANCE)
            assertContentNear(read.getValue(untouched).content, before.single { it.id == untouched }.content, "untouched")

            val _ = session.undo()
            assertThat(session.annotations(PAGE).map { it.id }).containsExactly(crossed, taken, untouched).inOrder()
            assertThat(session.annotations(PAGE).single { it.id == crossed }.content.ink).isEqualTo(STROKE.ink)
        }
    }

    @Test
    fun anEraserThatTouchesOnlyTheEdgeOfAThickStrokeCutsIt() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val thick = STROKE.copy(bounds = Rect(90f, 290f, 310f, 310f), borderWidth = THICK, outline = emptyList())
            val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, thick)).added)
            // Down across the stroke's lower edge, at 310, never nearer its middle line than 12 points.
            val _ = session.edit(DocumentEdit.EraseInk(PAGE, listOf(Point(200f, 312f), Point(200f, 330f)), RADIUS))

            val pieces = session.annotations(PAGE).first { it.id == id }.content.ink
            assertWithMessage("$pieces").that(pieces).hasSize(2)
        }
    }

    @Test
    fun anEraserOnAPageWithoutInkLeavesTheDocumentUnchanged() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val _ = session.edit(DocumentEdit.EraseInk(PAGE, listOf(Point(200f, 400f)), RADIUS))
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
    }

    @Test
    fun anEraserThatMissesChangesNothing() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val _ = session.edit(DocumentEdit.AddAnnotation(PAGE, STROKE))
            val before = session.annotations(PAGE)
            val _ = session.edit(DocumentEdit.EraseInk(PAGE, listOf(Point(200f, 400f)), RADIUS))
            assertThat(session.annotations(PAGE).map { it.content.ink }).isEqualTo(before.map { it.content.ink })
        }
    }

    private fun smoke(): DocumentSource = smokeSource().also(sources::add)

    private fun annotated(): DocumentSource = annotationsSource().also(sources::add)

    /**
     * Whether [result] has the middle of [area] drawn again: the areas an engine reports cover what an annotation draws,
     * which can lie inside the rectangle a file gives it.
     */
    private fun assertRedraws(result: EditResult, area: Rect) {
        val covered = result.changes.filter { it.page == PAGE }.flatMap { it.areas }
        val middle = Point((area.left + area.right) / 2, (area.top + area.bottom) / 2)
        assertWithMessage(
            "${result.changes} redraw $middle"
        ).that(covered.any { it.coversNear(Rect(middle.x, middle.y, middle.x, middle.y)) })
            .isTrue()
    }

    private fun assertNear(actual: List<Annotation>, expected: List<Annotation>) {
        assertThat(actual.map { it.id }).containsExactlyElementsIn(expected.map { it.id }).inOrder()
        for ((read, wanted) in actual.zip(expected)) {
            assertContentNear(read.content, wanted.content, "${wanted.id}", boundsFromPoints = wanted.content.pointCount > 0)
        }
    }

    /** Equal in what an edit here changes, places within [POINT_TOLERANCE]; with [boundsFromPoints], bounds hold the points. */
    private fun assertContentNear(
        actual: AnnotationContent,
        expected: AnnotationContent,
        where: String,
        boundsFromPoints: Boolean = false
    ) {
        val wanted = expected.normalized()
        assertWithMessage("$where kind").that(actual.kind).isEqualTo(wanted.kind)
        assertWithMessage(
            "$where colors"
        ).that(listOf(actual.color, actual.interiorColor)).isEqualTo(listOf(wanted.color, wanted.interiorColor))
        assertWithMessage("$where opacity").that(actual.opacity).isWithin(OPACITY_TOLERANCE).of(wanted.opacity)
        assertWithMessage("$where border").that(actual.borderWidth).isEqualTo(wanted.borderWidth)
        assertWithMessage("$where text").that(listOf(actual.text, actual.author, actual.inReplyTo))
            .isEqualTo(listOf(wanted.text, wanted.author, wanted.inReplyTo))
        assertWithMessage("$where note").that(listOf(actual.icon, actual.state)).isEqualTo(listOf(wanted.icon, wanted.state))
        val points = { content: AnnotationContent ->
            content.quads.flatMap { listOf(it.upperLeft, it.upperRight, it.lowerLeft, it.lowerRight) } + content.ink.flatten() +
                content.vertices + listOfNotNull(content.line?.start, content.line?.end, content.callout)
        }
        val actualPoints = points(actual)
        val wantedPoints = points(wanted)
        assertWithMessage("$where points $actualPoints").that(actualPoints.size).isEqualTo(wantedPoints.size)
        actualPoints.zip(wantedPoints).forEach { (a, b) -> assertWithMessage("$where point $a, not $b").that(a.isNear(b)).isTrue() }
        if (boundsFromPoints) {
            for (point in wantedPoints) {
                assertWithMessage(
                    "$where bounds ${actual.bounds} hold $point"
                ).that(actual.bounds.coversNear(Rect(point.x, point.y, point.x, point.y)))
                    .isTrue()
            }
        } else {
            assertWithMessage("$where bounds ${actual.bounds}, not ${wanted.bounds}").that(actual.bounds.isNear(wanted.bounds)).isTrue()
        }
    }

    private fun Point.isNear(other: Point): Boolean = abs(x - other.x) <= POINT_TOLERANCE && abs(y - other.y) <= POINT_TOLERANCE

    private fun Rect.isNear(other: Rect): Boolean = listOf(left - other.left, top - other.top, right - other.right, bottom - other.bottom)
        .all { abs(it) <= POINT_TOLERANCE }

    private fun Rect.coversNear(other: Rect): Boolean = left <= other.left + POINT_TOLERANCE && top <= other.top + POINT_TOLERANCE &&
        right >= other.right - POINT_TOLERANCE && bottom >= other.bottom - POINT_TOLERANCE

    private companion object {
        val PAGE = PageIndex(0)
        const val DX = 20f
        const val DY = 30f
        const val BLUE = 0x0000FF
        const val HALF = 0.5f
        const val RADIUS = 5f
        const val THICK = 20f

        /** Where the eraser's reach ends along a line is found by halving, and the engine keeps it in its own coordinates. */
        const val EDGE_TOLERANCE = 0.05f

        /** In points, as in [DocumentEditingContract]; places pass through float arithmetic in the engine's coordinates. */
        const val POINT_TOLERANCE = 0.02f
        const val OPACITY_TOLERANCE = 0.01f

        /** How near a box written to a file comes to the one given: the file's numbers are rounded to hundredths. */
        const val BOX_TOLERANCE = 0.02f

        /** A level stroke 6 points wide, with the outline a pen gives it. */
        val STROKE = AnnotationContent(
            kind = AnnotationKind.Ink,
            bounds = Rect(97f, 297f, 303f, 303f),
            color = 0x1565C0,
            borderWidth = 6f,
            ink = listOf(listOf(Point(100f, 300f), Point(300f, 300f))),
            outline = listOf(listOf(Point(97f, 297f), Point(303f, 297f), Point(303f, 303f), Point(97f, 303f))),
        )
    }
}
