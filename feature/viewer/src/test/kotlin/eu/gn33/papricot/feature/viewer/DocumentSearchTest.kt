// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FakeTextRun
import eu.gn33.papricot.feature.viewer.SearchResults.Progress
import eu.gn33.papricot.feature.viewer.canvas.PageIds
import eu.gn33.papricot.feature.viewer.canvas.PagePoint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DocumentSearchTest {
    private val engine = FakeDocumentEngine()
    private val searched = mutableListOf<Int>()
    private var engineDeaths = 0

    /** Every page has the word "page"; pages 2, 5 and 7 have "leaf", page 5 twice. */
    private val document = FakeDocument(
        List(PAGES) { page ->
            val leaves = when (page) {
                2, 7 -> listOf(line("a leaf", 100f))
                5 -> listOf(line("a leaf", 100f), line("another leaf", 300f))
                else -> emptyList()
            }
            FakePage(text = listOf(line("page $page", 20f)) + leaves)
        },
    )

    private fun line(text: String, top: Float) = FakeTextRun(text, Rect(20f, top, 200f, top + 12f))

    private suspend fun open(document: FakeDocument = this.document): DocumentSession {
        engine.beforeSearch = { searched += it.value }
        return (engine.open(document.asSource()) as OpenResult.Opened).session
    }

    private fun TestScope.search(session: DocumentSession, untilIdle: suspend () -> Unit = {}) =
        DocumentSearch(session, this, untilIdle) { engineDeaths++ }

    /** The same as 1 page and match for each match, in order. */
    private fun SearchResults.places() = List(count) { get(it).page to get(it).index }

    private fun SearchResults.place() = current?.let { it.page to it.index }

    private val start = PagePoint(0, 0f)

    @Test
    fun itGoesFromTheReadersPageToTheEndAndThenFromTheStart() = runTest {
        open().use { session ->
            val search = search(session)
            search.search(SearchQuery("leaf"), PagePoint(6, 0f))
            runCurrent()
            advanceUntilIdle()
            assertThat(searched).containsExactly(6, 7, 8, 9, 0, 1, 2, 3, 4, 5).inOrder()
            val results = checkNotNull(search.results)
            assertThat(results.progress).isEqualTo(Progress.Done)
            assertThat(results.places()).containsExactly(2 to 0, 5 to 0, 5 to 1, 7 to 0).inOrder()
            assertThat(results.place()).isEqualTo(7 to 0)
            assertThat(results.currentIndex).isEqualTo(3)
            assertThat(search.toShow?.found).isEqualTo(results.current)
            assertThat(results.on(5)).hasSize(2)
            assertThat(results.on(6)).isEmpty()
        }
    }

    @Test
    fun theFirstMatchIsTheFirstOneBelowTheReadersPlace() = runTest {
        open().use { session ->
            val search = search(session)
            search.search(SearchQuery("leaf"), PagePoint(5, 200f))
            advanceUntilIdle()
            assertThat(search.results?.place()).isEqualTo(5 to 1)
            assertThat(search.results?.currentIndex).isEqualTo(2)

            // Only once there is none below and on other pages is it one above.
            search.search(SearchQuery("5"), PagePoint(5, 200f))
            advanceUntilIdle()
            assertThat(search.results?.place()).isEqualTo(5 to 0)
            assertThat(search.toShow).isEqualTo(search.results?.current?.let { MatchToShow(it, isFirst = true) })
        }
    }

    @Test
    fun theFirstMatchesAreThereWhileItGoesOn() = runTest {
        open().use { session ->
            val rest = CompletableDeferred<Unit>()
            engine.beforeSearch = { if (it.value == 3) rest.await() }
            val search = search(session)
            search.search(SearchQuery("leaf"), start)
            advanceTimeBy(DocumentSearch.TYPING_MS + 1)
            val results = checkNotNull(search.results)
            assertThat(results.progress).isEqualTo(Progress.Searching)
            assertThat(results.places()).containsExactly(2 to 0)
            assertThat(results.next).isNull()
            assertThat(results.previous).isNull()
            // Nothing can come before it.
            assertThat(results.currentIndex).isEqualTo(0)
            rest.complete(Unit)
            advanceUntilIdle()
            assertThat(search.results).isSameInstanceAs(results)
            assertThat(results.count).isEqualTo(4)
        }
    }

    @Test
    fun goingOnStopsWhereMatchesMayBeMissingAndGoesAroundOnceNoneAre() = runTest {
        open().use { session ->
            val rest = CompletableDeferred<Unit>()
            engine.beforeSearch = { if (it.value == 3) rest.await() }
            val search = search(session)
            search.search(SearchQuery("leaf"), PagePoint(7, 0f))
            advanceTimeBy(DocumentSearch.TYPING_MS + 1)
            val results = checkNotNull(search.results)
            // Found by now: 7 and, from the start, 2. The ones between are not.
            assertThat(results.place()).isEqualTo(7 to 0)
            assertThat(results.currentIndex).isNull()
            assertThat(results.previous).isNull()
            search.goTo(results.next)
            assertThat(results.place()).isEqualTo(2 to 0)
            assertThat(results.currentIndex).isEqualTo(0)
            assertThat(results.next).isNull()
            assertThat(results.previous?.page).isEqualTo(7)

            rest.complete(Unit)
            advanceUntilIdle()
            val forward = List(5) {
                search.goTo(results.next)
                assertThat(search.toShow).isEqualTo(results.current?.let { MatchToShow(it, isFirst = false) })
                results.place()
            }
            assertThat(forward).containsExactly(5 to 0, 5 to 1, 7 to 0, 2 to 0, 5 to 0).inOrder()
            val back = List(3) {
                search.goTo(results.previous)
                results.place()
            }
            assertThat(back).containsExactly(2 to 0, 7 to 0, 5 to 1).inOrder()
        }
    }

    @Test
    fun aNewQueryCancelsTheSearchAtOnceAndReplacesWhatItFoundWhenItHasSomething() = runTest {
        open().use { session ->
            var waiting = 0
            engine.beforeSearch = {
                searched += it.value
                if (it.value == 3) {
                    waiting++
                    try {
                        awaitCancellation()
                    } finally {
                        waiting--
                    }
                }
            }
            val search = search(session)
            search.search(SearchQuery("leaf"), start)
            advanceTimeBy(DocumentSearch.TYPING_MS + 1)
            val first = search.results
            assertThat(waiting).isEqualTo(1)

            searched.clear()
            search.search(SearchQuery("page"), start)
            runCurrent()
            assertThat(waiting).isEqualTo(0)
            assertThat(searched).isEmpty()
            assertThat(search.results).isSameInstanceAs(first)

            advanceTimeBy(DocumentSearch.TYPING_MS + 1)
            assertThat(search.results?.places()).containsExactly(0 to 0, 1 to 0, 2 to 0)
            // The same query goes on undisturbed, as when the screen is made again.
            search.search(SearchQuery("page"), PagePoint(8, 0f))
            runCurrent()
            assertThat(waiting).isEqualTo(1)

            search.stop()
            runCurrent()
            assertThat(waiting).isEqualTo(0)
            assertThat(search.results).isNull()
            assertThat(search.start).isNull()
        }
    }

    @Test
    fun aSearchThatTakesLongSaysSoBeforeItHasFoundAnything() = runTest {
        open().use { session ->
            engine.beforeSearch = { awaitCancellation() }
            val search = search(session)
            search.search(SearchQuery("leaf"), start)
            advanceTimeBy(DocumentSearch.TYPING_MS + 1)
            assertThat(search.results).isNull()
            advanceTimeBy(DocumentSearch.PROGRESS_MS)
            assertThat(search.results?.progress).isEqualTo(Progress.Searching)
            assertThat(search.results?.count).isEqualTo(0)
            search.stop()
        }
    }

    @Test
    fun anotherWayOfMatchingTheSameTextStartsAtOnce() = runTest {
        open().use { session ->
            val search = search(session)
            search.search(SearchQuery("Leaf"), start)
            advanceUntilIdle()
            assertThat(search.results?.count).isEqualTo(4)
            search.search(SearchQuery("Leaf", matchCase = true), start)
            runCurrent()
            assertThat(search.results?.count).isEqualTo(0)
            assertThat(search.results?.progress).isEqualTo(Progress.Done)
            assertThat(search.results?.next).isNull()
        }
    }

    @Test
    fun itWaitsForThePagesOnScreenBeforeEachPage() = runTest {
        open().use { session ->
            var drawn = CompletableDeferred<Unit>()
            val search = search(session) { drawn.await() }
            search.search(SearchQuery("leaf"), start)
            advanceTimeBy(DocumentSearch.TYPING_MS + 1)
            assertThat(searched).isEmpty()
            engine.beforeSearch = {
                searched += it.value
                if (it.value == 4) drawn = CompletableDeferred()
            }
            drawn.complete(Unit)
            runCurrent()
            assertThat(searched).containsExactly(0, 1, 2, 3, 4)
            drawn.complete(Unit)
            advanceUntilIdle()
            assertThat(search.results?.count).isEqualTo(4)
        }
    }

    @Test
    fun damagedPagesAreLeftOut() = runTest {
        val damaged = FakeDocument(document.pages.mapIndexed { index, page -> if (index == 5) page.copy(damaged = true) else page })
        open(damaged).use { session ->
            val search = search(session)
            search.search(SearchQuery("leaf"), start)
            advanceUntilIdle()
            assertThat(search.results?.places()).containsExactly(2 to 0, 7 to 0).inOrder()
            assertThat(search.results?.progress).isEqualTo(Progress.Done)
        }
    }

    @Test
    fun itStopsWhenThereAreMoreThanAnyoneGoesThrough() = runTest {
        val many = FakeDocument(List(4) { FakePage(text = List(60) { line("a".repeat(100), it * 10f) }) })
        open(many).use { session ->
            val search = search(session)
            search.search(SearchQuery("a"), PagePoint(1, 0f))
            advanceUntilIdle()
            val results = checkNotNull(search.results)
            assertThat(searched).containsExactly(1, 2).inOrder()
            assertThat(results.progress).isEqualTo(Progress.TooMany)
            assertThat(results.count).isEqualTo(DocumentSearch.MAX_HITS)
            assertThat(results.currentIndex).isEqualTo(0)
            assertThat(results.previous?.page).isEqualTo(2)
        }
    }

    @Test
    fun theViewerLearnsThatTheEngineDidNotSurviveItAndAClosedDocumentIsNoFailure() = runTest {
        val session = open()
        engine.beforeSearch = { if (it.value == 1) engine.simulateEngineDeath() }
        search(session).search(SearchQuery("page"), start)
        advanceUntilIdle()
        assertThat(engineDeaths).isEqualTo(1)

        val closed = open()
        val search = search(closed)
        search.search(SearchQuery("page"), start)
        closed.close()
        advanceUntilIdle()
        assertThat(search.results).isNull()
        assertThat(engineDeaths).isEqualTo(1)
        session.close()
    }

    @Test
    fun oncePagesMoveItLooksAgainAndLeavesTheReaderWhereTheyAre() = runTest {
        open().use { session ->
            val search = search(session)
            search.search(SearchQuery("leaf"), PagePoint(5, 200f))
            advanceUntilIdle()
            search.toShow = null
            assertThat(search.results?.place()).isEqualTo(5 to 1)

            val opened = PageIds.opened(PAGES)
            val change = checkNotNull(session.edit(DocumentEdit.MovePages(listOf(PageIndex(5)), before = 0)).pages)
            search.pagesMoved(MovedPages(opened, opened.moved(change.order)))
            advanceUntilIdle()
            val results = checkNotNull(search.results)
            assertThat(results.places()).containsExactly(0 to 0, 0 to 1, 3 to 0, 7 to 0).inOrder()
            assertThat(results.place()?.first).isEqualTo(0)
            assertThat(search.toShow).isNull()
        }
    }

    private companion object {
        const val PAGES = 10
    }
}
