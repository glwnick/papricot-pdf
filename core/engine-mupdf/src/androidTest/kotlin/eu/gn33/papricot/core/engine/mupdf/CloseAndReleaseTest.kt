// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.argbAt
import eu.gn33.papricot.core.testing.engine.assertColorNear
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * The engine process closes a document's source when the app closes the session (`closeAndRelease`). MuPDF reads the
 * document from its source while it renders, so the source must stay open until the last running render is done;
 * closing it at once made such a render fail as if its page were damaged (seen in the engine contract's
 * closingWhileRenderingIsSafe, about 1 run in 12 on the phone emulator).
 */
@RunWith(AndroidJUnit4::class)
class CloseAndReleaseTest {
    private val context = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun aRenderReadingTheDocumentFinishesAndTheSourceClosesAfterIt() = runBlocking {
        val source = HeldSource(context.assetSource(SmokeDocument.ASSET))
        val session = MuPdfDocumentEngine().openOrFail(source) as MuPdfSession
        source.holdNextRead()
        val render = async(Dispatchers.Default) { session.render(RenderRequest(PageIndex(0), 2f, PixelRegion(500, 400, 16, 16))) }
        assertWithMessage("MuPDF read the document while rendering").that(source.awaitHeldRead()).isTrue()

        session.closeAndRelease(source)
        assertWithMessage("source closed while a render reads it").that(source.isClosed).isFalse()
        source.letRead()

        render.await().use { tile ->
            assertColorNear(tile.argbAt(8, 8), SmokeDocument.GREEN, where = "tile of a render that ran into the close")
        }
        assertWithMessage("source closed after the render").that(source.isClosed).isTrue()
    }

    @Test
    fun withNothingRunningTheSourceClosesAtOnce() = runBlocking {
        val source = HeldSource(context.assetSource(SmokeDocument.ASSET))
        val session = MuPdfDocumentEngine().openOrFail(source) as MuPdfSession
        session.render(RenderRequest(PageIndex(0), 1f, PixelRegion(0, 0, 16, 16))).close()

        session.closeAndRelease(source)

        assertThat(source.isClosed).isTrue()
    }

    /**
     * A reader who flings cancels renders at any moment, also between a part of one being done on another thread and the
     * render hearing of it, when its result is lost. A list left in use there kept the document, and all the engine's
     * caches with it, until the engine's process ended (seen in LargeFormStressTest, about 1 run in 4).
     */
    @Test
    fun aRenderCancelledAsItGoesOnLeavesNothingInUse() = runBlocking {
        for (step in 1..STEPS) {
            val source = HeldSource(context.assetSource(SmokeDocument.ASSET))
            val session = MuPdfDocumentEngine().openOrFail(source) as MuPdfSession
            val dispatcher = CancellingDispatcher(step)
            val render = launch(dispatcher, start = CoroutineStart.LAZY) {
                session.render(RenderRequest(PageIndex(0), 1f, PixelRegion(0, 0, 16, 16))).close()
            }
            dispatcher.job = render
            render.join()

            session.closeAndRelease(source)

            assertWithMessage("source closed after a render cancelled at step $step").that(source.isClosed).isTrue()
        }
    }

    /** Runs [job] on another thread, and cancels it just before the [step]th time it goes on. */
    private class CancellingDispatcher(private val step: Int) : CoroutineDispatcher() {
        lateinit var job: Job
        private val steps = AtomicInteger()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (steps.incrementAndGet() == step) job.cancel()
            Dispatchers.Default.dispatch(context, block)
        }
    }

    /** A source that fails reads once closed, as a file descriptor does, and can hold one read until told to go on. */
    private class HeldSource(private val delegate: DocumentSource) : DocumentSource by delegate {
        private val holdNext = AtomicBoolean(false)
        private val reading = CountDownLatch(1)
        private val mayRead = CountDownLatch(1)

        @Volatile
        var isClosed = false
            private set

        fun holdNextRead() = holdNext.set(true)

        fun awaitHeldRead(): Boolean = reading.await(TIMEOUT_S, TimeUnit.SECONDS)

        fun letRead() = mayRead.countDown()

        override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            if (holdNext.compareAndSet(true, false)) {
                reading.countDown()
                check(mayRead.await(TIMEOUT_S, TimeUnit.SECONDS)) { "The test never let the read go on" }
            }
            if (isClosed) throw IOException("The source is closed")
            return delegate.read(position, buffer, offset, length)
        }

        override fun close() {
            isClosed = true
            delegate.close()
        }
    }

    private companion object {
        const val TIMEOUT_S = 10L

        /** More than the times a render goes on: once started, with its display list, and with its pixels. */
        const val STEPS = 5
    }
}
