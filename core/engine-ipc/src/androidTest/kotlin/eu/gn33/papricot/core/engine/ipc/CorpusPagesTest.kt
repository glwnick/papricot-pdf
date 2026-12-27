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
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageOrder
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.testing.engine.bytes
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/**
 * Changes the pages of every corpus file in each way there is (docs/adr/0064-page-changes.md): each page must look as before,
 * wherever it goes, after the edits, after taking them back, and in the saved file, which tools/corpus/check-pages.py checks
 * with qpdf and Poppler.
 */
@RunWith(AndroidJUnit4::class)
class CorpusPagesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val written = CorpusForms.results("pages")
    private var slowest: Pair<Duration, String> = Duration.ZERO to ""

    @Test
    fun everyPageLooksTheSameWhereverItGoes() = runBlocking {
        val only = InstrumentationRegistry.getArguments().getString("files")?.let(::Regex)
        val engine = RemoteDocumentEngine(instrumentation.targetContext)
        val problems = mutableListOf<String>()
        val refused = mutableSetOf<String>()
        var changed = 0
        val files = CorpusForms.files().filterKeys { only == null || only.containsMatchIn(it) }
        try {
            for ((path, file) in files) {
                try {
                    withDocument(engine, file) { problemsOf(path, it) }?.let { found ->
                        changed++
                        problems += found.map { "$path: $it" }
                    }
                } catch (expected: DocumentDamagedException) {
                    refused += path
                    File(written, path).delete()
                } catch (@Suppress("SwallowedException") died: EngineDiedException) {
                    problems += "$path: the engine stopped"
                }
            }
        } finally {
            engine.close()
        }
        CorpusForms.handToHost(written, FOR_HOST)
        Log.i(TAG, "Changed the pages of $changed files; the slowest edit took ${slowest.first}: ${slowest.second}")
        problems.forEach { Log.e(TAG, it) }
        assertThat(problems).isEmpty()
        assertThat(refused).containsExactlyElementsIn(DAMAGED.filter { it in files })
        assertThat(slowest.first).isLessThan(MAX_EDIT)
        if (only == null) assertThat(changed).isAtLeast(MIN_FILES)
    }

    private suspend fun <T> withDocument(engine: RemoteDocumentEngine, file: File, block: suspend (DocumentSession) -> T): T? {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
            (engine.open(source) as? OpenResult.Opened)?.session?.use { block(it) }
        }
    }

    /** Makes the edits in the document [path], open in [session], takes them back, makes them again and saves. */
    private suspend fun problemsOf(path: String, session: DocumentSession): List<String> {
        val count = session.pageCount
        if (count == 0) return emptyList()
        // Pages that cannot be drawn are left out: they cannot be compared.
        val looks = listOf(0, count / 2, count - 1).distinct().mapNotNull { page -> lookOf(session, page)?.let { page to it } }.toMap()
        val problems = mutableListOf<String>()
        var order = PageOrder.unchanged(count)
        val edits = editsOf(count)
        for (edit in edits) {
            val (result, took) = measureTimedValue { session.edit(edit) }
            if (took > slowest.first) slowest = took to "$path: $edit"
            val change = checkNotNull(result.pages) { "$edit changed no page" }
            order = followed(order, change.order)
            if (session.pageCount != order.pageCount) problems += "$edit left ${session.pageCount} pages, not ${order.pageCount}"
        }
        problems += moved(session, looks, order, "changed")
        repeat(edits.size) { val _ = session.undo() }
        problems += moved(session, looks, PageOrder.unchanged(count), "taken back")
        repeat(edits.size) { val _ = session.redo() }
        CorpusForms.save(session, File(written, path))
        problems += moved(session, looks, order, "saved")
        describe(path, order)
        return problems
    }

    /**
     * A copy of the first page after it, the last page moved to the front and turned, an empty page at the end, and the
     * first page, now second, deleted, whose copy stays.
     */
    private fun editsOf(count: Int): List<DocumentEdit.PagesEdit> = listOf(
        DocumentEdit.DuplicatePages(listOf(PageIndex(0))),
        DocumentEdit.MovePages(listOf(PageIndex(count)), before = 0),
        DocumentEdit.RotatePages(listOf(PageIndex(0)), quarterTurns = 1),
        DocumentEdit.InsertBlankPage(before = count + 1, PageSize(300f, 200f)),
        DocumentEdit.DeletePages(listOf(PageIndex(1))),
    )

    /** Where the pages of a document changed by [before] are after [then] too. */
    private fun followed(before: PageOrder, then: PageOrder): PageOrder {
        val origins = (0 until then.pageCount).map { page ->
            then.originOf(PageIndex(page))?.let(before::originOf)?.value ?: PageOrder.NEW
        }
        return PageOrder.of(origins.toIntArray(), before.previousCount)
    }

    /** The pages of [looks] that look different where [order] says they are; the first, once turned, only has the size. */
    private suspend fun moved(session: DocumentSession, looks: Map<Int, Look>, order: PageOrder, whenever: String): List<String> =
        looks.mapNotNull { (page, look) ->
            val place = order.placeOf(PageIndex(page))?.value ?: return@mapNotNull null
            val now = lookOf(session, place)
            val isTurned = !order.isUnchanged && place == 0
            when {
                now == null -> "page ${page + 1}, now ${place + 1}, cannot be drawn once $whenever"
                isTurned ->
                    "page ${page + 1} was not turned once $whenever".takeIf { now.width != look.height || now.height != look.width }
                now.pixels.contentEquals(look.pixels) -> null
                else -> "page ${page + 1}, now ${place + 1}, looks different once $whenever"
            }
        }

    /** What the host is to find: for each page of the saved file, the page of the original it was, or -1. */
    private fun describe(path: String, order: PageOrder) {
        val described = JSONObject().put("pages", order.pageCount).put("origins", JSONArray(order.toIntArray().take(MAX_DESCRIBED)))
        File(written, path.removeSuffix(".pdf") + ".json").writeText(described.toString())
    }

    private suspend fun lookOf(session: DocumentSession, page: Int): Look? = try {
        val size = session.pageSize(PageIndex(page))
        val zoom = minOf(1f, MAX_SIDE / maxOf(size.width, size.height))
        session.render(RenderRequest.wholePage(PageIndex(page), size, zoom)).use { Look(it.width, it.height, it.bytes()) }
    } catch (expected: DocumentDamagedException) {
        null
    }

    private class Look(val width: Int, val height: Int, val pixels: ByteArray)

    private companion object {
        const val TAG = "CorpusPagesTest"

        /** Where tools/corpus/check-pages.py finds the saved files. */
        const val FOR_HOST = "/data/local/tmp/papricot-pages"
        const val MAX_SIDE = 200f
        const val MAX_DESCRIBED = 20
        const val MIN_FILES = 3_000
        val MAX_EDIT = 5.seconds

        /**
         * Files whose page tree counts pages it does not have, or goes round in a loop, and one with a page MuPDF cannot read, which
         * writing the file would lose: their pages stay as they are.
         */
        val DAMAGED = setOf(
            "pdfium/bug_216.pdf",
            "pdfium/bug_544880.pdf",
            "pdfium/bug_680376.pdf",
            "pdfium/document_aactions.pdf",
            "pdfium/named_dests_old_style.pdf",
            "pdfium/unsupported_feature.pdf",
            "qpdf/qpdf/deep-pages.pdf",
            "qpdf/qpdf/pages-loop.pdf",
            "qpdf/qpdf/xref-compressed-in-compressed.pdf",
        )
    }
}
