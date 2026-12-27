// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEdit.RedactionArea
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FakeTextRun
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.feature.viewer.RedactionFinder.Progress
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Finding what to mark for redaction (docs/adr/0080-redaction.md). */
@OptIn(ExperimentalCoroutinesApi::class)
class RedactionFinderTest {
    private val engine = FakeDocumentEngine()
    private var engineDeaths = 0

    private fun line(text: String, top: Float) = FakeTextRun(text, Rect(LEFT, top, LEFT + text.length * LETTER, top + LETTER))

    private fun page(vararg lines: String) = FakePage(text = lines.mapIndexed { index, text -> line(text, TOP + index * STEP) })

    private fun test(vararg pages: FakePage, body: suspend TestScope.(DocumentSession, RedactionFinder) -> Unit) = runTest {
        engine.openOrFail(FakeDocument(pages.toList()).asSource()).use { session ->
            body(session, finder(session))
        }
        engine.assertNoLeaks()
    }

    private fun TestScope.finder(session: DocumentSession) =
        RedactionFinder(session, this, StandardTestDispatcher(testScheduler), untilIdle = {}) { engineDeaths++ }

    private fun words(text: String) = Wanted.Words(SearchQuery(text))

    private fun RedactionFinder.texts() = found.map { it.excerpt.run { text.substring(start, end) } }

    @Test
    fun wordsAndPatternsAreFoundOnEveryPageAndAllChosen() = test(
        page("Call Dana Reed", "on 555-0173"),
        page("dana@example.com"),
    ) { _, finder ->
        finder.find(words("dana"))
        assertThat(finder.progress).isEqualTo(Progress.Searching)
        advanceUntilIdle()
        assertThat(finder.progress).isEqualTo(Progress.Done)
        assertThat(finder.found.map { it.page }).containsExactly(0, 1).inOrder()
        assertThat(finder.chosenCount).isEqualTo(2)
        assertThat(finder.found.map { it.key }.toSet()).hasSize(2)

        finder.find(Wanted.Shape(RedactionPattern.Phone))
        advanceUntilIdle()
        assertThat(finder.texts()).containsExactly("555-0173")
        assertThat(finder.found.single().areas.single().bounds.top).isWithin(1f).of(TOP + STEP)

        finder.find(null)
        assertThat(finder.found).isEmpty()
        assertThat(finder.progress).isEqualTo(Progress.Idle)
    }

    @Test
    fun whatTheReaderLeavesOutIsNotChosen() = test(page("a bee", "a bee", "a bee")) { _, finder ->
        finder.find(words("bee"))
        advanceUntilIdle()
        val second = finder.found[1]
        finder.choose(second, false)
        assertThat(finder.isChosen(second)).isFalse()
        assertThat(finder.chosen).containsExactly(finder.found[0], finder.found[2]).inOrder()
        finder.chooseAll(false)
        assertThat(finder.chosenCount).isEqualTo(0)
        finder.chooseAll(true)
        assertThat(finder.chosenCount).isEqualTo(3)
    }

    @Test
    fun whatIsMarkedAlreadyIsOnlyCounted() = test(page("a bee", "a bee")) { session, finder ->
        finder.find(words("bee"))
        advanceUntilIdle()
        val first = finder.found.first()
        val _ = session.edit(DocumentEdit.MarkForRedaction(listOf(RedactionArea(PageIndex(0), first.areas))))
        finder.forget()
        finder.find(words("bee"))
        advanceUntilIdle()
        assertThat(finder.alreadyMarked).isEqualTo(1)
        assertThat(finder.found.single().areas.single().bounds.top).isWithin(1f).of(TOP + STEP)
    }

    @Test
    fun aDamagedPageIsToldOfAndTheOthersAreSearched() = test(page("a bee"), FakePage(damaged = true), page("bees")) { _, finder ->
        finder.find(words("bee"))
        advanceUntilIdle()
        assertThat(finder.progress).isEqualTo(Progress.Done)
        assertThat(finder.unreadable).isEqualTo(1)
        assertThat(finder.found.map { it.page }).containsExactly(0, 2).inOrder()
    }

    @Test
    fun itStopsWhereNobodyWouldLookAnyFurther() = test(
        FakePage(text = List(3) { line("e".repeat(RedactionFinder.MAX_FOUND / 2), TOP + it * STEP) }),
        page("e"),
    ) { _, finder ->
        finder.find(words("e"))
        advanceUntilIdle()
        assertThat(finder.progress).isEqualTo(Progress.TooMany)
        assertThat(finder.found).hasSize(RedactionFinder.MAX_FOUND)
    }

    @Test
    fun theEnginesEndIsTold() = runTest {
        engine.openOrFail(FakeDocument(listOf(page("a bee"))).asSource()).use { session ->
            val dying = object : DocumentSession by session {
                override suspend fun search(page: PageIndex, query: SearchQuery) = throw EngineDiedException()
            }
            finder(dying).find(words("bee"))
            advanceUntilIdle()
        }
        assertThat(engineDeaths).isEqualTo(1)
    }

    @Test
    fun manyAreasTakeAsManyEditsAsTheyNeed() {
        val quad = Quad.of(Rect(0f, 0f, 1f, 1f))
        val most = DocumentEdit.MAX_MARKED_PARTS
        val areas = listOf(
            RedactionArea(PageIndex(0), List(most - 1) { quad }),
            RedactionArea(PageIndex(1)),
            RedactionArea(PageIndex(2), List(2) { quad }),
        )
        assertThat(PageRedaction.inEdits(areas)).containsExactly(areas.take(2), areas.drop(2)).inOrder()
        assertThat(PageRedaction.inEdits(emptyList())).isEmpty()
    }

    private companion object {
        const val LEFT = 50f
        const val TOP = 100f
        const val LETTER = 10f
        const val STEP = 20f
    }
}
