// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ComponentCallbacks2
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.ContentsDocument
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.PageLabelsDocument
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.argbAt
import eu.gn33.papricot.feature.viewer.ViewerUiState.Failed.Reason
import eu.gn33.papricot.feature.viewer.canvas.Camera
import eu.gn33.papricot.feature.viewer.canvas.DocumentLayout
import eu.gn33.papricot.feature.viewer.canvas.ImageFactory
import eu.gn33.papricot.feature.viewer.canvas.PageImageKey
import eu.gn33.papricot.feature.viewer.canvas.RenderPlanner
import eu.gn33.papricot.feature.viewer.canvas.RenderView
import eu.gn33.papricot.feature.viewer.canvas.Viewport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.FileNotFoundException

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeDocumentEngine()
    private val images = RecordingImages()
    private val history = RecordingHistory()
    private val viewModel = ViewerViewModel(
        engine,
        DocumentSources { error("URIs are not used here") },
        ReadOnlyFiles,
        history,
        images,
        ViewerRuntime(
            dispatcher,
            dispatcher,
            TraceSections.None,
            thumbnails = { pixels -> byteArrayOf(pixels.width.toByte()) },
            settings = ViewerSettings(64L * 1024 * 1024)
        ),
    )

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) {
        block()
        // Clearing the ViewModel must release everything it opened.
        viewModel.closeDocument()
        advanceUntilIdle()
        engine.assertNoLeaks()
        // Only documents the user chose by their URI go on the recent documents; these tests open none.
        assertThat(history.recorded).isEmpty()
    }

    private val shown: ShownDocument get() = (viewModel.state.value as ViewerUiState.Showing).document

    /** Does what the canvas does on a phone 1190 pixels wide at the top of the document: plans and renders. */
    private fun showTheStart() {
        val layout = DocumentLayout(shown.pageSizes, pageWidth = 1190, margin = 0, gap = 0)
        val viewport = Viewport(1190, 2000)
        shown.renderer.update(RenderPlanner.plan(layout, RenderView(Camera().clamped(layout, viewport), viewport)))
    }

    @Test
    fun opensDocumentWithItsPageSizes() = test {
        viewModel.open { SmokeDocument.fake.asSource("smoke.pdf") }
        advanceUntilIdle()

        assertThat(shown.name).isEqualTo("smoke.pdf")
        assertThat(shown.pageCount).isEqualTo(2)
        assertThat(shown.pageSizes).containsExactly(PageSize(595f, 842f), PageSize(595f, 842f))
        // Nothing renders before the canvas asks.
        assertThat(engine.renderRequests).isEmpty()
    }

    @Test
    fun onlyAFileThatHadToBeRepairedIsToldTheReader() = test {
        viewModel.open { SmokeDocument.fake.asSource() }
        advanceUntilIdle()
        assertThat(shown.repairUntold).isFalse()

        viewModel.open { SmokeDocument.fakeDamaged.asSource() }
        advanceUntilIdle()
        assertThat(shown.repairUntold).isTrue()
    }

    @Test
    fun pageLabelsArriveOnceTheFirstViewIsShown() = test {
        viewModel.open { PageLabelsDocument.fake.asSource() }
        advanceUntilIdle()
        // Page numbers until the pages on screen are drawn, so reading labels never delays them.
        assertThat(shown.pageLabels).isEqualTo(PageLabels.numbers(PageLabelsDocument.LABELS.size))
        showTheStart()
        advanceUntilIdle()
        assertThat(shown.pageLabels.label(PageIndex(1))).isEqualTo("i")
        assertThat(shown.pageLabels.label(PageIndex(6))).isEqualTo("Annex Ä-AA")
    }

    @Test
    fun pagesRenderForTheCanvasAtItsWidth() = test {
        viewModel.open { SmokeDocument.fake.asSource() }
        advanceUntilIdle()
        showTheStart()
        advanceUntilIdle()

        // 1190 px for a 595 pt page is zoom 2, rendered whole.
        assertThat(images.created.first()).isEqualTo(1190 to 1684)
        assertThat(images.greenAtBoxCenter.first()).isTrue()
        assertThat(PageImageKey.base(0, 2f) in shown.renderer.cache).isTrue()
    }

    @Test
    fun screenIsCompleteOnlyOnceThePagesOnScreenAreShown() = test {
        assertThat(viewModel.state.value.isComplete).isTrue()
        viewModel.open { SmokeDocument.fake.asSource() }
        assertThat(viewModel.state.value.isComplete).isFalse()
        advanceUntilIdle()
        // Opened, but the canvas has not asked for pages yet.
        assertThat(viewModel.state.value.isComplete).isFalse()
        showTheStart()
        advanceUntilIdle()
        assertThat(viewModel.state.value.isComplete).isTrue()
    }

    @Test
    fun longDocumentsShowAtOnceAndGetTheirExactLayoutOnceTheFirstViewIsDrawn() = test {
        val pages = List(2500) { index -> FakePage(size = if (index >= 2000) PageSize(842f, 595f) else PageSize(595f, 842f)) }
        viewModel.open { FakeDocument(pages).asSource() }
        advanceUntilIdle()

        // Shown with every page, the unread ones estimated, and nothing more read before the first view.
        assertThat(shown.pageSizes).hasSize(2500)
        assertThat(shown.pageSizes.last()).isEqualTo(PageSize(595f, 842f))

        showTheStart()
        advanceUntilIdle()
        assertThat(shown.pageSizes).isEqualTo(pages.map { it.size })
    }

    @Test
    fun pagesTooDamagedToLoadGetAnEstimatedSizeAndCountAsDamaged() = test {
        val wide = PageSize(842f, 595f)
        viewModel.open { FakeDocument(listOf(FakePage(size = wide), FakePage(unloadable = true), FakePage())).asSource() }
        advanceUntilIdle()

        assertThat(shown.pageSizes).containsExactly(wide, wide, FakePage.A4).inOrder()
        assertThat(shown.renderer.damagedPages).containsExactly(1)
    }

    @Test
    fun passwordFlowAsksRejectsWrongAndOpensWithRight() = test {
        viewModel.open { SmokeDocument.fakeProtected.asSource("secret.pdf") }
        advanceUntilIdle()
        assertThat(viewModel.state.value).isEqualTo(ViewerUiState.NeedsPassword("secret.pdf"))

        viewModel.submitPassword("nope")
        assertThat(viewModel.state.value).isEqualTo(ViewerUiState.NeedsPassword("secret.pdf", checking = true))
        advanceUntilIdle()
        assertThat(viewModel.state.value).isEqualTo(ViewerUiState.NeedsPassword("secret.pdf", attempt = 1))

        viewModel.submitPassword("still wrong")
        advanceUntilIdle()
        val secondTry = viewModel.state.value as ViewerUiState.NeedsPassword
        assertThat(secondTry.attempt).isEqualTo(2)
        assertThat(secondTry.wrongPassword).isTrue()

        viewModel.submitPassword(SmokeDocument.PASSWORD)
        advanceUntilIdle()
        assertThat(shown.name).isEqualTo("secret.pdf")
    }

    @Test
    fun cancellingThePasswordReleasesTheDocument() = test {
        val source = SmokeDocument.fakeProtected.asSource()
        viewModel.open { source }
        advanceUntilIdle()
        viewModel.cancelPassword()
        assertThat(viewModel.state.value).isEqualTo(ViewerUiState.Empty)
        assertThat(source.isClosed).isTrue()
    }

    @Test
    fun unreadableContentFails() = test {
        viewModel.open { ByteArraySource("notes.pdf", "plain text".encodeToByteArray()) }
        advanceUntilIdle()
        assertThat(viewModel.state.value).isEqualTo(ViewerUiState.Failed(Reason.Unreadable))
    }

    @Test
    fun fileThatCannotBeReadFailsAndCanBeRetried() = test {
        var attempts = 0
        viewModel.open {
            attempts++
            if (attempts == 1) throw FileNotFoundException("gone") else SmokeDocument.fake.asSource()
        }
        advanceUntilIdle()
        assertThat(viewModel.state.value).isEqualTo(ViewerUiState.Failed(Reason.ReadError))

        viewModel.retry()
        advanceUntilIdle()
        assertThat(viewModel.state.value).isInstanceOf(ViewerUiState.Showing::class.java)
    }

    @Test
    fun engineDeathWhileRenderingFailsAndRetryReopens() = test {
        val gate = CompletableDeferred<Unit>()
        engine.beforeRender = { gate.await() }
        viewModel.open { SmokeDocument.fake.asSource() }
        advanceUntilIdle()
        showTheStart()
        advanceUntilIdle()
        engine.simulateEngineDeath()
        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(viewModel.state.value).isEqualTo(ViewerUiState.Failed(Reason.EngineStopped))

        engine.beforeRender = {}
        viewModel.retry()
        advanceUntilIdle()
        showTheStart()
        advanceUntilIdle()
        assertThat(viewModel.state.value.isComplete).isTrue()
    }

    @Test
    fun engineDeathWhileReadingTheTableOfContentsFails() = test {
        viewModel.open { ContentsDocument.fake.asSource() }
        advanceUntilIdle()
        val outline = shown.contents.outline
        engine.simulateEngineDeath()
        outline.read()
        advanceUntilIdle()
        assertThat(viewModel.state.value).isEqualTo(ViewerUiState.Failed(Reason.EngineStopped))
    }

    @Test
    fun theTableOfContentsOfADocumentNoLongerShownFailsNothing() = test {
        viewModel.open { ContentsDocument.fake.asSource() }
        advanceUntilIdle()
        val outline = shown.contents.outline
        engine.simulateEngineDeath()
        viewModel.open { SmokeDocument.fake.asSource() }
        advanceUntilIdle()
        outline.read()
        advanceUntilIdle()
        assertThat(shown.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT)
    }

    @Test
    fun damagedPageIsReportedWithoutFailingTheDocument() = test {
        viewModel.open { FakeDocument(listOf(FakePage(damaged = true), FakePage())).asSource() }
        advanceUntilIdle()
        showTheStart()
        advanceUntilIdle()
        assertThat(shown.renderer.damagedPages).containsExactly(0)
        assertThat(viewModel.state.value.isComplete).isTrue()
    }

    @Test
    fun trimmingMemoryInTheBackgroundDropsRenderedPages() = test {
        viewModel.open { SmokeDocument.fake.asSource() }
        advanceUntilIdle()
        showTheStart()
        advanceUntilIdle()
        assertThat(shown.renderer.cache.size).isGreaterThan(0)

        viewModel.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertThat(shown.renderer.cache.size).isEqualTo(0)
    }

    /** Android asks a hidden app for memory; rendering the pages again at once would take it right back. */
    @Test
    fun nothingIsRenderedWhileHiddenOnceMemoryWasGivenBack() = test {
        viewModel.open { SmokeDocument.fake.asSource() }
        advanceUntilIdle()
        showTheStart()
        advanceUntilIdle()
        val renders = engine.renderRequests.size

        viewModel.onShownChange(false)
        viewModel.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        advanceUntilIdle()
        assertThat(shown.renderer.cache.size).isEqualTo(0)
        assertThat(engine.renderRequests).hasSize(renders)

        viewModel.onShownChange(true)
        advanceUntilIdle()
        assertThat(shown.renderer.isViewComplete).isTrue()
    }

    @Test
    fun aDocumentClosedWhileItIsStillOpeningIsReleased() = test {
        val gate = CompletableDeferred<Unit>()
        val slow = SmokeDocument.fake.asSource("slow.pdf")
        // Reading cannot be interrupted, like reading a real file: it finishes even after the user moved on.
        viewModel.open {
            withContext(NonCancellable) { gate.await() }
            slow
        }
        advanceUntilIdle()
        // The user opens another file before the first one has been read.
        viewModel.open { SmokeDocument.fake.asSource("quick.pdf") }
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(slow.isClosed).isTrue()
        assertThat(engine.openSessionCount).isEqualTo(1)
        assertThat(shown.name).isEqualTo("quick.pdf")
    }

    @Test
    fun openingAnotherDocumentReleasesTheFirst() = test {
        val first = SmokeDocument.fake.asSource("first.pdf")
        viewModel.open { first }
        advanceUntilIdle()
        showTheStart()
        advanceUntilIdle()
        viewModel.open { SmokeDocument.fake.asSource("second.pdf") }
        advanceUntilIdle()
        assertThat(first.isClosed).isTrue()
        assertThat(engine.openSessionCount).isEqualTo(1)
        assertThat(shown.name).isEqualTo("second.pdf")
    }

    /** Records each image it is asked to make, and whether the green box of the smoke page is where it belongs. */
    private class RecordingImages : ImageFactory<ImageBitmap> {
        val created = mutableListOf<Pair<Int, Int>>()
        val greenAtBoxCenter = mutableListOf<Boolean>()

        override fun create(pixels: RenderedPixels): ImageBitmap {
            created += pixels.width to pixels.height
            // The box center is at (297.5, 242) points.
            val zoom = pixels.width / 595f
            greenAtBoxCenter += pixels.argbAt((297.5f * zoom).toInt(), (242f * zoom).toInt()) == SmokeDocument.GREEN
            return FakeImage(pixels.width, pixels.height)
        }
    }
}

/** An image of a size, without pixels. */
internal class FakeImage(override val width: Int, override val height: Int) : ImageBitmap {
    override val colorSpace: ColorSpace = ColorSpaces.Srgb
    override val hasAlpha: Boolean = true
    override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888

    override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) =
        throw UnsupportedOperationException()

    override fun prepareToDraw() = Unit
}
