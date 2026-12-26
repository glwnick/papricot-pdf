// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** What is read while pages move is never taken for another page's (docs/adr/0065-following-pages.md). */
@OptIn(ExperimentalCoroutinesApi::class)
class SettledSessionTest {
    private val engine = FakeDocumentEngine()

    private fun test(block: suspend TestScope.(DocumentSession, PageMoves) -> Unit) = runTest {
        val session = (engine.open(FakeDocument(List(3) { FakePage() }).asSource()) as OpenResult.Opened).session
        session.use { block(it, PageMoves(3) { }) }
        engine.assertNoLeaks()
    }

    private val deleteLast = DocumentEdit.DeletePages(listOf(PageIndex(2)))

    @Test
    fun aPageThatGoesBeforeTheReaderIsToldIsNotReadByItsOldNumber() = test { session, moves ->
        val settled = SettledSession(session) { moves }
        val told = CompletableDeferred<Unit>()
        val editing = launch {
            moves.during {
                // The engine has the change; what shows the document is told of it a moment later.
                val change = session.edit(deleteLast).pages
                told.await()
                moves.moved(checkNotNull(change))
            }
        }
        runCurrent()
        val reading = async { runCatching { settled.pageSizes(PageIndex(0), 3) } }
        runCurrent()
        assertThat(reading.isCompleted).isFalse()
        told.complete(Unit)
        editing.join()
        assertThat(reading.await().exceptionOrNull()).isInstanceOf(DocumentDamagedException::class.java)
        assertThat(settled.pageSizes(PageIndex(0), 2)).hasSize(2)
    }

    @Test
    fun pixelsRenderedWhilePagesMovedAreLetGo() = test { session, moves ->
        val settled = SettledSession(session) { moves }
        val rendering = CompletableDeferred<Unit>()
        engine.beforeRender = { rendering.await() }
        val rendered = async { runCatching { settled.render(RenderRequest.wholePage(PageIndex(0), FakePage.A4, 1f)) } }
        runCurrent()
        moves.during { moves.moved(checkNotNull(session.edit(deleteLast).pages)) }
        rendering.complete(Unit)
        assertThat(rendered.await().exceptionOrNull()).isInstanceOf(DocumentDamagedException::class.java)
        assertThat(engine.openRenderedPixelsCount).isEqualTo(0)
    }

    @Test
    fun whileNothingMovesPagesAreReadAsTheyAre() = test { session, moves ->
        val settled = SettledSession(session) { moves }
        assertThat(settled.text(PageIndex(1))).isEqualTo(session.text(PageIndex(1)))
        assertThat(SettledSession(session) { null }.pageSize(PageIndex(2))).isEqualTo(FakePage.A4)
    }
}
