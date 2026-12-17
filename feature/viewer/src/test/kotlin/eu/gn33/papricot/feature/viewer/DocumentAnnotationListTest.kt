// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.snapshots.Snapshot
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.AnnotationsDocument
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.feature.viewer.DocumentAnnotationList.Progress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DocumentAnnotationListTest {
    private val engine = FakeDocumentEngine()

    /** What happened, in order: "idle" when the list waited for the pages on screen, a page's number when it read it. */
    private val events = mutableListOf<String>()
    private val versions = PageVersions()
    private var engineDeaths = 0

    private suspend fun open(document: FakeDocument = AnnotationsDocument.fake, dies: Boolean = false): DocumentSession {
        val session = (engine.open(document.asSource()) as OpenResult.Opened).session
        return object : DocumentSession by session {
            override suspend fun annotations(page: PageIndex): List<Annotation> {
                events += "${page.value}"
                if (dies) throw EngineDiedException()
                return session.annotations(page)
            }
        }
    }

    /** The lists made, which [test] closes: while open, a list waits for changes. */
    private val lists = mutableListOf<DocumentAnnotationList>()

    private fun test(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            lists.forEach { it.close() }
        }
    }

    private fun TestScope.list(session: DocumentSession, untilIdle: suspend () -> Unit = {}) = DocumentAnnotationList(
        session,
        this,
        untilIdle = {
            events += "idle"
            untilIdle()
        },
        versions,
    ) { engineDeaths++ }.also(lists::add)

    private fun square(id: Int, top: Float, left: Float, author: String = "") = Annotation(
        AnnotationId(id),
        AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(left, top, left + 10f, top + 10f), author = author),
    )

    @Test
    fun itReadsEveryPageInOrderEachOnceThePagesOnScreenAreDrawn() = test {
        open(FakeDocument(List(PAGES) { FakePage() })).use { session ->
            val list = list(session)
            list.open()
            advanceUntilIdle()
            assertThat(events).containsExactlyElementsIn((0 until PAGES).flatMap { listOf("idle", "$it") }).inOrder()
            assertThat(list.progress).isEqualTo(Progress.Done)
            assertThat(list.rows).isEmpty()
        }
    }

    @Test
    fun itReadsFromTheReadersPageToTheEndAndThenFromTheStartKeepingTheDocumentsOrder() = test {
        val pages = List(PAGES) { page -> FakePage(annotations = listOf(square(page + 1, top = 10f, left = 10f))) }
        open(FakeDocument(pages)).use { session ->
            val list = list(session)
            list.open(page = 5)
            advanceUntilIdle()
            assertThat(events.filter { it != "idle" }).containsExactly("5", "6", "7", "0", "1", "2", "3", "4").inOrder()
            assertThat(list.rows.map { it.page }).containsExactlyElementsIn(0 until PAGES).inOrder()
        }
    }

    @Test
    fun rowsGoByPageThenFromTheTopDownAndThenFromTheLeft() = test {
        val page = listOf(square(1, top = 300f, left = 10f), square(2, top = 100f, left = 200f), square(3, top = 100f, left = 50f))
        open(FakeDocument(listOf(FakePage(annotations = listOf(square(4, 500f, 10f))), FakePage(annotations = page)))).use { session ->
            val list = list(session)
            list.open()
            advanceUntilIdle()
            assertThat(list.rows.map { it.page to it.id.value }).containsExactly(0 to 4, 1 to 3, 1 to 2, 1 to 1).inOrder()
        }
    }

    @Test
    fun aNotesRepliesAndStatusAreCountedInItsRowNotListed() = test {
        open().use { session ->
            val list = list(session)
            list.open()
            advanceUntilIdle()
            val rows = list.rows
            val ids = rows.map { it.id }
            assertThat(ids).containsNoneOf(AnnotationsDocument.REPLY.id, AnnotationsDocument.STATUS.id)
            assertThat(rows).hasSize(AnnotationsDocument.PAGE_ONE.size - 2 + AnnotationsDocument.PAGE_TWO.size)
            val note = rows.single { it.id == AnnotationsDocument.NOTE.id }
            assertThat(note.replies).isEqualTo(1)
            assertThat(note.state).isEqualTo(NoteState.Accepted)
            assertThat(note.text).isEqualTo("A note")
            assertThat(note.author).isEqualTo(AnnotationsDocument.DANA)
            assertThat(rows.single { it.id == AnnotationsDocument.SQUARE.id && it.page == 0 }.replies).isEqualTo(0)
        }
    }

    @Test
    fun filtersShowOneTypeAndOneAuthor() = test {
        open().use { session ->
            val list = list(session)
            list.open()
            advanceUntilIdle()
            val rows = list.rows
            assertThat(rows.filter(AnnotationFilter(kind = AnnotationKind.Square)::shows).map { it.page }).containsExactly(0, 1)
            val byDana = rows.filter(AnnotationFilter(author = AnnotationsDocument.DANA)::shows)
            assertThat(byDana.map { it.id }).containsExactly(
                AnnotationsDocument.HIGHLIGHT.id,
                AnnotationsDocument.SQUARE.id,
                AnnotationsDocument.NOTE.id,
            )
            assertThat(rows.filter(AnnotationFilter(AnnotationKind.Square, AnnotationsDocument.DANA)::shows)).hasSize(1)
            assertThat(rows.filter(AnnotationFilter(author = "")::shows).map { it.author }.toSet()).containsExactly("")
        }
    }

    @Test
    fun aChangeReadsAgainOnlyThePagesItChanged() = test {
        open(FakeDocument(List(PAGES) { FakePage() })).use { session ->
            val list = list(session)
            list.open()
            advanceUntilIdle()
            events.clear()

            versions.changed(listOf(3, 6), step = 1)
            Snapshot.sendApplyNotifications()
            advanceUntilIdle()
            assertThat(events).containsExactly("idle", "3", "idle", "6").inOrder()

            // A step that names no page changes every page.
            events.clear()
            versions.changed(emptyList(), step = 2)
            Snapshot.sendApplyNotifications()
            advanceUntilIdle()
            assertThat(events.filter { it != "idle" }).containsExactlyElementsIn((0 until PAGES).map { "$it" }).inOrder()
        }
    }

    @Test
    fun closingStopsTheReadingAndOpeningGoesOnFromThere() = test {
        var gate = CompletableDeferred<Unit>()
        open(FakeDocument(List(PAGES) { FakePage() })).use { session ->
            val list = list(session) { gate.await() }
            list.open()
            runCurrent()
            gate.complete(Unit)
            gate = CompletableDeferred()
            runCurrent()
            // Waiting before the second page.
            list.close()
            runCurrent()
            assertThat(events.filter { it != "idle" }).containsExactly("0")
            assertThat(list.progress).isEqualTo(Progress.Reading)

            gate.complete(Unit)
            list.open()
            advanceUntilIdle()
            assertThat(events.filter { it != "idle" }).containsExactlyElementsIn((0 until PAGES).map { "$it" }).inOrder()
            assertThat(list.progress).isEqualTo(Progress.Done)
        }
    }

    @Test
    fun itStopsAtItsLimit() = test {
        val half = DocumentAnnotationList.MAX_ROWS / 2 + 1
        val pages = List(3) { page -> FakePage(annotations = List(half) { square(page * half + it + 1, top = it.toFloat(), left = 0f) }) }
        open(FakeDocument(pages)).use { session ->
            val list = list(session)
            list.open()
            advanceUntilIdle()
            assertThat(list.rows).hasSize(DocumentAnnotationList.MAX_ROWS)
            assertThat(list.progress).isEqualTo(Progress.TooMany)
            assertThat(events.filter { it != "idle" }).containsExactly("0", "1").inOrder()
        }
    }

    @Test
    fun anEngineThatDiesIsReported() = test {
        open(dies = true).use { session ->
            val list = list(session)
            list.open()
            advanceUntilIdle()
            assertThat(engineDeaths).isEqualTo(1)
        }
    }

    @Test
    fun anAnnotationGoneToIsMarkedForAMoment() = test {
        open().use { session ->
            val list = list(session)
            list.open()
            advanceUntilIdle()
            val square = list.rows.first { it.page == 1 }
            list.mark(square)
            assertThat(list.marks.on(1).single().areas.single().bounds).isEqualTo(square.bounds)
            assertThat(list.marks.on(0)).isEmpty()
            advanceTimeBy(DocumentAnnotationList.MARK_MS + 1)
            assertThat(list.marks.on(1)).isEmpty()
            list.close()
        }
    }

    @Test
    fun everyKindHasANameOfItsOwn() {
        val names = AnnotationKind.entries.map(::kindName)
        assertThat(names.toSet()).hasSize(AnnotationKind.entries.size)
    }

    private companion object {
        const val PAGES = 8
    }
}
