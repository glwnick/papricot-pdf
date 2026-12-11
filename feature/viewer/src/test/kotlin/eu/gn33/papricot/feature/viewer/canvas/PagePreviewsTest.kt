// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PagePreviewsTest {
    private val engine = FakeDocumentEngine()
    private val images = RecordingImageFactory()

    private fun test(damaged: Set<Int> = emptySet(), block: suspend TestScope.(PagePreviews<String>) -> Unit) = runTest {
        // A4 pages: a preview 96 by 136 pixels fits a page 96 by 136 at most.
        val document = FakeDocument(List(50) { FakePage(size = PageSize(595f, 842f), damaged = it in damaged) })
        val session = engine.openOrFail(document.asSource())
        val previews = PagePreviews(
            session,
            images = images,
            scope = this,
            imageDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            block(previews)
        } finally {
            previews.close()
            session.close()
            advanceUntilIdle()
            engine.assertNoLeaks()
        }
    }

    @Test
    fun rendersTheWholePageToFitThePreview() = test { previews ->
        previews.request(7, 96, 136)
        advanceUntilIdle()
        // Zoom 96 / 595 makes the page 96 by 136 pixels (842 * 96 / 595 = 135.9, rounded up).
        assertThat(previews[7, 96, 136]).isEqualTo("96x136")
        assertThat(previews[7, 48, 68]).isNull()
    }

    @Test
    fun whileOnePageRendersOnlyTheNewestRequestWaits() = test { previews ->
        val release = CompletableDeferred<Unit>()
        engine.beforeRender = { release.await() }
        previews.request(1, 96, 136)
        advanceUntilIdle()
        // A drag across many pages while page 1 renders.
        for (page in 2..30) previews.request(page, 96, 136)
        release.complete(Unit)
        advanceUntilIdle()
        assertThat(engine.renderRequests.map { it.page.value }).containsExactly(1, 30).inOrder()
        assertThat(previews[1, 96, 136]).isNotNull()
        assertThat(previews[30, 96, 136]).isNotNull()
    }

    @Test
    fun aRenderedPreviewIsNotRenderedAgain() = test { previews ->
        previews.request(3, 96, 136)
        advanceUntilIdle()
        previews.request(3, 96, 136)
        advanceUntilIdle()
        assertThat(engine.renderRequests).hasSize(1)
    }

    @Test
    fun onlyTheLatestPreviewsAreKept() = test { previews ->
        for (page in 0 until 20) {
            previews.request(page, 96, 136)
            advanceUntilIdle()
        }
        assertThat(previews[19, 96, 136]).isNotNull()
        assertThat(previews[0, 96, 136]).isNull()
    }

    @Test
    fun everyPreviewIsFreedOnceItIsNotKept() = test { previews ->
        for (page in 0 until 20) {
            previews.request(page, 96, 136)
            advanceUntilIdle()
        }
        assertThat(images.freed).hasSize(12)
        previews.clear()
        assertThat(images.freed).hasSize(20)

        // Stopped while its image is being made.
        images.whileMaking = previews::stop
        previews.request(30, 96, 136)
        advanceUntilIdle()
        assertThat(previews[30, 96, 136]).isNull()
        assertThat(images.freed).hasSize(21)

        images.whileMaking = {}
        previews.request(31, 96, 136)
        advanceUntilIdle()
        previews.close()
        assertThat(images.freed).hasSize(22)
    }

    @Test
    fun aDamagedPageHasNoPreview() = test(damaged = setOf(4)) { previews ->
        previews.request(4, 96, 136)
        advanceUntilIdle()
        assertThat(previews.isDamaged(4)).isTrue()
        assertThat(previews[4, 96, 136]).isNull()
        // Not tried again.
        previews.request(4, 96, 136)
        advanceUntilIdle()
        assertThat(engine.renderRequests).isEmpty()
    }

    @Test
    fun stoppingCancelsTheRenderAndTheWaitingRequest() = test { previews ->
        val never = CompletableDeferred<Unit>()
        engine.beforeRender = { never.await() }
        previews.request(1, 96, 136)
        advanceUntilIdle()
        previews.request(2, 96, 136)
        previews.stop()
        engine.beforeRender = {}
        advanceUntilIdle()
        assertThat(engine.renderRequests.map { it.page.value }).containsExactly(1)
        assertThat(previews[1, 96, 136]).isNull()
        // Asking again afterwards works.
        previews.request(2, 96, 136)
        advanceUntilIdle()
        assertThat(previews[2, 96, 136]).isNotNull()
    }
}
