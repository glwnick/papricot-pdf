// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.testing.engine.ContentsDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DocumentOutlineTest {
    private val engine = FakeDocumentEngine()
    private var reads = 0
    private var engineDeaths = 0

    /** An outline whose session first does what [beforeRead] does, with the number of the reading. */
    private suspend fun TestScope.outline(beforeRead: (Int) -> Unit = {}): Pair<DocumentOutline, DocumentSession> {
        val session = (engine.open(ContentsDocument.fake.asSource()) as OpenResult.Opened).session
        val counting = object : DocumentSession by session {
            override suspend fun outline(): List<OutlineItem> {
                beforeRead(++reads)
                return session.outline()
            }
        }
        return DocumentOutline(counting, StandardTestDispatcher(testScheduler)) { engineDeaths++ } to session
    }

    @Test
    fun itIsReadOnceAndOnlyWhenAskedFor() = runTest {
        val (outline, session) = outline()
        advanceUntilIdle()
        assertThat(reads).isEqualTo(0)
        assertThat(outline.state).isNull()

        repeat(2) { launch(start = CoroutineStart.UNDISPATCHED) { outline.read() } }
        assertThat(outline.state).isEqualTo(OutlineState.Reading)
        advanceUntilIdle()
        outline.read()
        val read = outline.state as OutlineState.Read
        assertThat(read.outline.entries.map { it.title }).containsAtLeast("1 Introduction", "2.1.1 A figure", "Website").inOrder()
        assertThat(reads).isEqualTo(1)
        session.close()
    }

    @Test
    fun oneThatCannotBeReadIsTriedAgainWhenAskedForAgain() = runTest {
        val (outline, session) = outline { if (it == 1) throw DocumentDamagedException(page = null) }
        outline.read()
        assertThat(outline.state).isEqualTo(OutlineState.Unreadable)
        outline.read()
        assertThat(outline.state).isInstanceOf(OutlineState.Read::class.java)
        assertThat(engineDeaths).isEqualTo(0)
        session.close()
    }

    @Test
    fun theViewerLearnsThatTheEngineDidNotSurviveIt() = runTest {
        val (outline, session) = outline { throw EngineDiedException() }
        outline.read()
        assertThat(engineDeaths).isEqualTo(1)
        session.close()
    }

    @Test
    fun theReadingEndsWithThePanelAndStartsAgainWithTheNextOne() = runTest {
        val (_, session) = outline()
        var waiting = 0
        val slow = object : DocumentSession by session {
            override suspend fun outline(): List<OutlineItem> {
                if (reads++ > 0) return session.outline()
                waiting++
                try {
                    awaitCancellation()
                } finally {
                    waiting--
                }
            }
        }
        val outline = DocumentOutline(slow, StandardTestDispatcher(testScheduler)) { engineDeaths++ }
        val panel = launch { outline.read() }
        runCurrent()
        assertThat(waiting).isEqualTo(1)
        // The next panel may come before this one is quite gone.
        panel.cancel()
        launch { outline.read() }
        advanceUntilIdle()
        assertThat(waiting).isEqualTo(0)
        assertThat(outline.state).isInstanceOf(OutlineState.Read::class.java)
        assertThat(reads).isEqualTo(2)
        session.close()
    }

    @Test
    fun aDocumentClosedMeanwhileIsNoFailure() = runTest {
        val (outline, session) = outline()
        launch { outline.read() }
        session.close()
        advanceUntilIdle()
        assertThat(outline.state).isEqualTo(OutlineState.Unreadable)
        assertThat(engineDeaths).isEqualTo(0)
    }
}
