// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import kotlin.math.abs

/**
 * How every [DocumentEngine] reads annotations and edits documents (ADR 0035), checked against `annotations.pdf`
 * ([AnnotationsDocument]) and `smoke.pdf` ([SmokeDocument]).
 *
 * Subclass it once per engine, like [DocumentEngineContract]: the fake on the JVM, MuPDF in process and across
 * processes in instrumented tests.
 */
@Suppress("TooManyFunctions")
abstract class DocumentEditingContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of `smoke.pdf`. */
    protected abstract fun smokeSource(): DocumentSource

    /** A new source with the content of `annotations.pdf`. */
    protected abstract fun annotationsSource(): DocumentSource

    /** Runs after each test once its sources are closed; the fake checks for leaked sessions and pixels here. */
    protected open fun verifyAfterTest() = Unit

    protected val engine: DocumentEngine by lazy { createEngine() }

    private val sources = mutableListOf<DocumentSource>()

    private fun smoke(): DocumentSource = smokeSource().also(sources::add)

    private fun annotated(): DocumentSource = annotationsSource().also(sources::add)

    @After
    fun closeSourcesAndVerify() {
        sources.forEach { it.close() }
        verifyAfterTest()
    }

    @Test
    fun readsTheAnnotationsOtherAppsMade() = runTest {
        engine.openOrFail(annotated()).use { session ->
            assertAnnotationsNear(session.annotations(PageIndex(0)), AnnotationsDocument.PAGE_ONE)
            assertAnnotationsNear(session.annotations(PageIndex(1)), AnnotationsDocument.PAGE_TWO)
        }
    }

    @Test
    fun aPageWithoutAnnotationsHasNone() = runTest {
        engine.openOrFail(smoke()).use { session ->
            assertThat(session.annotations(PageIndex(0))).isEmpty()
            assertThat(session.annotations(PageIndex(1))).isEmpty()
        }
    }

    @Test
    fun readingAnnotationsChangesNothing() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val _ = session.annotations(PageIndex(0))
            session.render(RenderRequest.wholePage(PageIndex(0), session.pageSize(PageIndex(0)), zoom = 1f)).close()
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
    }

    @Test
    fun signatureFieldsAreCounted() = runTest {
        engine.openOrFail(smoke()).use { session -> assertThat(session.info.signatureCount).isEqualTo(0) }
        engine.openOrFail(annotated()).use { session ->
            assertThat(session.info.signatureCount).isEqualTo(AnnotationsDocument.SIGNATURE_FIELDS)
        }
    }

    @Test
    fun anAddedAnnotationIsReadAndDrawnAndCanBeUndoneAndRedone() = runTest {
        engine.openOrFail(smoke()).use { session ->
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)

            val added = session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE))
            val id = checkNotNull(added.added) { "An added annotation has an id" }
            assertCovers(added, RED_SQUARE.bounds)
            assertThat(added.state).isEqualTo(EditState(canUndo = true, canRedo = false, hasUnsavedChanges = true))
            val read = session.annotations(PAGE).single()
            assertThat(read.id).isEqualTo(id)
            assertContentNear(read.content, RED_SQUARE, "added")
            assertColorAt(session, SQUARE_CENTER, RED)

            val undone = session.undo()
            assertCovers(undone, RED_SQUARE.bounds)
            assertThat(undone.added).isNull()
            assertThat(undone.state.canUndo).isFalse()
            assertThat(undone.state.canRedo).isTrue()
            assertThat(session.annotations(PAGE)).isEmpty()
            assertColorAt(session, SQUARE_CENTER, WHITE)

            val redone = session.redo()
            assertCovers(redone, RED_SQUARE.bounds)
            assertThat(redone.state.canUndo).isTrue()
            assertThat(redone.state.canRedo).isFalse()
            assertThat(session.annotations(PAGE).map { it.id }).containsExactly(id)
            assertColorAt(session, SQUARE_CENTER, RED)
        }
    }

    @Test
    fun aChangedAnnotationKeepsItsIdAndCoversOldAndNewPlaces() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE)).added)
            val moved = RED_SQUARE.copy(bounds = MOVED, interiorColor = BLUE_RGB, color = BLUE_RGB, text = "Moved", author = "Sam")

            val changed = session.edit(DocumentEdit.ChangeAnnotation(PAGE, id, moved))
            assertThat(changed.added).isNull()
            assertCovers(changed, RED_SQUARE.bounds)
            assertCovers(changed, MOVED)
            val read = session.annotations(PAGE).single()
            assertThat(read.id).isEqualTo(id)
            assertContentNear(read.content, moved, "changed")
            assertColorAt(session, SQUARE_CENTER, WHITE)
            assertColorAt(session, MOVED_CENTER, BLUE)

            session.undo()
            assertContentNear(session.annotations(PAGE).single().content, RED_SQUARE, "after undo")
            assertColorAt(session, SQUARE_CENTER, RED)
        }
    }

    @Test
    fun aDeletedAnnotationComesBackWithItsIdOnUndo() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val deleted = session.edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(AnnotationsDocument.SQUARE.id)))
            assertCovers(deleted, AnnotationsDocument.SQUARE.content.bounds)
            assertThat(session.annotations(PAGE).map { it.id }).doesNotContain(AnnotationsDocument.SQUARE.id)

            session.undo()
            assertAnnotationsNear(session.annotations(PAGE), AnnotationsDocument.PAGE_ONE)
        }
    }

    @Test
    fun annotationsOfEveryKindTheEngineMakesKeepTheirPoints() = runTest {
        engine.openOrFail(smoke()).use { session ->
            for (content in MADE) {
                val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, content)).added)
                val read = session.annotations(PAGE).single { it.id == id }
                assertContentNear(read.content, content, content.kind.name, boundsFromPoints = true)
            }
            assertThat(session.annotations(PAGE)).hasSize(MADE.size)
        }
    }

    @Test
    fun shapesKeepTheirFillLineEndingsAndClouds() = runTest {
        engine.openOrFail(smoke()).use { session ->
            for (content in SHAPES) {
                val added = session.edit(DocumentEdit.AddAnnotation(PAGE, content))
                val id = checkNotNull(added.added)
                val read = session.annotations(PAGE).single { it.id == id }
                assertContentNear(read.content, content, content.kind.name, boundsFromPoints = content.pointCount > 0)
                // A cloud's arcs reach beyond the shape's own box, by their radius.
                val reach = if (content.cloudiness > 0f) content.cloudiness * CLOUD_RADIUS_PER_CLOUDINESS + content.borderWidth / 2 else 0f
                val points = content.vertices + listOfNotNull(content.line?.start, content.line?.end)
                val box = if (points.isEmpty()) {
                    content.bounds
                } else {
                    Rect(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
                }
                assertCovers(added, Rect(box.left - reach, box.top - reach, box.right + reach, box.bottom + reach))
            }
            assertColorAt(session, CLOUDY_SQUARE_CENTER, BLUE)
        }
    }

    @Test
    fun aCloudAndLineEndingsCanBeTakenAwayAndComeBackOnUndo() = runTest {
        engine.openOrFail(smoke()).use { session ->
            for (content in SHAPES.filter { it.cloudiness > 0f || it.lineStart != LineEnding.None || it.lineEnd != LineEnding.None }) {
                val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, content)).added)
                val plain = content.copy(cloudiness = 0f, lineStart = LineEnding.None, lineEnd = LineEnding.None)
                session.edit(DocumentEdit.ChangeAnnotation(PAGE, id, plain))
                val fromPoints = content.pointCount > 0
                assertContentNear(session.annotations(PAGE).single { it.id == id }.content, plain, "plain ${content.kind}", fromPoints)

                session.undo()
                assertContentNear(session.annotations(PAGE).single { it.id == id }.content, content, "${content.kind} again", fromPoints)
            }
        }
    }

    @Test
    fun aTextBoxIsFittedToItsTextAndKeepsItsStyleAndCallout() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val added = session.edit(DocumentEdit.AddAnnotation(PAGE, CALLOUT))
            val id = checkNotNull(added.added)
            val read = session.annotations(PAGE).single { it.id == id }.content
            assertContentNear(read, CALLOUT, "callout", boundsFromPoints = true)
            val box = read.bounds
            assertWithMessage("$box keeps its top left").that(Point(box.left, box.top).isNear(Point(100f, 400f))).isTrue()
            assertWithMessage("$box is narrower than given").that(box.right).isLessThan(CALLOUT.bounds.right)
            assertWithMessage("$box holds a line").that(box.height).isAtLeast(CALLOUT.fontSize)
            assertCovers(added, Rect(CALLOUT_POINT.x, box.top, box.right, CALLOUT_POINT.y))
            // Filled inside its border.
            assertColorAt(session, Point(box.right - 3f, box.bottom - 3f), YELLOW)
        }
    }

    @Test
    fun aTextBoxGrowsWithItsLinesAndWrapsLongOnes() = runTest {
        engine.openOrFail(smoke()).use { session ->
            suspend fun boxOf(text: String): Rect {
                val content = AnnotationContent(AnnotationKind.FreeText, Rect(100f, 100f, 300f, 120f), color = 0, text = text)
                val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, content)).added)
                return session.annotations(PAGE).single { it.id == id }.content.bounds
            }
            val one = boxOf("One line")
            val three = boxOf("One line\nand another\nand a third")
            val wrapped = boxOf("A long line of words that cannot fit in a box two hundred points wide at this size")
            assertWithMessage("$three below $one").that(three.height).isAtLeast(one.height * 2.5f)
            assertWithMessage("$wrapped").that(wrapped.height).isAtLeast(one.height * 2f)
            assertWithMessage("$wrapped").that(wrapped.right).isAtMost(300f + POINT_TOLERANCE)
            val blankLines = boxOf("Above\n\n\nbelow")
            assertWithMessage("$blankLines keeps its blank lines").that(blankLines.height).isGreaterThan(three.height)
        }
    }

    @Test
    fun textInEveryDirectionAndScriptIsKeptAndRightToLeftTextKeepsTheRightSide() = runTest {
        engine.openOrFail(smoke()).use { session ->
            for (text in listOf("שלום עולם, hello", "مرحبا بالعالم", "日本語のテキスト", "中文文本", "한국어 텍스트", "Ünïcödé & <tags>")) {
                val content = AnnotationContent(AnnotationKind.FreeText, Rect(100f, 600f, 400f, 620f), color = 0, text = text)
                val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, content)).added)
                val read = session.annotations(PAGE).single { it.id == id }.content
                assertWithMessage(text).that(read.text).isEqualTo(text)
                val rightToLeft = text.first().let { it in '\u0590'..'\u06FF' }
                val kept = if (rightToLeft) read.bounds.right - 400f else read.bounds.left - 100f
                assertWithMessage("$text in ${read.bounds}").that(abs(kept)).isAtMost(POINT_TOLERANCE)
                assertWithMessage("$text in ${read.bounds}").that(read.bounds.width).isLessThan(300f)
            }
        }
    }

    @Test
    fun aCalloutCanBeTakenAwayAndComesBackOnUndo() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, CALLOUT)).added)
            val box = session.annotations(PAGE).single { it.id == id }.content
            val plain = box.copy(callout = null, lineStart = LineEnding.None)
            session.edit(DocumentEdit.ChangeAnnotation(PAGE, id, plain))
            val read = session.annotations(PAGE).single { it.id == id }.content
            assertContentNear(read, plain, "without callout")

            session.undo()
            assertContentNear(session.annotations(PAGE).single { it.id == id }.content, box, "callout again")
        }
    }

    @Test
    fun markedTextKeepsItsQuadsInTheDirectionOfItsText() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val line = Quad.of(Rect(72f, 58f, 330f, 72f))
            // Read left to right, right to left, top to bottom (the tops of the letters to the right), and on a slant.
            val directions = listOf(
                line,
                line.reversed(),
                Quad(
                    upperLeft = Point(114f, 100f),
                    upperRight = Point(114f, 300f),
                    lowerLeft = Point(100f, 100f),
                    lowerRight = Point(100f, 300f)
                ),
                Quad(
                    upperLeft = Point(100f, 400f),
                    upperRight = Point(300f, 300f),
                    lowerLeft = Point(106f, 412f),
                    lowerRight = Point(306f, 312f)
                ),
            )
            val kinds = listOf(AnnotationKind.Highlight, AnnotationKind.Underline, AnnotationKind.StrikeOut, AnnotationKind.Squiggly)
            for (kind in kinds) {
                for (quad in directions) {
                    val content = AnnotationContent(
                        kind = kind,
                        bounds = quad.bounds,
                        color = 0x1565C0,
                        opacity = 0.5f,
                        quads = listOf(quad, line)
                    )
                    val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, content)).added)
                    val read = session.annotations(PAGE).single { it.id == id }
                    assertContentNear(read.content, content, "$kind over $quad", boundsFromPoints = true)
                }
            }
        }
    }

    @Test
    fun inkWithAnOutlineIsReportedThroughItsInkAndCoversItsOutline() = runTest {
        engine.openOrFail(smoke()).use { session ->
            // A stroke whose width grows from 4 to 20 points: its outline reaches well beyond its border.
            val outline = listOf(Point(98f, 98f), Point(200f, 90f), Point(210f, 100f), Point(200f, 110f), Point(98f, 102f))
            val content = AnnotationContent(
                kind = AnnotationKind.Ink,
                bounds = Rect(98f, 90f, 210f, 110f),
                color = 0x1565C0,
                opacity = 0.5f,
                borderWidth = 12f,
                ink = listOf(listOf(Point(100f, 100f), Point(200f, 100f))),
                outline = listOf(outline),
            )
            val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, content)).added)
            val read = session.annotations(PAGE).single { it.id == id }.content

            assertContentNear(read, content, "Ink with an outline", boundsFromPoints = true)
            assertThat(read.outline).isEmpty()
            for (point in outline) assertWithMessage("${read.bounds} hold $point").that(read.bounds.holdsNear(point)).isTrue()
        }
    }

    @Test
    fun whatAKindDoesNotHaveIsNotKept() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val note = AnnotationContent(
                kind = AnnotationKind.Text,
                bounds = Rect(400f, 400f, 420f, 420f),
                interiorColor = 0x00FF00,
                borderWidth = 5f,
                text = "A note",
                lineStart = LineEnding.OpenArrow,
                lineEnd = LineEnding.Circle,
                cloudiness = 1f,
            )
            val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, note)).added)
            val read = session.annotations(PAGE).single { it.id == id }.content
            assertThat(read.interiorColor).isNull()
            assertThat(read.borderWidth).isEqualTo(0f)
            assertThat(listOf(read.lineStart, read.lineEnd)).containsExactly(LineEnding.None, LineEnding.None)
            assertThat(read.cloudiness).isEqualTo(0f)
        }
    }

    @Test
    fun aReplyPointsToTheAnnotationItAnswers() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val reply = AnnotationContent(
                kind = AnnotationKind.Text,
                bounds = AnnotationsDocument.NOTE.content.bounds,
                text = "Agreed",
                author = "Noa",
                inReplyTo = AnnotationsDocument.NOTE.id,
            )
            val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, reply)).added)
            assertThat(session.annotations(PAGE).single { it.id == id }.content.inReplyTo).isEqualTo(AnnotationsDocument.NOTE.id)
        }
    }

    @Test
    fun aNoteKeepsItsIconAndARepliesStatus() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val note = AnnotationContent(
                kind = AnnotationKind.Text,
                bounds = Rect(400f, 400f, 420f, 420f),
                color = 0x4FC3F7,
                text = "Check this",
                author = "Ana",
                icon = NoteIcon.Help,
            )
            val noteId = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, note)).added)
            val status = note.copy(text = "Rejected", icon = NoteIcon.Note, inReplyTo = noteId, state = NoteState.Rejected)
            val statusId = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, status)).added)
            val mark = status.copy(text = "", state = NoteState.Marked)
            val markId = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, mark)).added)
            val read = session.annotations(PAGE).associateBy { it.id }
            assertContentNear(checkNotNull(read[noteId]).content, note, "Note")
            assertContentNear(checkNotNull(read[statusId]).content, status, "Status")
            assertContentNear(checkNotNull(read[markId]).content, mark, "Mark")

            // A status taken back by a change is a plain reply again, seen on the page.
            val _ = session.edit(DocumentEdit.ChangeAnnotation(PAGE, statusId, status.copy(state = null)))
            assertThat(session.annotations(PAGE).single { it.id == statusId }.content.state).isNull()
        }
    }

    @Test
    fun onlyRepliesToANoteHaveAStatus() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val note = AnnotationContent(kind = AnnotationKind.Text, bounds = Rect(400f, 400f, 420f, 420f), state = NoteState.Accepted)
            val square = RED_SQUARE.copy(icon = NoteIcon.Key, state = NoteState.Accepted)
            val noteId = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, note)).added)
            val squareId = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, square)).added)
            val read = session.annotations(PAGE).associateBy { it.id }
            assertThat(checkNotNull(read[noteId]).content.state).isNull()
            assertThat(listOf(checkNotNull(read[squareId]).content.icon, read[squareId]?.content?.state))
                .containsExactly(NoteIcon.Note, null).inOrder()
        }
    }

    @Test
    fun deletingANoteDeletesItsThreadAsOneStep() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val note = AnnotationsDocument.NOTE
            val answer = AnnotationContent(
                kind = AnnotationKind.Text,
                bounds = note.content.bounds,
                text = "To the answer",
                inReplyTo = AnnotationsDocument.REPLY.id,
            )
            val answerId = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, answer)).added)
            val before = session.annotations(PAGE).map { it.id }
            val thread = setOf(note.id, AnnotationsDocument.REPLY.id, AnnotationsDocument.STATUS.id, answerId)

            val _ = session.edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(note.id)))
            assertThat(session.annotations(PAGE).map { it.id }).containsExactlyElementsIn(before - thread).inOrder()

            val _ = session.undo()
            assertThat(session.annotations(PAGE).map { it.id }).containsExactlyElementsIn(before).inOrder()
        }
    }

    /** What the viewer relies on to render again only what changed (ADR 0048), at a zoom where pixels fall between points. */
    @Test
    fun everyPixelAStepChangesIsNearTheAreasItReportsAndRendersAloneAsOnThePage() = runTest {
        engine.openOrFail(smoke()).use { session ->
            var before = ChangedPixels.wholePage(session, PAGE)
            var changed = 0
            suspend fun check(what: String, result: EditResult) {
                val after = ChangedPixels.assertOnlyNearItsAreas(session, PAGE, before, result, what)
                changed += after.changedPixels
                before = after
            }
            for (content in MADE) check("adding a ${content.kind}", session.edit(DocumentEdit.AddAnnotation(PAGE, content)))
            val added = session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE))
            check("adding a square", added)
            val square = listOf(checkNotNull(added.added))
            check("moving it", session.edit(DocumentEdit.MoveAnnotations(PAGE, square, Placement(RED_SQUARE.bounds, MOVED))))
            check("restyling it", session.edit(DocumentEdit.RestyleAnnotations(PAGE, square, color = BLUE_RGB, opacity = 0.5f)))
            check("deleting it", session.edit(DocumentEdit.DeleteAnnotations(PAGE, square)))
            check("undoing that", session.undo())
            check("undoing the style", session.undo())
            check("redoing it", session.redo())
            assertThat(changed).isGreaterThan(0)
        }
    }

    @Test
    fun anEditAfterAnUndoDropsWhatCouldBeRedone() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val _ = session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE))
            val _ = session.undo()
            val after = session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE.copy(bounds = MOVED)))
            assertThat(after.state.canRedo).isFalse()
            assertThat(session.annotations(PAGE).map { it.content.bounds.left }).containsExactly(MOVED.left)
        }
    }

    @Test
    fun editsOnOnePageChangeOnlyThatPage() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val result = session.edit(DocumentEdit.AddAnnotation(PageIndex(1), RED_SQUARE))
            assertThat(result.changes.map { it.page }.distinct()).containsExactly(PageIndex(1))
            assertThat(session.annotations(PageIndex(0))).isEmpty()
            assertThat(session.annotations(PageIndex(1))).hasSize(1)
        }
    }

    @Test
    fun undoAndRedoWithNothingToTakeBackFail() = runTest {
        engine.openOrFail(smoke()).use { session ->
            assertThrowsSuspending<IllegalStateException> { session.undo() }
            assertThrowsSuspending<IllegalStateException> { session.redo() }
            val _ = session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE))
            assertThrowsSuspending<IllegalStateException> { session.redo() }
        }
    }

    @Test
    fun editsOfAnnotationsThatAreNotThereFail() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val missing = AnnotationId(9_999)
            assertThrowsSuspending<IllegalArgumentException> { session.edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(missing))) }
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.ChangeAnnotation(PAGE, missing, RED_SQUARE))
            }
            // On another page than the one it is on.
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.DeleteAnnotations(PageIndex(1), listOf(AnnotationsDocument.SQUARE.id)))
            }
            // A link is an annotation in the file, but not one a reader edits.
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(AnnotationId(16))))
            }
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
    }

    @Test
    fun anAnnotationsKindCannotChange() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val asCircle = AnnotationsDocument.SQUARE.content.copy(kind = AnnotationKind.Circle)
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.ChangeAnnotation(PAGE, AnnotationsDocument.SQUARE.id, asCircle))
            }
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
    }

    @Test
    fun editsOutsideTheDocumentFail() = runTest {
        engine.openOrFail(smoke()).use { session ->
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.AddAnnotation(PageIndex(SmokeDocument.PAGE_COUNT), RED_SQUARE))
            }
            assertThrowsSuspending<IllegalArgumentException> { session.annotations(PageIndex(SmokeDocument.PAGE_COUNT)) }
        }
    }

    @Test
    fun aClosedSessionCannotBeEdited() = runTest {
        val session = engine.openOrFail(smoke())
        session.close()
        assertThrowsSuspending<IllegalStateException> { session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE)) }
        assertThrowsSuspending<IllegalStateException> { session.annotations(PAGE) }
        assertThrowsSuspending<IllegalStateException> { session.undo() }
        assertThrowsSuspending<IllegalStateException> { session.editState() }
    }

    @Test
    fun manyStepsUndoAndRedoInOrder() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val steps = 20
            val lefts = (0 until steps).map { 40f + it * 25f }
            for (left in lefts) session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE.copy(bounds = Rect(left, 500f, left + 20f, 520f))))
            for (count in steps - 1 downTo 0) {
                session.undo()
                assertWithMessage("after undoing to $count").that(session.annotations(PAGE)).hasSize(count)
            }
            assertThat(session.editState().canUndo).isFalse()
            repeat(steps) { session.redo() }
            assertThat(session.annotations(PAGE).map { it.content.bounds.left }).containsExactlyElementsIn(lefts).inOrder()
        }
    }

    @Test
    fun undoTakesBackTheLastEditAfterAnotherPageWasDrawn() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE)).added)
            // The annotations of page 2 have no appearance in the file, so drawing it makes the engine work them out.
            val second = PageIndex(1)
            session.render(RenderRequest.wholePage(second, session.pageSize(second), 1f)).close()

            val undone = session.undo()
            assertCovers(undone, RED_SQUARE.bounds)
            assertThat(undone.state.canUndo).isFalse()
            assertThat(session.annotations(PAGE).map { it.id }).doesNotContain(id)

            val redone = session.redo()
            assertCovers(redone, RED_SQUARE.bounds)
            assertThat(redone.state.canRedo).isFalse()
            assertThat(session.annotations(PAGE).map { it.id }).contains(id)
            assertAnnotationsNear(session.annotations(second), AnnotationsDocument.PAGE_TWO)
        }
    }

    private suspend fun assertColorAt(session: DocumentSession, point: Point, expected: Int) {
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), zoom = 1f)).use { pixels ->
            assertColorNear(pixels.argbAt(point.x.toInt(), point.y.toInt()), expected, tolerance = COLOR_TOLERANCE, where = "$point")
        }
    }

    private fun assertCovers(result: EditResult, area: Rect) {
        val covered = result.changes.filter { it.page == PAGE }.flatMap { it.areas }
        assertWithMessage("${result.changes} covers $area").that(covered.any { it.coversNear(area, POINT_TOLERANCE) }).isTrue()
    }

    private fun assertAnnotationsNear(actual: List<Annotation>, expected: List<Annotation>) {
        assertThat(actual.map { it.id }).containsExactlyElementsIn(expected.map { it.id }).inOrder()
        for ((read, wanted) in actual.zip(expected)) {
            // The area of an annotation drawn through points is the engine's to work out.
            val fromPoints = wanted.content.pointCount > 0
            assertContentNear(read.content, wanted.content, "${wanted.id}", boundsFromPoints = fromPoints)
            assertWithMessage("${wanted.id} created").that(read.created).isEqualTo(wanted.created)
            assertWithMessage("${wanted.id} modified").that(read.modified).isEqualTo(wanted.modified)
        }
    }

    /** Equal, except that places may differ by [POINT_TOLERANCE]; with [boundsFromPoints], the engine chose the bounds. */
    private fun assertContentNear(
        actual: AnnotationContent,
        expected: AnnotationContent,
        where: String,
        boundsFromPoints: Boolean = false
    ) {
        val wanted = expected.normalized()
        assertWithMessage("$where kind").that(actual.kind).isEqualTo(wanted.kind)
        assertWithMessage("$where colors").that(listOf(actual.color, actual.interiorColor))
            .isEqualTo(listOf(wanted.color, wanted.interiorColor))
        assertWithMessage("$where opacity").that(abs(actual.opacity - wanted.opacity)).isAtMost(OPACITY_TOLERANCE)
        assertWithMessage("$where border").that(actual.borderWidth).isEqualTo(wanted.borderWidth)
        assertWithMessage("$where text").that(listOf(actual.text, actual.author)).isEqualTo(listOf(wanted.text, wanted.author))
        assertWithMessage("$where reply").that(actual.inReplyTo).isEqualTo(wanted.inReplyTo)
        assertWithMessage("$where line endings").that(listOf(actual.lineStart, actual.lineEnd))
            .isEqualTo(listOf(wanted.lineStart, wanted.lineEnd))
        assertWithMessage("$where cloudiness").that(abs(actual.cloudiness - wanted.cloudiness)).isAtMost(OPACITY_TOLERANCE)
        assertWithMessage("$where font size").that(actual.fontSize).isWithin(OPACITY_TOLERANCE).of(wanted.fontSize)
        assertWithMessage("$where note").that(listOf(actual.icon, actual.state)).isEqualTo(listOf(wanted.icon, wanted.state))
        val callout = actual.callout
        val wantedCallout = wanted.callout
        assertWithMessage("$where callout $callout").that(callout == null).isEqualTo(wantedCallout == null)
        if (callout != null && wantedCallout != null) {
            assertWithMessage("$where callout $callout").that(callout.isNear(wantedCallout)).isTrue()
        }
        if (!boundsFromPoints) {
            assertWithMessage("$where bounds ${actual.bounds}").that(actual.bounds.isNear(wanted.bounds)).isTrue()
        }
        assertWithMessage("$where quads ${actual.quads}").that(actual.quads.size).isEqualTo(wanted.quads.size)
        actual.quads.zip(wanted.quads).forEach { (a, b) -> assertWithMessage("$where quad $a").that(a.isNear(b)).isTrue() }
        assertWithMessage("$where ink ${actual.ink}").that(actual.ink.map { it.size }).isEqualTo(wanted.ink.map { it.size })
        actual.ink.flatten().zip(wanted.ink.flatten()).forEach { (a, b) -> assertWithMessage("$where ink $a").that(a.isNear(b)).isTrue() }
        assertWithMessage("$where vertices ${actual.vertices}").that(actual.vertices.size).isEqualTo(wanted.vertices.size)
        actual.vertices.zip(wanted.vertices).forEach { (a, b) -> assertWithMessage("$where vertex $a").that(a.isNear(b)).isTrue() }
        val line = actual.line
        val wantedLine = wanted.line
        assertWithMessage("$where line $line").that(line == null).isEqualTo(wantedLine == null)
        if (line != null && wantedLine != null) {
            assertWithMessage("$where line $line").that(line.start.isNear(wantedLine.start) && line.end.isNear(wantedLine.end)).isTrue()
        }
        if (boundsFromPoints) {
            val points = wanted.quads.flatMap { listOf(it.upperLeft, it.lowerRight) } + wanted.ink.flatten() + wanted.vertices +
                listOfNotNull(wanted.line?.start, wanted.line?.end)
            for (point in points) {
                assertWithMessage("$where bounds ${actual.bounds} hold $point").that(actual.bounds.holdsNear(point)).isTrue()
            }
        }
    }

    private fun Point.isNear(other: Point): Boolean = abs(x - other.x) <= POINT_TOLERANCE && abs(y - other.y) <= POINT_TOLERANCE

    private fun Quad.isNear(other: Quad): Boolean = upperLeft.isNear(other.upperLeft) && upperRight.isNear(other.upperRight) &&
        lowerLeft.isNear(other.lowerLeft) && lowerRight.isNear(other.lowerRight)

    private fun Rect.isNear(other: Rect): Boolean = listOf(left - other.left, top - other.top, right - other.right, bottom - other.bottom)
        .all { abs(it) <= POINT_TOLERANCE }

    private fun Rect.holdsNear(point: Point): Boolean = point.x >= left - POINT_TOLERANCE && point.x <= right + POINT_TOLERANCE &&
        point.y >= top - POINT_TOLERANCE && point.y <= bottom + POINT_TOLERANCE

    private companion object {
        val PAGE = PageIndex(0)

        const val WHITE: Int = -0x1
        const val RED: Int = 0xFFFF0000.toInt()
        const val BLUE: Int = 0xFF0000FF.toInt()
        const val BLUE_RGB: Int = 0x0000FF
        const val YELLOW: Int = 0xFFFFFF00.toInt()

        val CALLOUT_POINT = Point(60f, 560f)

        /** A filled callout below the smoke document's green box, where the page is white, pointing down to its left. */
        val CALLOUT = AnnotationContent(
            kind = AnnotationKind.FreeText,
            bounds = Rect(100f, 400f, 400f, 420f),
            color = 0xFF0000,
            interiorColor = 0xFFFF00,
            borderWidth = 1f,
            text = "A callout",
            fontSize = 14f,
            callout = CALLOUT_POINT,
            lineStart = LineEnding.OpenArrow,
        )

        /** A filled square below the smoke document's green box, where the page is white. */
        val RED_SQUARE = AnnotationContent(
            kind = AnnotationKind.Square,
            bounds = Rect(100f, 400f, 200f, 500f),
            color = 0xFF0000,
            interiorColor = 0xFF0000,
            borderWidth = 2f,
            text = "A square",
            author = "Dana Levi",
        )
        val SQUARE_CENTER = Point(150f, 450f)
        val MOVED = Rect(300f, 600f, 400f, 700f)
        val MOVED_CENTER = Point(350f, 650f)

        /** One annotation of each kind the engine makes whose shape comes from points, and a note and a text box. */
        val MADE: List<AnnotationContent> = listOf(
            AnnotationContent(
                kind = AnnotationKind.Highlight,
                bounds = Rect(72f, 58f, 330f, 90f),
                color = 0xFFFF00,
                quads = listOf(Quad.of(Rect(72f, 58f, 330f, 90f))),
            ),
            AnnotationContent(
                kind = AnnotationKind.StrikeOut,
                bounds = Rect(72f, 58f, 200f, 90f),
                color = 0xFF0000,
                quads = listOf(Quad.of(Rect(72f, 58f, 200f, 90f))),
            ),
            AnnotationContent(
                kind = AnnotationKind.Ink,
                bounds = Rect(300f, 400f, 400f, 500f),
                color = 0x0000FF,
                borderWidth = 3f,
                ink = listOf(
                    listOf(Point(310f, 410f), Point(350f, 490f), Point(390f, 410f)),
                    listOf(Point(320f, 450f), Point(380f, 450f)),
                ),
            ),
            AnnotationContent(
                kind = AnnotationKind.Line,
                bounds = Rect(100f, 600f, 300f, 700f),
                color = 0x000000,
                line = LineSegment(Point(110f, 690f), Point(290f, 610f)),
            ),
            AnnotationContent(
                kind = AnnotationKind.Polygon,
                bounds = Rect(350f, 600f, 500f, 750f),
                color = 0x00FF00,
                interiorColor = 0x0000FF,
                vertices = listOf(Point(360f, 740f), Point(490f, 740f), Point(425f, 610f)),
            ),
            AnnotationContent(kind = AnnotationKind.Text, bounds = Rect(500f, 100f, 520f, 120f), color = 0xFFCC00, text = "A note"),
            AnnotationContent(kind = AnnotationKind.FreeText, bounds = Rect(100f, 760f, 300f, 800f), text = "Text box"),
        )

        /** One shape of each kind the shape tools make, with what they draw it with. */
        val SHAPES: List<AnnotationContent> = listOf(
            AnnotationContent(
                kind = AnnotationKind.Square,
                bounds = Rect(100f, 100f, 250f, 200f),
                color = 0xFF0000,
                interiorColor = 0x0000FF,
                borderWidth = 2f,
                cloudiness = 1f,
            ),
            AnnotationContent(
                kind = AnnotationKind.Circle,
                bounds = Rect(300f, 100f, 450f, 200f),
                color = 0x00FF00,
                interiorColor = 0xFFFF00,
                opacity = 0.5f,
                borderWidth = 4f,
            ),
            AnnotationContent(
                kind = AnnotationKind.Line,
                bounds = Rect(100f, 250f, 300f, 300f),
                color = 0x000000,
                interiorColor = 0x000000,
                borderWidth = 2f,
                line = LineSegment(Point(110f, 290f), Point(290f, 260f)),
                lineStart = LineEnding.ClosedArrow,
                lineEnd = LineEnding.OpenArrow,
            ),
            AnnotationContent(
                kind = AnnotationKind.PolyLine,
                bounds = Rect(350f, 250f, 500f, 350f),
                color = 0x1565C0,
                interiorColor = 0x1565C0,
                borderWidth = 1f,
                vertices = listOf(Point(360f, 340f), Point(400f, 260f), Point(450f, 340f), Point(490f, 260f)),
                lineStart = LineEnding.Circle,
                lineEnd = LineEnding.Slash,
            ),
            AnnotationContent(
                kind = AnnotationKind.Polygon,
                bounds = Rect(100f, 400f, 300f, 550f),
                color = 0xD32F2F,
                borderWidth = 2f,
                vertices = listOf(Point(120f, 530f), Point(280f, 530f), Point(200f, 420f)),
                cloudiness = 2f,
            ),
        )
        val CLOUDY_SQUARE_CENTER = Point(175f, 150f)

        /** How far a cloud's arcs reach for each step of cloudiness, as PDF readers draw them, besides the border's own part. */
        const val CLOUD_RADIUS_PER_CLOUDINESS = 4f

        /** In points: places go through float arithmetic in the engine's own coordinates. */
        const val POINT_TOLERANCE = 0.01f

        /** Opacity is stored in the file with limited precision. */
        const val OPACITY_TOLERANCE = 0.01f

        /** An annotation's border and fill are drawn with anti-aliasing; the middle of a filled square is exact. */
        const val COLOR_TOLERANCE = 4
    }
}
