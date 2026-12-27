// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.engine

import android.os.ParcelFileDescriptor
import androidx.benchmark.junit4.BenchmarkRule
import androidx.benchmark.junit4.measureRepeated
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import eu.gn33.papricot.benchmark.engine.EngineBenchmark.EngineKind
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.io.RandomAccessFile

/**
 * What the tools do to a whole document (docs/adr/0082-tool-performance.md), in the isolated engine process and in-process: changing
 * the pages of the 1,000-page document, taking some out into a file, merging, compressing, looking for hidden data, and redacting.
 */
@RunWith(Parameterized::class)
class DocumentToolsBenchmark(private val kind: EngineKind) {
    @get:Rule
    val benchmark = BenchmarkRule()

    private val context = InstrumentationRegistry.getInstrumentation().context
    private val engine: DocumentEngine = kind.create()
    private val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "tools").apply { mkdirs() }
    private val opened = mutableListOf<AutoCloseable>()

    @After
    fun closeEverything() {
        opened.asReversed().forEach { it.close() }
        (engine as? AutoCloseable)?.close()
        folder.deleteRecursively()
    }

    /** One page dragged from the start of the document to its end, and back again. */
    @Test
    fun movePageOfLargeDocument() = measureEdit(
        DocumentEdit.MovePages(listOf(PageIndex(0)), before = PAGES),
        DocumentEdit.MovePages(listOf(PageIndex(PAGES - 1)), before = 0),
    )

    @Test
    fun turnEveryPageOfLargeDocument() = measureEdit(DocumentEdit.RotatePages(List(PAGES, ::PageIndex), 1))

    /** Every other page, and an undo. */
    @Test
    fun deleteHalfOfLargeDocument() {
        val session = open(BenchmarkDocument.Text)
        val edit = DocumentEdit.DeletePages(List(PAGES / 2) { PageIndex(2 * it) })
        benchmark.measureRepeated {
            runBlocking {
                session.edit(edit)
                session.undo()
            }
        }
    }

    @Test
    fun extractHalfOfLargeDocument() {
        val session = open(BenchmarkDocument.Text)
        val pages = List(PAGES / 2, ::PageIndex)
        benchmark.measureRepeated {
            val target = runWithMeasurementDisabled { newFile() }
            runBlocking { session.extractPages(pages, target) }
            runWithMeasurementDisabled { target.close() }
        }
    }

    /** The 1,000 pages twice, with their scan between them. */
    @Test
    fun mergeLargeDocuments() {
        val sources = listOf(BenchmarkDocument.Text, BenchmarkDocument.Scan, BenchmarkDocument.Text).map(::open)
        benchmark.measureRepeated {
            val target = runWithMeasurementDisabled { newFile() }
            runBlocking {
                engine.create(target).use { merged ->
                    sources.forEachIndexed { index, source -> merged.add(source, "Part $index") }
                    merged.finish()
                }
            }
            runWithMeasurementDisabled { target.close() }
        }
    }

    @Test
    fun compressLargeDocument() = measureCompressing(open(BenchmarkDocument.Text), CompressionLevel.Lossless)

    /** Two pages of it, as each takes long enough. */
    @Test
    fun compressScannedPages() {
        val pages = newFile().also(opened::add)
        runBlocking { open(BenchmarkDocument.Scan).extractPages(listOf(PageIndex(0), PageIndex(1)), pages) }
        measureCompressing(open(FileDescriptorSource(pages.name, pages.fileDescriptor, pages)), CompressionLevel.Balanced)
    }

    @Test
    fun findHiddenDataOfLargeDocument() {
        val session = open(BenchmarkDocument.Text)
        benchmark.measureRepeated {
            val _ = runBlocking { session.hiddenData() }
        }
    }

    /** What is asked before each save: whether there are marks nobody applied. */
    @Test
    fun countMarksOfLargeDocument() = measurePending(withTitles = false)

    /** What is asked before the marks are applied: also which titles repeat what they cover. */
    @Test
    fun findMarkedTitlesOfLargeDocument() = measurePending(withTitles = true)

    private fun measurePending(withTitles: Boolean) {
        val session = open(BenchmarkDocument.Text)
        runBlocking {
            session.edit(DocumentEdit.SetDetails("A title that repeats nothing", "", "", ""))
            session.edit(marks(MARKED))
        }
        benchmark.measureRepeated {
            val _ = runBlocking { session.pendingRedactions(withTitles) }
        }
    }

    /** The first lines of each of a hundred pages, marked at once as everything a search found is. */
    @Test
    fun markHundredPages() = measureEdit(marks(MARKED))

    @Test
    fun redactHundredPages() {
        val session = open(BenchmarkDocument.Text)
        runBlocking { session.edit(marks(MARKED)) }
        benchmark.measureRepeated {
            runBlocking { session.edit(DocumentEdit.ApplyRedactions()) }
            runWithMeasurementDisabled { runBlocking { session.undo() } }
        }
    }

    /** Each of [edits] in turn on the 1,000-page document, an undo after the last not counted. */
    private fun measureEdit(vararg edits: DocumentEdit) {
        val session = open(BenchmarkDocument.Text)
        benchmark.measureRepeated {
            runBlocking { for (edit in edits) session.edit(edit) }
            runWithMeasurementDisabled { runBlocking { repeat(edits.size) { session.undo() } } }
        }
    }

    private fun measureCompressing(session: DocumentSession, level: CompressionLevel) {
        benchmark.measureRepeated {
            val (work, target) = runWithMeasurementDisabled { newFile() to newFile() }
            runBlocking { session.startCompressing(work).use { it.write(level, target) } }
            runWithMeasurementDisabled {
                work.close()
                target.close()
            }
        }
    }

    /** A mark over the first lines of each of the first [count] pages. */
    private fun marks(count: Int) = DocumentEdit.MarkForRedaction(
        List(count) {
            val line = Quad(Point(LEFT, TOP), Point(RIGHT, TOP), Point(LEFT, BOTTOM), Point(RIGHT, BOTTOM))
            DocumentEdit.RedactionArea(PageIndex(it), listOf(line))
        },
    )

    private fun open(document: BenchmarkDocument): DocumentSession {
        val file = document.file(context)
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return open(FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).also(opened::add))
    }

    private fun open(source: FileDescriptorSource): DocumentSession {
        val result = runBlocking { engine.open(source) }
        check(result is OpenResult.Opened) { "${source.name} did not open: $result" }
        return result.session.also(opened::add)
    }

    /** A file of its own, gone from the folder at once: what is written stays readable until it is closed. */
    private fun newFile(): FileDescriptorFile {
        val file = File.createTempFile("tool", ".pdf", folder)
        val access = RandomAccessFile(file, "rw")
        check(file.delete()) { "$file stays" }
        return FileDescriptorFile(file.name, access.fd, access)
    }

    companion object {
        private const val PAGES = 1_000
        private const val MARKED = 100

        /** The first lines of a page. */
        private const val LEFT = 60f
        private const val TOP = 60f
        private const val RIGHT = 400f
        private const val BOTTOM = 100f

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun engines(): List<EngineKind> = EngineKind.entries
    }
}
