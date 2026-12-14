// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.engine

import android.os.ParcelFileDescriptor
import androidx.benchmark.junit4.BenchmarkRule
import androidx.benchmark.junit4.measureRepeated
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.PageAreaKind
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.engine.ipc.RemoteDocumentEngine
import eu.gn33.papricot.core.engine.mupdf.MuPdfDocumentEngine
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.io.RandomAccessFile

/**
 * The engine operations the viewer waits on, measured in the isolated engine process the app uses ("remote") and
 * in-process ("local"); the difference is the cost of the process boundary.
 */
@RunWith(Parameterized::class)
class EngineBenchmark(private val kind: EngineKind) {
    @get:Rule
    val benchmark = BenchmarkRule()

    private val context = InstrumentationRegistry.getInstrumentation().context
    private val engine: DocumentEngine = kind.create()
    private val sessions = mutableListOf<OpenDocument>()

    @After
    fun closeEverything() {
        sessions.forEach { it.close() }
        (engine as? AutoCloseable)?.close()
    }

    /** Opening a 1,000-page document and closing it again. */
    @Test
    fun openLargeDocument() {
        val file = BenchmarkDocument.Text.file(context)
        benchmark.measureRepeated {
            runBlocking { open(file).close() }
        }
    }

    /** Sizes of all 1,000 pages right after opening, which the viewer needs to lay the document out. */
    @Test
    fun pageSizesOfLargeDocument() {
        val file = BenchmarkDocument.Text.file(context)
        var current = runBlocking { open(file) }
        try {
            benchmark.measureRepeated {
                runWithMeasurementDisabled {
                    current.close()
                    current = runBlocking { open(file) }
                }
                runBlocking { current.session.pageSizes(PageIndex(0), current.session.info.pageCount) }
            }
        } finally {
            current.close()
        }
    }

    /**
     * Page 1 at the width of a phone screen (1080 pixels) right after opening, as the viewer shows it first: every
     * iteration starts from a freshly opened document (not timed), so nothing of the page is prepared yet.
     */
    @Test
    fun firstPageText() = firstPageAtPhoneWidth(BenchmarkDocument.Text)

    @Test
    fun firstPageScan() = firstPageAtPhoneWidth(BenchmarkDocument.Scan)

    @Test
    fun firstPageVector() = firstPageAtPhoneWidth(BenchmarkDocument.Vector)

    /** A 512 by 512 pixel tile from the middle of a dense drawing at 400%, again and again, as zooming and panning render. */
    @Test
    fun zoomedTileVector() {
        val session = session(BenchmarkDocument.Vector)
        val request = zoomedTiles(session).first()
        benchmark.measureRepeated {
            runBlocking { session.render(request).close() }
        }
    }

    /** Four neighboring 512-pixel tiles of a dense drawing at 400%, requested one after another. */
    @Test
    fun fourTilesOneByOneVector() {
        val session = session(BenchmarkDocument.Vector)
        val requests = zoomedTiles(session)
        benchmark.measureRepeated {
            runBlocking { requests.forEach { session.render(it).close() } }
        }
    }

    /** The same four tiles requested at once, as the viewer does when a zoomed page comes into view. */
    @Test
    fun fourTilesInParallelVector() {
        val session = session(BenchmarkDocument.Vector)
        val requests = zoomedTiles(session)
        benchmark.measureRepeated {
            runBlocking { requests.map { async(Dispatchers.Default) { session.render(it).close() } }.awaitAll() }
        }
    }

    /** The text of one page, which search, selection and text-to-speech start from. */
    @Test
    fun pageText() {
        val session = session(BenchmarkDocument.Text)
        benchmark.measureRepeated {
            runBlocking { session.text(PageIndex(TEXT_PAGE)) }
        }
    }

    /** Searching the first 50 pages of a long document for a phrase on none of them. */
    @Test
    fun search50Pages() {
        val session = session(BenchmarkDocument.Text)
        benchmark.measureRepeated {
            runBlocking { repeat(SEARCH_PAGES) { session.search(PageIndex(it), SearchQuery("page 1000")) } }
        }
    }

    /** The same for a word that is on every page many times, whose matches come with the text around them. */
    @Test
    fun search50PagesWithManyMatches() {
        val session = session(BenchmarkDocument.Text)
        benchmark.measureRepeated {
            runBlocking { repeat(SEARCH_PAGES) { session.search(PageIndex(it), SearchQuery("the", wholeWords = true)) } }
        }
    }

