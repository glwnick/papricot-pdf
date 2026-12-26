// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.unit.IntSize
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PageRendererTest {
    private val engine = FakeDocumentEngine()
    private val images = RecordingImageFactory()
    private val pageSize = PageSize(100f, 140f)

    // Pages 100 by 140 pixels at zoom 1, on a screen two and a half pages tall.
    private val viewport = Viewport(width = 100, height = 350)

    /** A view that shows other pages than the one at the top. */
    private val movedOn = 1_000.0

    private class Fixture(
        val session: DocumentSession,
        val renderer: PageRenderer<String>,
        val layout: DocumentLayout,
        val engineDied: () -> Boolean,
    )

    private fun test(
        pages: Int = 20,
        damaged: Set<Int> = emptySet(),
        budgetBytes: Long = Long.MAX_VALUE,
        knownSizes: Int = pages,
        block: suspend TestScope.(Fixture) -> Unit,
    ) = runTest {
        val document = FakeDocument(List(pages) { FakePage(size = pageSize, damaged = it in damaged) })
        val session = engine.openOrFail(document.asSource())
        var died = false
        val renderer = PageRenderer(
            session,
            images = images,
            scope = this,
            budgetBytes = budgetBytes,
            imageDispatcher = StandardTestDispatcher(testScheduler),
            onEngineDied = { died = true },
        )
        renderer.learnSizes(0, List(knownSizes) { pageSize })
        val layout = DocumentLayout(List(pages) { pageSize }, pageWidth = 100, margin = 0, gap = 0)
        try {
            block(Fixture(session, renderer, layout) { died })
        } finally {
            renderer.close()
            session.close()
            advanceUntilIdle()
            engine.assertNoLeaks()
        }
    }

    private fun Fixture.planAt(top: Double): RenderPlan =
        RenderPlanner.plan(layout, RenderView(Camera(1f, 0.0, top).clamped(layout, viewport), viewport), renderer.damagedPages::contains)

    @Test
    fun rendersTheVisiblePagesAndReportsTheViewComplete() = test { fixture ->
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        assertThat(renderer.isViewComplete).isFalse()

        advanceUntilIdle()

        assertThat(renderer.isViewComplete).isTrue()
        assertThat(renderer.cache[PageImageKey.base(0, 1f)]).isEqualTo("100x140")
        // The visible pages first, then the pages ahead.
        assertThat(engine.renderRequests.map { it.page.value }.take(3)).containsExactly(1, 0, 2)
    }

    @Test
    fun nothingPlannedAheadStartsBeforeThePagesOnScreenAreDrawn() = test { fixture ->
        val gate = CompletableDeferred<Unit>()
        engine.beforeRender = { gate.await() }
        val plan = fixture.planAt(0.0)
        fixture.renderer.update(plan)
        advanceUntilIdle()
        assertThat(engine.renderRequests.map { it.page.value }.toSet()).isEqualTo(plan.required.map { it.key.page }.toSet())

        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(fixture.renderer.cache.size).isEqualTo(plan.images.size)
    }

    @Test
    fun aPageWaitsForItsSizeAndIsRenderedOnlyInThatSize() = test(knownSizes = 5) { fixture ->
        val renderer = fixture.renderer
        val sizesWanted = launch { renderer.awaitSizesWanted() }
        renderer.update(fixture.planAt(1400.0))
        advanceUntilIdle()
        // The view at page 11 was planned with estimated sizes.
        assertThat(engine.renderRequests).isEmpty()
        assertThat(renderer.isViewComplete).isFalse()
        assertThat(sizesWanted.isCompleted).isTrue()

        // Page 11 is of another size: its plan is wrong. The others are as estimated.
        renderer.learnSizes(5, List(15) { if (it == 5) PageSize(140f, 100f) else pageSize })
        advanceUntilIdle()
        assertThat(engine.renderRequests.map { it.page.value }).containsNoneOf(10, 4)
        assertThat(engine.renderRequests.map { it.page.value }).containsAtLeast(11, 12)
        assertThat(renderer.isViewComplete).isFalse()
    }

    @Test
    fun anEditRendersAgainOnlyWhatItChangedAndDrawsTheOldImageUntilThen() = test { fixture ->
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        val rendered = engine.renderRequests.size
        val base = PageImageKey.base(1, 1f)

        val square = AnnotationContent(AnnotationKind.Square, Rect(10f, 10f, 50f, 50f), interiorColor = 0xFF0000)
        renderer.redraw(fixture.session.edit(DocumentEdit.AddAnnotation(PageIndex(1), square)).changes)
        assertThat(renderer.isViewComplete).isFalse()
        assertThat(renderer.cache[base]).isNotNull()
        assertThat(renderer.cache.isFresh(base)).isFalse()

        advanceUntilIdle()
        // Only the square, 2 pixels wider on every side for its smoothed edges, is rendered again, over the old image.
        val again = engine.renderRequests.drop(rendered)
        assertThat(again.map { it.page.value }).containsExactly(1)
        assertThat(again.single().region).isEqualTo(PixelRegion(8, 8, 44, 44))
        assertThat(renderer.cache.isFresh(base)).isTrue()
        assertThat(renderer.cache.patchesOf(base)).hasSize(1)
        assertThat(renderer.isViewComplete).isTrue()
    }

    @Test
    fun anImageWithSeveralPatchesIsRenderedWholeOnceNothingElseWaits() = test { fixture ->
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        val base = PageImageKey.base(1, 1f)
        repeat(3) {
            renderer.redraw(listOf(PageChange(PageIndex(1), listOf(Rect(0f, 0f, 10f, 10f)))))
            advanceUntilIdle()
        }
        assertThat(renderer.cache.patchesOf(base)).hasSize(3)
        val rendered = engine.renderRequests.size

        // The fourth patch is drawn at once; then the page is rendered whole, without its patches.
        renderer.redraw(listOf(PageChange(PageIndex(1), listOf(Rect(0f, 0f, 10f, 10f)))))
        advanceUntilIdle()
        assertThat(engine.renderRequests.drop(rendered).map { it.region })
            .containsExactly(PixelRegion(0, 0, 12, 12), PixelRegion(0, 0, 100, 140)).inOrder()
        assertThat(renderer.cache.patchesOf(base)).isEmpty()
        assertThat(renderer.cache.isFresh(base)).isTrue()
    }

    @Test
    fun anEditOfMostOfAPageRendersItWhole() = test { fixture ->
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        val rendered = engine.renderRequests.size
        val base = PageImageKey.base(1, 1f)

        renderer.redraw(listOf(PageChange(PageIndex(1), listOf(Rect(0f, 0f, 100f, 100f)))))
        advanceUntilIdle()
        assertThat(engine.renderRequests.drop(rendered).single().region).isEqualTo(PixelRegion(0, 0, 100, 140))
        assertThat(renderer.cache.isFresh(base)).isTrue()
        assertThat(renderer.cache.patchesOf(base)).isEmpty()
    }

    @Test
    fun awaitViewReadyReturnsAsTheNewImagesArrive() = test { fixture ->
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        renderer.awaitViewReady()
        val gate = CompletableDeferred<Unit>()
        engine.beforeRender = { gate.await() }

        renderer.redraw(listOf(PageChange(PageIndex(1), listOf(Rect(0f, 0f, 10f, 10f)))))
        val waiting = async { renderer.awaitViewReady() }
        runCurrent()
        assertThat(waiting.isCompleted).isFalse()
        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(waiting.isCompleted).isTrue()

        engine.beforeRender = { awaitCancellation() }
        renderer.redraw(listOf(PageChange(PageIndex(1), listOf(Rect(0f, 0f, 10f, 10f)))))
        val closing = async { renderer.awaitViewReady() }
        runCurrent()
        renderer.close()
        runCurrent()
        assertThat(closing.isCompleted).isTrue()
    }

    @Test
    fun aRenderOnItsWayWhenTheEditCameIsStartedAgain() = test { fixture ->
        val gate = CompletableDeferred<Unit>()
        engine.beforeRender = { gate.await() }
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        val started = engine.renderRequests.count { it.page.value == 1 }

        renderer.redraw(listOf(PageChange(PageIndex(1), listOf(Rect(0f, 0f, 10f, 10f)))))
        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(engine.renderRequests.count { it.page.value == 1 }).isEqualTo(started + 1)
        assertThat(renderer.cache.isFresh(PageImageKey.base(1, 1f))).isTrue()
    }

    @Test
    fun imagesMoveWithTheirPagesAndOnlyNewPagesAreRendered() = test { fixture ->
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        val before = engine.renderRequests.size
        val first = renderer.cache[PageImageKey.base(0, 1f)]
        // A new page comes first.
        renderer.movePages(List(20) { if (it == 0) null else pageSize }) { it + 1 }
        renderer.learnSizes(0, listOf(pageSize))
        assertThat(renderer.isViewComplete).isFalse()
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        assertThat(renderer.cache[PageImageKey.base(1, 1f)]).isSameInstanceAs(first)
        assertThat(engine.renderRequests.drop(before).map { it.page.value }).containsExactly(0)
        assertThat(renderer.isViewComplete).isTrue()
    }

    @Test
    fun aRenderOnItsWayWhenPagesMovedIsGivenUp() = test { fixture ->
        val gate = CompletableDeferred<Unit>()
        engine.beforeRender = { gate.await() }
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        renderer.movePages(List(20) { pageSize }) { 19 - it }
        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(renderer.cache.size).isEqualTo(0)
    }

    @Test
    fun keepsAtMostFourRendersInFlight() = test { fixture ->
        val gate = CompletableDeferred<Unit>()
        var running = 0
        var most = 0
        engine.beforeRender = {
            running++
            most = maxOf(most, running)
            try {
                gate.await()
            } finally {
                running--
            }
        }
        // A tall screen with seven pages on it.
        val tall = Viewport(width = 100, height = 900)
        val plan = RenderPlanner.plan(fixture.layout, RenderView(Camera().clamped(fixture.layout, tall), tall))
        assertThat(plan.requiredCount).isGreaterThan(PageRenderer.MAX_IN_FLIGHT)
        fixture.renderer.update(plan)
        advanceUntilIdle()
        assertThat(running).isEqualTo(PageRenderer.MAX_IN_FLIGHT)

        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(most).isEqualTo(PageRenderer.MAX_IN_FLIGHT)
        assertThat(fixture.renderer.cache.size).isEqualTo(plan.images.size)
    }

    @Test
    fun aFlingCancelsRendersOfPagesItLeftBehind() = test { fixture ->
        val gate = CompletableDeferred<Unit>()
        engine.beforeRender = { gate.await() }
        fixture.renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()

        // Far down the document before anything finished: the first pages are no longer needed.
        fixture.renderer.update(fixture.planAt(14 * 140.0))
        gate.complete(Unit)
        advanceUntilIdle()

        val cached = (0 until 20).filter { PageImageKey.base(it, 1f) in fixture.renderer.cache }
        assertThat(cached).containsNoneOf(0, 1, 2)
        assertThat(cached).containsAtLeast(14, 15, 16)
        assertThat(fixture.renderer.isViewComplete).isTrue()
    }

    @Test
    fun damagedPagesAreRecordedAndCountAsDone() = test(damaged = setOf(1)) { fixture ->
        fixture.renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()

        assertThat(fixture.renderer.damagedPages).containsExactly(1)
        assertThat(fixture.renderer.isViewComplete).isTrue()
        // Once known, a damaged page is not tried again.
        val before = engine.renderRequests.size
        fixture.renderer.update(fixture.planAt(10.0))
        advanceUntilIdle()
        assertThat(engine.renderRequests.drop(before).map { it.page.value }).doesNotContain(1)
    }

    @Test
    fun staysWithinTheBudgetWhileScrollingThroughTheDocument() = test(budgetBytes = 5 * 100 * 140 * 4L) { fixture ->
        for (step in 0 until 19 * 140 step 70) {
            fixture.renderer.update(fixture.planAt(step.toDouble()))
            advanceUntilIdle()
            assertThat(fixture.renderer.cache.bytes).isAtMost(fixture.renderer.cache.budgetBytes)
            assertThat(fixture.renderer.isViewComplete).isTrue()
        }
    }

    @Test
    fun visiblePagesAreRenderedEvenBeyondTheBudget() = test(budgetBytes = 100 * 140 * 4L) { fixture ->
        val plan = fixture.planAt(0.0)
        fixture.renderer.update(plan)
        advanceUntilIdle()
        assertThat(fixture.renderer.isViewComplete).isTrue()
        // Nothing is planned ahead that does not fit.
        assertThat(engine.renderRequests.map { it.page.value }.toSet()).isEqualTo(plan.required.map { it.key.page }.toSet())
    }

    @Test
    fun trimmingMemoryKeepsWhatIsOnScreenUnlessInTheBackground() = test { fixture ->
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        val visible = fixture.planAt(0.0).required.map { it.key }

        // Hidden: only the visible pages stay, and what is planned ahead is not taken back while the view stays.
        val ahead = renderer.cache.size
        assertThat(ahead).isGreaterThan(visible.size)
        renderer.trimMemory(everything = false)
        assertThat(visible.all { it in renderer.cache }).isTrue()
        assertThat(renderer.cache.size).isEqualTo(visible.size)
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        assertThat(renderer.cache.size).isEqualTo(visible.size)

        renderer.trimMemory(everything = true)
        assertThat(renderer.cache.size).isEqualTo(0)
        assertThat(renderer.isViewComplete).isFalse()
        advanceUntilIdle()
        assertThat(renderer.isViewComplete).isTrue()
        assertThat(renderer.cache.size).isEqualTo(visible.size)

        // Once the reader moves on, pages ahead are rendered again.
        renderer.update(fixture.planAt(movedOn))
        advanceUntilIdle()
        assertThat(renderer.cache.size).isGreaterThan(fixture.planAt(movedOn).requiredCount)
    }

    private fun thumbnails(pages: IntRange, visible: Int = pages.count(), box: IntSize = IntSize(20, 28)) =
        RenderPlan(pages.map { ThumbnailPlanner.thumbnail(it, pageSize, box) }, visible)

    private val PageRenderer<String>.thumbnailPages
        get() = (0 until 20).filter { page -> cache.keysOf(page).any { it.isThumbnail } }

    @Test
    fun thumbnailsComeAfterEverythingTheDocumentNeeds() = test { fixture ->
        val plan = fixture.planAt(0.0)
        fixture.renderer.updateThumbnails(thumbnails(8..12))
        fixture.renderer.update(plan)
        advanceUntilIdle()

        val rendered = engine.renderRequests.map { it.page.value }
        // The thumbnails were asked for first, and were cancelled or waited until the pages on screen were drawn.
        assertThat(rendered.takeLast(5)).containsExactly(8, 9, 10, 11, 12)
        assertThat(fixture.renderer.thumbnailPages).containsExactly(8, 9, 10, 11, 12)
        // Arriving, they redraw the panel only.
        assertThat(fixture.renderer.thumbnailGeneration).isEqualTo(5)
        assertThat(fixture.renderer.generation).isEqualTo(plan.images.size)
    }

    @Test
    fun aPageOnScreenThatWaitsStopsTheThumbnails() = test { fixture ->
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        val stuck = CompletableDeferred<Unit>()
        engine.beforeRender = { if (it.zoom < 1f) stuck.await() }
        renderer.updateThumbnails(thumbnails(10..19))
        advanceUntilIdle()
        assertThat(renderer.thumbnailPages).isEmpty()

        // Every slot holds a thumbnail that does not end; the reader goes to another page.
        renderer.update(fixture.planAt(14 * 140.0))
        advanceUntilIdle()
        assertThat(renderer.isViewComplete).isTrue()

        stuck.complete(Unit)
        advanceUntilIdle()
        assertThat(renderer.thumbnailPages).containsExactlyElementsIn(10..19)
    }

    @Test
    fun thumbnailsLeftBehindAreCancelledAndStayWithinTheirShare() = test(budgetBytes = 8 * 100 * 140 * 4L) { fixture ->
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        engine.beforeRender = { gate.await() }
        renderer.updateThumbnails(thumbnails(0..9))
        advanceUntilIdle()
        renderer.updateThumbnails(thumbnails(10..19))
        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(renderer.thumbnailPages).containsExactlyElementsIn(10..19)
        assertThat(renderer.cache.bytes).isAtMost(renderer.cache.budgetBytes)

        // Larger ones than a quarter of the budget holds: only the most important are made.
        renderer.updateThumbnails(thumbnails(0..19, box = IntSize(50, 70)))
        advanceUntilIdle()
        assertThat(renderer.cache.keysOf(0).any { it.isThumbnail && it.zoom == 0.5f }).isTrue()
        assertThat(renderer.cache.keysOf(19).any { it.isThumbnail && it.zoom == 0.5f }).isFalse()
        assertThat(renderer.cache.bytes).isAtMost(renderer.cache.budgetBytes)
        assertThat(renderer.isViewComplete).isTrue()
    }

    @Test
    fun anImageFinishedAsItsRenderIsCancelledIsFreed() = test { fixture ->
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        val before = images.made
        images.whileMaking = { renderer.updateThumbnails(thumbnails(IntRange.EMPTY)) }
        renderer.updateThumbnails(thumbnails(10..10))
        advanceUntilIdle()
        assertThat(images.made).isEqualTo(before + 1)
        assertThat(renderer.thumbnailPages).isEmpty()
        assertThat(images.freed).containsExactly("20x28")
    }

    @Test
    fun trimmingMemoryKeepsTheThumbnailsOnScreen() = test { fixture ->
        val renderer = fixture.renderer
        renderer.update(fixture.planAt(0.0))
        renderer.updateThumbnails(thumbnails(8..15, visible = 3))
        advanceUntilIdle()
        renderer.trimMemory(everything = false, pause = true)
        assertThat(renderer.thumbnailPages).containsExactly(8, 9, 10)
        renderer.trimMemory(everything = true)
        assertThat(renderer.thumbnailPages).isEmpty()
    }

    @Test
    fun aDamagedPageFoundByItsThumbnailIsKnownToTheDocument() = test(damaged = setOf(15)) { fixture ->
        fixture.renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        val before = fixture.renderer.generation
        fixture.renderer.updateThumbnails(thumbnails(14..16))
        advanceUntilIdle()
        assertThat(fixture.renderer.damagedPages).containsExactly(15)
        assertThat(fixture.renderer.generation).isGreaterThan(before)
        assertThat(fixture.renderer.thumbnailPages).containsExactly(14, 16)
    }

    @Test
    fun reportsAnEngineThatStopped() = test { fixture ->
        engine.simulateEngineDeath()
        fixture.renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        assertThat(fixture.engineDied()).isTrue()
    }

    @Test
    fun closingStopsEverything() = test { fixture ->
        engine.beforeRender = { CompletableDeferred<Unit>().await() }
        fixture.renderer.update(fixture.planAt(0.0))
        advanceUntilIdle()
        fixture.renderer.close()
        advanceUntilIdle()
        assertThat(fixture.renderer.cache.size).isEqualTo(0)
        val before = engine.renderRequests.size
        fixture.renderer.update(fixture.planAt(500.0))
        advanceUntilIdle()
        assertThat(engine.renderRequests).hasSize(before)
    }
}
