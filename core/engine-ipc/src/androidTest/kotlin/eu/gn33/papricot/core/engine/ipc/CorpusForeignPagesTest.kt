// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.PagesDocument
import eu.gn33.papricot.core.testing.engine.bytes
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/**
 * Copies pages of every corpus file into a file of their own, and from that into another document
 * (docs/adr/0067-copying-pages-between-documents.md): each must look and read as before in both, and in the document once
 * the step is taken back and made again. tools/corpus/check-copied.py checks both files with qpdf and Poppler.
 */
@RunWith(AndroidJUnit4::class)
class CorpusForeignPagesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val written = CorpusForms.results("copied")
    private var slowest: Pair<Duration, String> = Duration.ZERO to ""
    private val other = File(written, "other.pdf").also { file ->
        file.outputStream().use { output -> instrumentation.context.assets.open(PagesDocument.ASSET).use { it.copyTo(output) } }
    }

    @Test
    fun everyPageLooksTheSameInAnotherDocument() = runBlocking {
        val only = InstrumentationRegistry.getArguments().getString("files")?.let(::Regex)
        val engine = RemoteDocumentEngine(instrumentation.targetContext)
        val problems = mutableListOf<String>()
        var copied = 0
        try {
            for ((path, file) in CorpusForms.files().filterKeys { only == null || only.containsMatchIn(it) }) {
                try {
                    val found = withDocument(engine, file) { problemsOf(engine, path, it) } ?: continue
                    copied++
                    problems += found.map { "$path: $it" }
                } catch (refused: DocumentDamagedException) {
                    Log.w(TAG, path, refused)
                    problems += "$path: refused"
                } catch (@Suppress("SwallowedException") died: EngineDiedException) {
                    problems += "$path: the engine stopped"
                }
            }
        } finally {
            engine.close()
        }
        CorpusForms.handToHost(written, FOR_HOST)
        Log.i(TAG, "Copied pages of $copied files; the slowest step took ${slowest.first}: ${slowest.second}")
        val known = knownDifferences()
        val unexplained = problems.filter { problem -> known.none { it.explains(problem) } }
        unexplained.forEach { Log.e(TAG, it) }
        assertThat(unexplained).isEmpty()
        assertThat(slowest.first).isLessThan(MAX_STEP)
        if (only == null) {
            assertThat(copied).isAtLeast(MIN_FILES)
            assertThat(known.filter { entry -> problems.none(entry::explains) }).isEmpty()
        }
    }

    /** A [difference] of the file [path] that has a reason. */
    private data class Known(val path: String, val difference: String) {
        fun explains(problem: String) = problem.startsWith("$path: ") && difference in problem
    }

    private fun knownDifferences(): List<Known> {
        val lines = instrumentation.context.assets.open(KNOWN_DIFFERENCES).bufferedReader().use { it.readLines() }
        return lines.filterNot { it.startsWith("#") || it.isBlank() }.map { line ->
            val (path, difference, reason) = line.split('\t')
            check(reason.isNotBlank()) { "No reason for $path" }
            Known(path, difference)
        }
    }

    private suspend fun <T> withDocument(engine: RemoteDocumentEngine, file: File, block: suspend (DocumentSession) -> T): T? =
        sourceOf(file).use { source -> (engine.open(source) as? OpenResult.Opened)?.session?.use { block(it) } }

    private fun sourceOf(file: File): FileDescriptorSource {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor)
    }

    /** Copies the last, the first and the middle page of the document [path], open in [session]; null if none can be drawn. */
    private suspend fun problemsOf(engine: RemoteDocumentEngine, path: String, session: DocumentSession): List<String>? {
        val count = session.pageCount
        if (count == 0) return null
        val looks = listOf(count - 1, 0, count / 2).distinct().mapNotNull { page -> lookOf(session, page)?.let { page to it } }
        if (looks.isEmpty()) return null
        val pages = looks.map { it.first }
        val file = File(written, path)
        check(file.parentFile?.run { isDirectory || mkdirs() } == true) { "No folder for $file" }
        timed("$path, extracting") {
            RandomAccessFile(file, "rw").use { session.extractPages(pages.map(::PageIndex), FileDescriptorFile(file.name, it.fd, it)) }
        }
        describe(path, looks.size, pages)
        val inFile = withDocument(engine, file) { extracted ->
            listOfNotNull("the file is damaged".takeIf { extracted.info.repaired }) + differences(extracted, looks, 0, "extracted")
        } ?: listOf("the file does not open")
        return inFile + checkNotNull(withDocument(engine, other) { putInto(it, path, file, looks.withoutIntent(file)) })
    }

    /**
     * These looks without their pixels if the document of [file] says what its colors look like in print: they look as the
     * document they are put into has it then, and check-copied.py compares them in Poppler, which does not go by that.
     */
    private fun List<Pair<Int, Look>>.withoutIntent(file: File): List<Pair<Int, Look>> {
        val catalog = file.readBytes().toString(Charsets.ISO_8859_1).substringAfterLast("/Catalog").substringBefore("endobj")
        return if ("/OutputIntents" in catalog) map { (page, look) -> page to look.copy(pixels = emptyList()) } else this
    }

    /** Puts the pages in [file], which look like [looks], into the document open in [session]. */
    private suspend fun putInto(session: DocumentSession, path: String, file: File, looks: List<Pair<Int, Look>>): List<String> {
        val own = checkNotNull(lookOf(session, 0))
        val fields = suspend { session.formWidgets(PageIndex(FIELDS)).map { it.name to it.value } }
        val before = fields()
        val problems = mutableListOf<String>()
        timed("$path, inserting") {
            sourceOf(file).use { session.edit(DocumentEdit.InsertPages(it, looks.size, before = PLACE)) }
        }
        problems += differences(session, looks, PLACE, "inserted")
        if (lookOf(session, 0) != own) problems += "the document's own page looks different"
        val _ = session.undo()
        if (session.pageCount != PagesDocument.WORDS.size) problems += "${session.pageCount} pages once taken back"
        val _ = session.redo()
        problems += differences(session, looks, PLACE, "made again")
        if (fields() != before) problems += "the document's own fields changed"
        CorpusForms.save(session, File(written, "$INSERTED/$path"))
        problems += differences(session, looks, PLACE, "saved")
        val rest = PagesDocument.WORDS.size - PLACE
        describe("$INSERTED/$path", session.pageCount, List(PLACE) { -1 } + looks.map { it.first } + List(rest) { -1 })
        return problems
    }

    private suspend fun timed(what: String, block: suspend () -> Unit) {
        val took = measureTime { block() }
        if (took > slowest.first) slowest = took to what
    }

    private suspend fun differences(session: DocumentSession, looks: List<Pair<Int, Look>>, first: Int, whenever: String): List<String> =
        looks.withIndex().mapNotNull { (index, entry) ->
            val (page, look) = entry
            val now = lookOf(session, first + index)
            when {
                now == null -> "page ${page + 1} cannot be drawn once $whenever"
                now.text != look.text -> "page ${page + 1} reads differently once $whenever"
                now != look && look.pixels.isNotEmpty() -> "page ${page + 1} looks different once $whenever"
                else -> null
            }
        }

    /** What the host is to find in the file [path]: for each page, the page of the original it was, or -1. */
    private fun describe(path: String, count: Int, origins: List<Int>) {
        val described = JSONObject().put("pages", count).put("origins", JSONArray(origins))
        File(written, path.removeSuffix(".pdf") + ".json").writeText(described.toString())
    }

    private suspend fun lookOf(session: DocumentSession, page: Int): Look? = try {
        val size = session.pageSize(PageIndex(page))
        val zoom = minOf(1f, MAX_SIDE / maxOf(size.width, size.height))
        val text = session.text(PageIndex(page))
        session.render(RenderRequest.wholePage(PageIndex(page), size, zoom)).use { Look(it.width, it.bytes().asList(), text) }
    } catch (expected: DocumentDamagedException) {
        null
    }

    private data class Look(val width: Int, val pixels: List<Byte>, val text: String)

    private companion object {
        const val KNOWN_DIFFERENCES = "copied-known-differences.tsv"
        const val TAG = "CorpusForeignPagesTest"

        /** Where tools/corpus/check-copied.py finds the files. */
        const val FOR_HOST = "/data/local/tmp/papricot-copied"

        /** The folder of the documents the pages were put into. */
        const val INSERTED = "inserted"

        /** Where the pages go in the other document, and its page with fields. */
        const val PLACE = 3
        const val FIELDS = 1
        const val MAX_SIDE = 200f
        const val MIN_FILES = 3_000
        val MAX_STEP = 5.seconds
    }
}