    /**
     * Saving one annotation into the 1,000-page document, as the save pipeline does (docs/adr/0036-saving.md): written
     * into a new private file, appended to the original bytes, opened again and checked. Every iteration starts from a
     * freshly opened document with one annotation added (not timed).
     */
    @Test
    fun saveOneAnnotationIntoLargeDocument() {
        val file = BenchmarkDocument.Text.file(context)
        val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "saved").apply { mkdirs() }
        var current = runBlocking { open(file) }
        try {
            benchmark.measureRepeated {
                val target = runWithMeasurementDisabled {
                    current.close()
                    folder.listFiles()?.forEach { it.delete() }
                    current = runBlocking { open(file) }
                    runBlocking { current.session.edit(DocumentEdit.AddAnnotation(PageIndex(0), SQUARE)) }
                    val saved = File(folder, "saved.pdf")
                    val access = RandomAccessFile(saved, "rw")
                    FileDescriptorFile(saved.name, access.fd, access)
                }
                // The session owns the file it saved into, and closes it with the session.
                runBlocking { current.session.save(target) }
            }
        } finally {
            current.close()
            folder.deleteRecursively()
        }
    }

    /**
     * The pictures of a page of text, which a reading mode asks for each page it shows (ADR 0025), once the page is rendered
     * and so interpreted.
     */
    @Test
    fun picturesText() = picturesOfRenderedPage(BenchmarkDocument.Text, PageIndex(TEXT_PAGE))

    /** The same for a dense drawing, the hardest page to read pictures from. */
    @Test
    fun picturesVector() = picturesOfRenderedPage(BenchmarkDocument.Vector, PageIndex(0))

    private fun picturesOfRenderedPage(document: BenchmarkDocument, page: PageIndex) {
        val session = session(document)
        runBlocking {
            val size = session.pageSize(page)
            session.render(RenderRequest.wholePage(page, size, PHONE_WIDTH / size.width)).close()
        }
        benchmark.measureRepeated {
            runBlocking { session.areas(page, PageAreaKind.Pictures) }
        }
    }

    private fun firstPageAtPhoneWidth(document: BenchmarkDocument) {
        val file = document.file(context)
        val page = PageIndex(0)
        var current = runBlocking { open(file) }
        try {
            benchmark.measureRepeated {
                runWithMeasurementDisabled {
                    current.close()
                    current = runBlocking { open(file) }
                }
                runBlocking {
                    val size = current.session.pageSize(page)
                    current.session.render(RenderRequest.wholePage(page, size, PHONE_WIDTH / size.width)).close()
                }
            }
        } finally {
            current.close()
        }
    }

    /** Four 512-pixel tiles in a square around the middle of page 1 at 400%. */
    private fun zoomedTiles(session: DocumentSession): List<RenderRequest> {
        val page = PageIndex(0)
        val zoom = 4f
        val size = runBlocking { session.pageSize(page) }
        val left = size.pixelWidth(zoom) / 2 - TILE
        val top = size.pixelHeight(zoom) / 2 - TILE
        return listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1).map { (column, row) ->
            RenderRequest(page, zoom, PixelRegion(left + column * TILE, top + row * TILE, TILE, TILE))
        }
    }

    private fun session(document: BenchmarkDocument): DocumentSession =
        runBlocking { open(document.file(context)) }.also { sessions += it }.session

    private suspend fun open(file: java.io.File): OpenDocument {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val source = FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor)
        val result = engine.open(source)
        check(result is OpenResult.Opened) { "${file.name} did not open: $result" }
        return OpenDocument(source, result.session)
    }

    private class OpenDocument(val source: FileDescriptorSource, val session: DocumentSession) : AutoCloseable {
        override fun close() {
            session.close()
            source.close()
        }
    }

    enum class EngineKind {
        Remote,
        Local,
        ;

        fun create(): DocumentEngine = when (this) {
            Remote -> RemoteDocumentEngine(InstrumentationRegistry.getInstrumentation().targetContext)
            Local -> MuPdfDocumentEngine()
        }

        override fun toString(): String = name.lowercase()
    }

    companion object {
        const val PHONE_WIDTH = 1080f
        const val TILE = 512
        const val TEXT_PAGE = 10
        const val SEARCH_PAGES = 50

        /** The annotation the save benchmark adds: a red square near the top of page 1. */
        val SQUARE = AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(56f, 56f, 156f, 156f), color = 0xFF0000)

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun engines(): List<EngineKind> = EngineKind.entries
    }
}
