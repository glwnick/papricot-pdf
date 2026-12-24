// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.engine

import android.os.ParcelFileDescriptor
import androidx.benchmark.junit4.BenchmarkRule
import androidx.benchmark.junit4.measureRepeated
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import eu.gn33.papricot.benchmark.engine.EngineBenchmark.EngineKind
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Forms (docs/adr/0056-form-performance.md), in the isolated engine process and in-process: opening one, reading a page's
 * fields, and committing a field, with and without calculations, as the viewer does when the reader leaves a field. The
 * undo history grows with each fill, as it does while a form is filled in.
 */
@RunWith(Parameterized::class)
class FormBenchmark(private val kind: EngineKind) {
    @get:Rule
    val benchmark = BenchmarkRule()

    private val context = InstrumentationRegistry.getInstrumentation().context
    private val engine: DocumentEngine = kind.create()
    private var current: Pair<FileDescriptorSource, DocumentSession>? = null

    @After
    fun closeEverything() {
        close()
        (engine as? AutoCloseable)?.close()
    }

    /** Opening the form of 6,000 fields until the fields of its first page are known, as filling it in needs. */
    @Test
    fun openLargeForm() = benchmark.measureRepeated {
        val session = open(BenchmarkDocument.LargeForm)
        runBlocking { session.formWidgets(FIRST_PAGE) }
        runWithMeasurementDisabled { close() }
    }

    /** The 60 fields of a page not read before. */
    @Test
    fun readFieldsOfPage() {
        val session = open(BenchmarkDocument.LargeForm)
        var page = 0
        benchmark.measureRepeated {
            runBlocking { session.formWidgets(PageIndex(page)) }
            page = (page + 1) % LARGE_FORM_PAGES
        }
    }

    @Test
    fun fillField() = fill(BenchmarkDocument.Form)

    /**
     * With the pages around it read too, as after scrolling through the form: MuPDF brings every page it has loaded up to
     * date. The total on the last page is calculated, for which each fill looks for changes in all 6,000 fields.
     */
    @Test
    fun fillFieldOfLargeForm() = fill(BenchmarkDocument.LargeForm, pagesRead = PAGES_KEPT)

    /** A quantity, from which its amount, the page's total and the grand total are calculated. */
    @Test
    fun fillFieldWithCalculations() = fill(BenchmarkDocument.Expenses)

    /** The first fill of a form with calculations, which starts its scripts. */
    @Test
    fun firstFillWithCalculations() = benchmark.measureRepeated {
        val (session, field) = runWithMeasurementDisabled { open(BenchmarkDocument.Expenses).let { it to firstField(it) } }
        runBlocking { session.edit(DocumentEdit.FillField(FIRST_PAGE, field, "12"), FormScripts.On()) }
    }

    private fun fill(document: BenchmarkDocument, pagesRead: Int = 1) {
        val session = open(document)
        for (page in 0 until pagesRead) runBlocking { session.formWidgets(PageIndex(page)) }
        val field = firstField(session)
        var value = 1
        runBlocking { session.edit(DocumentEdit.FillField(FIRST_PAGE, field, "$value"), FormScripts.On()) }
        benchmark.measureRepeated {
            value++
            runBlocking { session.edit(DocumentEdit.FillField(FIRST_PAGE, field, "$value"), FormScripts.On()) }
        }
    }

    private fun firstField(session: DocumentSession): WidgetId = runBlocking { session.formWidgets(FIRST_PAGE) }.first().id

    private fun open(document: BenchmarkDocument): DocumentSession {
        close()
        val file = document.file(context)
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val source = FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor)
        val result = runBlocking { engine.open(source) }
        check(result is OpenResult.Opened) { "${file.name} did not open: $result" }
        return result.session.also { current = source to it }
    }

    private fun close() {
        current?.let { (source, session) ->
            session.close()
            source.close()
        }
        current = null
    }

    companion object {
        val FIRST_PAGE = PageIndex(0)
        const val LARGE_FORM_PAGES = 100

        /** As many pages as the engine keeps loaded (`MuPdfSession.PAGE_CACHE_SIZE`). */
        const val PAGES_KEPT = 8

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun engines(): List<EngineKind> = EngineKind.entries
    }
}
