// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.engine

import android.os.ParcelFileDescriptor
import androidx.benchmark.junit4.BenchmarkRule
import androidx.benchmark.junit4.measureRepeated
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import eu.gn33.papricot.benchmark.engine.EngineBenchmark.Companion.PHONE_WIDTH
import eu.gn33.papricot.benchmark.engine.EngineBenchmark.EngineKind
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Editing the 1,000-page document (docs/adr/0048-editing-performance.md), in the isolated engine process and in-process:
 * the first edit (which reads the document's objects once, ADR 0047), an edit, undo and redo, and saving in full, the
 * way a file that cannot be appended to is saved (ADR 0036).
 */
@RunWith(Parameterized::class)
class EditBenchmark(private val kind: EngineKind) {
    @get:Rule
    val benchmark = BenchmarkRule()

    private val context = InstrumentationRegistry.getInstrumentation().context
    private val engine: DocumentEngine = kind.create()
    private val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "edits").apply { mkdirs() }
    private var current: OpenDocument? = null

    @After
    fun closeEverything() {
        current?.close()
        (engine as? AutoCloseable)?.close()
        folder.deleteRecursively()
    }

    /** The first edit of a document just opened, which reads its objects once (ADR 0047). */
    @Test
    fun firstEditOfLargeDocument() {
        val file = BenchmarkDocument.Text.file(context)
        benchmark.measureRepeated {
            val session = runWithMeasurementDisabled { reopen(file) }
            runBlocking { session.edit(ADD) }
        }
    }

    /** One more square on a page of a document edited before. */
    @Test
    fun editLargeDocument() {
        val session = editedSession()
        benchmark.measureRepeated {
            runBlocking { session.edit(ADD) }
        }
    }

    @Test
    fun undoInLargeDocument() {
        val session = editedSession()
        benchmark.measureRepeated {
            runWithMeasurementDisabled { runBlocking { session.edit(ADD) } }
            runBlocking { session.undo() }
        }
    }

    /** Always of the same square: with a new one each time, the page filled up and each redo took longer than the last. */
    @Test
    fun redoInLargeDocument() {
        val session = editedSession()
        runBlocking { session.edit(ADD) }
        benchmark.measureRepeated {
            runWithMeasurementDisabled { runBlocking { session.undo() } }
            runBlocking { session.redo() }
        }
    }

    /**
     * An undo and the render of what it changed on page 1 at phone width, as the viewer draws it again over the page
     * image it has (ADR 0048): the engine's part of taking an edit back.
     */
    @Test
    fun undoAndPatchInLargeDocument() {
        val session = editedSession()
        val page = PageIndex(0)
        val size = runBlocking { session.pageSize(page) }
        val zoom = PHONE_WIDTH / size.width
        benchmark.measureRepeated {
            val result = runBlocking { session.undo() }
            val area = result.changes.single { it.page == page }.areas.single()
            val margin = PageChange.SMOOTHED_EDGE_PIXELS
            val left = max(0, floor(area.left * zoom).toInt() - margin)
            val top = max(0, floor(area.top * zoom).toInt() - margin)
            val right = min(size.pixelWidth(zoom), ceil(area.right * zoom).toInt() + margin)
            val bottom = min(size.pixelHeight(zoom), ceil(area.bottom * zoom).toInt() + margin)
            runBlocking { session.render(RenderRequest(page, zoom, PixelRegion(left, top, right - left, bottom - top))).close() }
            runWithMeasurementDisabled { runBlocking { session.redo() } }
        }
    }

    /**
     * Saving the 1,000-page document with one annotation added in full: written anew, opened again and checked. Its copy
     * has bytes before its header, which MuPDF cannot append to (ADR 0036). Each iteration starts from the copy freshly
     * opened with the square added (not timed).
     */
    @Test
    fun saveLargeDocumentInFull() {
        val original = BenchmarkDocument.Text.file(context)
        val copy = File(folder, "prefixed.pdf")
        copy.outputStream().use { out ->
            out.write(BYTES_BEFORE_HEADER)
            original.inputStream().use { it.copyTo(out) }
        }
        benchmark.measureRepeated {
            val target = runWithMeasurementDisabled {
                val session = reopen(copy)
                runBlocking {
                    session.edit(ADD)
                    check(session.editState().savesInFull) { "The copy would be appended to" }
                }
                val saved = File(folder, "saved.pdf").apply { delete() }
                val access = RandomAccessFile(saved, "rw")
                FileDescriptorFile(saved.name, access.fd, access)
            }
            // The session owns the file it saved into, and closes it with the session.
            val report = runBlocking { checkNotNull(current).session.save(target) }
            runWithMeasurementDisabled { check(!report.incremental) { "The copy was appended to" } }
        }
    }

    /** A session of the 1,000-page document with one square added, so the document is no longer as it was opened. */
    private fun editedSession(): DocumentSession =
        reopen(BenchmarkDocument.Text.file(context)).also { runBlocking { it.edit(ADD) } }

    private fun reopen(file: File): DocumentSession {
        current?.close()
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val source = FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor)
        val result = runBlocking { engine.open(source) }
        check(result is OpenResult.Opened) { "${file.name} did not open: $result" }
        return OpenDocument(source, result.session).also { current = it }.session
    }

    private class OpenDocument(val source: FileDescriptorSource, val session: DocumentSession) : AutoCloseable {
        override fun close() {
            session.close()
            source.close()
        }
    }

    companion object {
        val ADD = DocumentEdit.AddAnnotation(PageIndex(0), EngineBenchmark.SQUARE)

        /** What some writers put before the header, such as a mail gateway's line. */
        val BYTES_BEFORE_HEADER = "Received from a gateway\n".toByteArray(Charsets.ISO_8859_1)

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun engines(): List<EngineKind> = EngineKind.entries
    }
}
