// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.OpenFailure
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Test

/** Runs the engine contract against the fake, plus checks of the fake's own test hooks. */
class FakeDocumentEngineTest : DocumentEngineContract() {
    private val fake = FakeDocumentEngine()

    override fun createEngine() = fake

    override fun smokeSource(): DocumentSource = SmokeDocument.fake.asSource("smoke.pdf")

    override fun protectedSmokeSource(): DocumentSource = SmokeDocument.fakeProtected.asSource("smoke-protected.pdf")

    override fun damagedSmokeSource(): DocumentSource = SmokeDocument.fakeDamaged.asSource("smoke-damaged.pdf")

    override fun pageLabelsSource(): DocumentSource = PageLabelsDocument.fake.asSource("page-labels.pdf")

    override fun twoColumnsSource(): DocumentSource = TwoColumnsDocument.fake.asSource("two-columns.pdf")

    override fun contentsSource(): DocumentSource = ContentsDocument.fake.asSource("contents.pdf")

    override fun searchableSource(): DocumentSource = SearchDocument.fake.asSource("search.pdf")

    override fun taggedSource(): DocumentSource = TaggedDocument.fake.asSource("tagged.pdf")

    override fun picturesSource(): DocumentSource = PicturesDocument.fake.asSource("pictures.pdf")

    override fun propertiesSource(): DocumentSource = PropertiesDocument.fake.asSource("properties.pdf")

    override fun protectedPropertiesSource(): DocumentSource = PropertiesDocument.fakeProtected.asSource("properties-protected.pdf")

    override fun verifyAfterTest() = fake.assertNoLeaks()

    @Test
    fun reportsMetadataOutlineAndLinks() = runTest {
        val link = Link(Rect(10f, 10f, 50f, 20f), LinkTarget.External("https://example.org"))
        val outline = listOf(OutlineItem("Chapter 1", LinkTarget.Page(PageIndex(1)), listOf(OutlineItem("Section", null))))
        val document = FakeDocument(
            pages = listOf(FakePage(links = listOf(link)), FakePage()),
            metadata = DocumentMetadata(title = "Report", author = "Someone"),
            outline = outline,
        )
        fake.openOrFail(document.asSource()).use { session ->
            assertThat(session.info.metadata.title).isEqualTo("Report")
            assertThat(session.info.metadata.author).isEqualTo("Someone")
            assertThat(session.outline()).isEqualTo(outline)
            assertThat(session.links(PageIndex(0))).containsExactly(link)
            assertThat(session.links(PageIndex(1))).isEmpty()
        }
    }

    @Test
    fun findsEveryOccurrenceOfARepeatedWord() = runTest {
        val document = FakeDocument(listOf(FakePage(text = listOf(FakeTextRun("ab ab ab", Rect(0f, 0f, 80f, 10f))))))
        fake.openOrFail(document.asSource()).use { session ->
            val lefts = session.search(PageIndex(0), SearchQuery("AB")).map { it.bounds.left }
            assertThat(lefts).containsExactly(0f, 30f, 60f).inOrder()
        }
    }

    @Test
    fun laterBoxesCoverEarlierOnesAndAlphaIsPremultiplied() = runTest {
        val red = 0xFFFF0000.toInt()
        val halfBlue = 0x800000FF.toInt()
        val document = FakeDocument(
            listOf(
                FakePage(
                    boxes = listOf(FakeBox(Rect(0f, 0f, 100f, 100f), red), FakeBox(Rect(50f, 0f, 100f, 100f), halfBlue)),
                ),
            ),
        )
        fake.openOrFail(document.asSource()).use { session ->
            session.render(RenderRequest(PageIndex(0), 1f, PixelRegion(0, 0, 100, 10))).use { pixels ->
                assertThat(pixels.argbAt(10, 5)).isEqualTo(red)
                // 0x80 alpha premultiplies blue 0xFF to 0x80.
                assertThat(pixels.argbAt(70, 5)).isEqualTo(0x80000080.toInt())
            }
        }
    }

