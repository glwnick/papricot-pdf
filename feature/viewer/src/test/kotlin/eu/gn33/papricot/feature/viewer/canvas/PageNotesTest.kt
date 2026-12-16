// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.unit.IntRect
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Instant

class PageNotesTest {
    @Test
    fun aNoteHasItsRepliesAndTheRepliesToThemButNotOtherNotes() {
        val threads = NoteThreads.of(PAGE, listOf(NOTE, reply(2, to = 1), OTHER, reply(4, to = 2), reply(5, to = 3)))
        assertThat(threads.map { it.id.value }).containsExactly(1, 3).inOrder()
        assertThat(threads[0].replies.map { it.id.value }).containsExactly(2, 4).inOrder()
        assertThat(threads[1].replies.map { it.id.value }).containsExactly(5)
        assertThat(threads.map { it.page }).containsExactly(PAGE, PAGE)
    }

    @Test
    fun repliesAreInTheOrderTheyWereWrittenWhenEachSaysWhen() {
        val later = reply(2, to = 1, created = Instant.ofEpochSecond(200))
        val earlier = reply(3, to = 1, created = Instant.ofEpochSecond(100))
        assertThat(NoteThreads.of(PAGE, listOf(NOTE, later, earlier)).single().replies).containsExactly(earlier, later).inOrder()
    }

    @Test
    fun repliesWithoutATimeAreInThePagesOrder() {
        val dated = reply(2, to = 1, created = Instant.ofEpochSecond(200))
        val undated = reply(3, to = 1)
        assertThat(NoteThreads.of(PAGE, listOf(NOTE, dated, undated)).single().replies).containsExactly(dated, undated).inOrder()
    }

    @Test
    fun theStatusIsTheLastReviewStateAndNoReply() {
        val accepted = reply(2, to = 1, state = NoteState.Accepted)
        val marked = reply(3, to = 1, state = NoteState.Marked)
        val rejected = reply(4, to = 1, state = NoteState.Rejected)
        val answer = reply(5, to = 1)
        val thread = NoteThreads.of(PAGE, listOf(NOTE, accepted, rejected, marked, answer)).single()
        assertThat(thread.status).isEqualTo(rejected)
        assertThat(thread.state).isEqualTo(NoteState.Rejected)
        assertThat(thread.replies).containsExactly(answer)
    }

    @Test
    fun repliesToAnythingButANoteOrInALoopBelongToNone() {
        val highlight = Annotation(AnnotationId(6), AnnotationContent(kind = AnnotationKind.Highlight, bounds = BOUNDS))
        val loop = listOf(reply(7, to = 8), reply(8, to = 7))
        val threads = NoteThreads.of(PAGE, listOf(NOTE, highlight, reply(9, to = 6), reply(10, to = 99)) + loop)
        assertThat(threads.single().replies).isEmpty()
    }

    @Test
    fun notesAreReadOnceForAVersionAndAgainForANewOne() = runTest {
        var reads = 0
        var text = "First"
        val notes = DocumentNotes { _ ->
            reads++
            listOf(NOTE.copy(content = NOTE.content.copy(text = text)))
        }
        notes.load(listOf(PAGE), version = 0)
        notes.load(listOf(PAGE), version = 0)
        assertThat(reads).isEqualTo(1)
        text = "Second"
        notes.load(listOf(PAGE), version = 1)
        assertThat(reads).isEqualTo(2)
        assertThat(notes.ofPages.getValue(PAGE).single().note.content.text).isEqualTo("Second")
    }

    @Test
    fun aPageOffScreenIsLetGoAndItsThreadIsAsLastShownUntilReadAgain() = runTest {
        val notes = DocumentNotes { listOf(NOTE) }
        notes.load(listOf(PAGE), version = 0)
        val shown = notes.threadOf(PAGE, NOTE.id, last = null)
        assertThat(shown?.note).isEqualTo(NOTE)
        notes.load(listOf(PAGE + 1), version = 0)
        assertThat(notes.ofPages.keys).containsExactly(PAGE + 1)
        assertThat(notes.threadOf(PAGE, NOTE.id, last = shown)).isSameInstanceAs(shown)
    }

    @Test
    fun aThreadReadAgainWithoutItsNoteIsGone() = runTest {
        var annotations = listOf(NOTE)
        val notes = DocumentNotes { annotations }
        notes.load(listOf(PAGE), version = 0)
        val shown = notes.threadOf(PAGE, NOTE.id, last = null)
        annotations = emptyList()
        notes.reload(PAGE, version = 1)
        assertThat(notes.threadOf(PAGE, NOTE.id, last = shown)).isNull()
    }

    @Test
    fun aNoteIsFoundWithinReachOfItsIcon() = runTest {
        val notes = DocumentNotes { listOf(NOTE) }
        notes.load(listOf(PAGE), version = 0)
        assertThat(notes.noteAt(PAGE, Point(115f, 115f), reach = 0f)?.id).isEqualTo(NOTE.id)
        assertThat(notes.noteAt(PAGE, Point(125f, 110f), reach = 10f)?.id).isEqualTo(NOTE.id)
        assertThat(notes.noteAt(PAGE, Point(125f, 110f), reach = 2f)).isNull()
        assertThat(notes.noteAt(PAGE + 1, Point(115f, 115f), reach = 10f)).isNull()
    }

    @Test
    fun aSmallNoteIsTouchedOverATargetAroundItsMiddle() {
        val geometry = PageGeometry(0, 0, CHILD, CHILD, 0, 0, CHILD, CHILD, 1f, 1f)
        assertThat(touchArea(IntRect(100, 100, 120, 120), least = 48, geometry)).isEqualTo(IntRect(86, 86, 134, 134))
        assertThat(touchArea(IntRect(100, 100, 200, 160), least = 48, geometry)).isEqualTo(IntRect(100, 100, 200, 160))
    }

    @Test
    fun aTargetAtTheEdgeStaysWithinThePage() {
        val geometry = PageGeometry(0, 0, CHILD, CHILD, 0, 0, CHILD, CHILD, 1f, 1f)
        assertThat(touchArea(IntRect(0, 490, 20, 500), least = 48, geometry)).isEqualTo(IntRect(0, 452, 48, 500))
    }

    private companion object {
        const val PAGE = 2
        const val CHILD = 500
        val BOUNDS = Rect(110f, 110f, 120f, 120f)
        val NOTE = Annotation(AnnotationId(1), AnnotationContent(kind = AnnotationKind.Text, bounds = BOUNDS, text = "Note"))
        val OTHER = Annotation(AnnotationId(3), AnnotationContent(kind = AnnotationKind.Text, bounds = BOUNDS, text = "Other"))

        fun reply(id: Int, to: Int, created: Instant? = null, state: NoteState? = null) = Annotation(
            AnnotationId(id),
            AnnotationContent(kind = AnnotationKind.Text, bounds = BOUNDS, text = "Reply $id", inReplyTo = AnnotationId(to), state = state),
            created = created,
        )
    }
}
