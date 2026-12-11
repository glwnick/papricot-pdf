// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.ContentsDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionLinksTest {
    private val engine = FakeDocumentEngine()

    private suspend fun session() = (engine.open(ContentsDocument.fake.asSource()) as OpenResult.Opened).session

    @Test
    fun aReadingThatWasCancelledIsNotAPageWithoutLinks() = runTest {
        val session = session()
        val links = SessionLinks(
            object : DocumentSession by session {
                override suspend fun links(page: PageIndex): List<Link> = awaitCancellation()
            },
        )
        var read: List<Link>? = null
        val reading = launch { read = links.linksOf(0) }
        runCurrent()
        reading.cancel()
        runCurrent()
        assertThat(read).isNull()
        session.close()
    }

    @Test
    fun aDocumentClosedMeanwhileHasNone() = runTest {
        val session = session()
        session.close()
        assertThat(SessionLinks(session).linksOf(0)).isEmpty()
    }
}