    @Test
    fun damagedPageHasSizeButNoContent() = runTest {
        val document = FakeDocument(listOf(FakePage(), FakePage(damaged = true)))
        fake.openOrFail(document.asSource()).use { session ->
            val damaged = PageIndex(1)
            assertThat(session.pageSize(damaged)).isEqualTo(FakePage.A4)
            val error = assertThrowsSuspending<DocumentDamagedException> { session.text(damaged) }
            assertThat(error.page).isEqualTo(damaged)
            assertThrowsSuspending<DocumentDamagedException> { session.render(RenderRequest(damaged, 1f, PixelRegion(0, 0, 8, 8))).close() }
            assertThrowsSuspending<DocumentDamagedException> { session.search(damaged, SearchQuery("x")) }
            assertThat(session.text(PageIndex(0))).isEmpty()
        }
    }

    @Test
    fun unloadablePageHasNoSizeAndNoContent() = runTest {
        val document = FakeDocument(listOf(FakePage(), FakePage(unloadable = true), FakePage()))
        fake.openOrFail(document.asSource()).use { session ->
            val unloadable = PageIndex(1)
            assertThat(session.pageSizes(PageIndex(0), 3)).containsExactly(FakePage.A4, null, FakePage.A4).inOrder()
            assertThrowsSuspending<DocumentDamagedException> { session.pageSize(unloadable) }
            assertThrowsSuspending<DocumentDamagedException> {
                session.render(
                    RenderRequest(unloadable, 1f, PixelRegion(0, 0, 8, 8))
                ).close()
            }
            assertThrowsSuspending<DocumentDamagedException> { session.text(unloadable) }
        }
    }

    @Test
    fun engineDeathBreaksOpenSessionsButNotLaterOpens() = runTest {
        val before = fake.openOrFail(smokeSource())
        fake.simulateEngineDeath()
        assertThrowsSuspending<EngineDiedException> { before.text(PageIndex(0)) }
        before.close()

        fake.openOrFail(smokeSource()).use { after ->
            assertThat(after.text(PageIndex(0))).isEqualTo(SmokeDocument.PAGE_1_TEXT)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancelledRenderReturnsNothingAndLeaksNothing() = runTest {
        val gate = CompletableDeferred<Unit>()
        fake.beforeRender = { gate.await() }
        fake.openOrFail(smokeSource()).use { session ->
            val request = RenderRequest(PageIndex(0), 1f, PixelRegion(0, 0, 8, 8))
            val job = launch { session.render(request).close() }
            advanceUntilIdle()
            assertThat(fake.renderRequests).containsExactly(request)

            job.cancel()
            job.join()
            assertThat(job.isCancelled).isTrue()
            assertThat(fake.openRenderedPixelsCount).isEqualTo(0)
        }
    }

    @Test
    fun sessionClosedWhileRenderIsHeldFailsTheRender() = runTest {
        val gate = CompletableDeferred<Unit>()
        fake.beforeRender = { gate.await() }
        val session = fake.openOrFail(smokeSource())
        val render = async { runCatching { session.render(RenderRequest(PageIndex(0), 1f, PixelRegion(0, 0, 8, 8))) } }
        yield()
        session.close()
        gate.complete(Unit)
        assertThat(render.await().exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun leakCheckReportsUnclosedSessionsAndPixels() = runTest {
        val session = fake.openOrFail(smokeSource())
        val pixels = session.render(RenderRequest(PageIndex(0), 1f, PixelRegion(0, 0, 8, 8)))
        assertThat(fake.openSessionCount).isEqualTo(1)
        assertThat(fake.openRenderedPixelsCount).isEqualTo(1)
        val error = assertThrowsSuspending<AssertionError> { fake.assertNoLeaks() }
        assertThat(error).hasMessageThat().contains("1 open session(s) and 1 unclosed RenderedPixels")

        pixels.close()
        session.close()
        fake.assertNoLeaks()
    }

    @Test
    fun sourcesFromOtherEnginesAreUnreadableToTheFake() = runTest {
        val notFake = ByteArraySource("real.pdf", "%PDF-1.7\n".encodeToByteArray())
        assertThat(fake.open(notFake)).isEqualTo(OpenResult.Failed(OpenFailure.Unreadable))
    }
}
