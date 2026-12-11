// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.saveable.SaverScope
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FakeTextRun
import eu.gn33.papricot.feature.viewer.SelectedTextReader
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

class TextSelectionTest {
    private val engine = FakeDocumentEngine()
    private var reads = 0

    /** Pages with a line each, its letters 10 points wide; none where the text is null. */
    private suspend fun TestScope.texts(vararg lines: String?): PageTextSource {
        val pages = lines.map { line ->
            FakePage(text = listOfNotNull(line?.let { FakeTextRun(it, Rect(100f, 100f, 100f + 10 * it.length, 112f)) }))
        }
        engine.beforeTextLayout = { reads++ }
        val session = (engine.open(FakeDocument(pages).asSource()) as OpenResult.Opened).session
        return SessionTexts(session, backgroundScope, StandardTestDispatcher(testScheduler))
    }

    private fun selected(startPage: Int, start: Int, endPage: Int, end: Int) =
        SelectedText(TextPlace(startPage, start), TextPlace(endPage, end))

    @Test
    fun aSelectionIsOnEachPageFromItsStartToItsEnd() {
        val selected = selected(1, 4, 3, 2)
        assertThat(
            (0..4).map { selected.on(it, length = 10) }
        ).containsExactly(IntRange.EMPTY, 4 until 10, 0 until 10, 0 until 2, IntRange.EMPTY)
            .inOrder()
        assertThat(SelectedText.all(5).on(4, length = 10)).isEqualTo(0 until 10)
        assertThat(SelectedText.between(TextPlace(3, 2), TextPlace(1, 4))).isEqualTo(selected)
        assertThat(SelectedText.between(TextPlace(3, 2), TextPlace(3, 2))).isNull()
        assertThat(selected(1, 4, 1, 6) + selected(0, 2, 0, 3)).isEqualTo(selected(0, 2, 1, 6))
    }

    @Test
    fun keysMoveTheLastEndUntilItPassesTheFirst() = runTest {
        val selection = TextSelection(texts("one two", null, "three four"))
        suspend fun move(step: TextStep, forward: Boolean) = selection.moveEnd(step, forward, pageCount = 3)
        selection.select(selected(0, 4, 0, 7))
        move(TextStep.Letter, forward = false)
        assertThat(selection.selected).isEqualTo(selected(0, 4, 0, 6))
        move(TextStep.Word, forward = true)
        assertThat(selection.selected).isEqualTo(selected(0, 4, 0, 7))
        // On over the page without text to the end of the next word.
        val (page, edge) = checkNotNull(move(TextStep.Word, forward = true))
        assertThat(selection.selected).isEqualTo(selected(0, 4, 2, 5))
        assertThat(page).isEqualTo(2)
        assertThat(edge.top).isEqualTo(Point(150f, 100f))
        move(TextStep.Word, forward = false)
        assertThat(selection.selected).isEqualTo(selected(0, 4, 2, 0))
        // Back to the first end, and past it to the start of the word before it.
        move(TextStep.Word, forward = false)
        assertThat(selection.selected).isEqualTo(selected(0, 0, 0, 4))
        // Past the first end, the keys move that one: the selection is never empty.
        move(TextStep.Letter, forward = true)
        assertThat(selection.selected).isEqualTo(selected(0, 1, 0, 4))
        assertThat(move(TextStep.Word, forward = false)).isNotNull()
        assertThat(selection.selected).isEqualTo(selected(0, 0, 0, 4))
        assertThat(move(TextStep.Letter, forward = false)).isNull()
    }

    @Test
    fun aLineDownFromTheLastLineOfAPageIsTheFirstLineOfTheNext() = runTest {
        val selection = TextSelection(texts("one", "two", null, "six"))
        suspend fun move(forward: Boolean) = selection.moveEnd(TextStep.Line, forward, pageCount = 4)
        selection.select(selected(0, 0, 0, 2))
        move(forward = true)
        assertThat(selection.selected).isEqualTo(selected(0, 0, 1, 2))
        // Over the page without text, to the same place along the line.
        move(forward = true)
        assertThat(selection.selected).isEqualTo(selected(0, 0, 3, 2))
        move(forward = false)
        assertThat(selection.selected).isEqualTo(selected(0, 0, 1, 2))
        assertThat(move(forward = false)).isNotNull()
        assertThat(selection.selected).isEqualTo(selected(0, 0, 0, 2))
    }

    @Test
    fun selectingAllOfADocumentReadsThePagesOnScreenAlone() = runTest {
        val selection = TextSelection(texts(*Array(1_000) { "page $it" }))
        selection.select(SelectedText.all(1_000))
        selection.show(listOf(500, 501))
        assertThat(reads).isEqualTo(2)
        assertThat(selection.areasOn(500).single().bounds).isEqualTo(Rect(100f, 100f, 180f, 112f))
        assertThat(selection.areasOn(499)).isEmpty()
        assertThat(selection.edge(SelectionEnd.Start)).isNull()
        selection.select(null)
        assertThat(selection.areasOn(500)).isEmpty()
    }

    @Test
    fun aPointOnAPageWithoutTextIsItsStart() = runTest {
        val selection = TextSelection(texts("words", null))
        assertThat(selection.placeAt(0, Point(131f, 105f))).isEqualTo(TextPlace(0, 3))
        assertThat(selection.placeAt(1, Point(131f, 105f))).isEqualTo(TextPlace(1, 0))
        assertThat(selection.wordAt(1, Point(131f, 105f), reach = Float.MAX_VALUE)).isNull()
    }

    @Test
    fun theSelectionOutlivesTheScreen() = runTest {
        val source = texts("some words")
        val saver = TextSelection.saver(source, pageCount = 1)
        val scope = SaverScope { true }
        for (text in listOf(null, selected(0, 5, 0, 10))) {
            val saved = with(saver) { scope.save(TextSelection(source, text)) }
            assertThat(saver.restore(checkNotNull(saved))?.selected).isEqualTo(text)
        }
    }

    @Test
    fun aSelectionBeyondTheEndOfAShorterDocumentIsGone() = runTest {
        val source = texts("words", "words")
        val saved = with(TextSelection.saver(source, pageCount = 4)) {
            SaverScope { true }.save(TextSelection(source, selected(1, 0, 3, 2)))
        }
        val restored = TextSelection.saver(source, pageCount = 2).restore(checkNotNull(saved))
        assertThat(checkNotNull(restored).selected).isNull()
    }

    @Test
    fun otherAppsGetTheTextALineForEachLine() = runTest {
        val reader = SelectedTextReader(texts("some words  ", null, "hyphen­", "more"))
        assertThat(reader.read(selected(0, 5, 3, 2), maxLength = 100)).isEqualTo("words\nhyphen\nmo")
        assertThat(reader.read(selected(0, 0, 3, 4), maxLength = 10)).isNull()
        assertThat(reader.read(selected(1, 0, 2, 0), maxLength = 10)).isEmpty()
    }

    @Test
    fun aPageThatCannotBeReadIsLeftOut() = runTest {
        val page = FakePage(text = listOf(FakeTextRun("words", Rect(0f, 0f, 50f, 12f))))
        val document = FakeDocument(listOf(page, page.copy(damaged = true), page))
        val session = (engine.open(document.asSource()) as OpenResult.Opened).session
        val texts = SessionTexts(session, backgroundScope, StandardTestDispatcher(testScheduler))
        assertThat(SelectedTextReader(texts).read(SelectedText.all(3), maxLength = 100)).isEqualTo("words\nwords")
        session.close()
    }
}
