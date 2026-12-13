// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenFailure
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.min
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Every file of the public test corpus (tools/corpus) goes through the isolated engine the way the app opens files,
 * and must behave the way qpdf, an independent PDF implementation, says it should:
 * - files qpdf finds valid open with the same page count and their first page renders;
 * - files qpdf says need a password make the engine ask for one;
 * - page labels are read from every file that opens, without an error: broken labels only leave pages numbered;
 * - the text of page 1 is read, in the order of its structure tree where it has one, without a crash or a hang;
 * - files qpdf finds valid are not reported as repaired, and files damaged in well-understood ways ([DAMAGED]) are;
 * - no file, however broken, crashes or hangs the engine.
 *
 * Explained differences are listed in assets/corpus-known-differences.tsv; any other difference fails the test, and so
 * does a listed difference that no longer happens, so the list stays true.
 * The corpus is pushed to the device by tools/corpus/push.sh (scripts/check-all.sh --device does it).
 */
@RunWith(AndroidJUnit4::class)
class CorpusEngineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun everyCorpusFileBehavesAsQpdfExpects() = runBlocking {
        val root = File(CORPUS_DIR)
        val expectationsFile = File(root, "expectations.json")
        if (!expectationsFile.canRead()) fail("No corpus at $CORPUS_DIR; run tools/corpus/push.sh first")
        val expectations = JSONObject(expectationsFile.readText()).getJSONObject("files")
        val paths = expectations.keys().asSequence().sorted().toList()
        val known = knownDifferences()

        val engine = RemoteDocumentEngine(instrumentation.targetContext)
        val found = sortedMapOf<String, String>()
        val started = System.nanoTime()
        try {
            paths.forEachIndexed { index, path ->
                val expectation = expectations.getJSONObject(path)
                checkedProblemWith(engine, File(root, path), expectation)?.let { found[path] = it }
                if ((index + 1) % PROGRESS_EVERY == 0) Log.i(TAG, "${index + 1} of ${paths.size} files, ${found.size} differences")
            }
        } finally {
            engine.close()
        }
        val seconds = (System.nanoTime() - started) / 1e9
        Log.i(TAG, "Checked ${paths.size} files in ${"%.0f".format(seconds)} s: ${found.size} differences, ${known.size} known")

        val unexpected = found.filter { (path, problem) -> known[path] != problem }
        val stale = known.filter { (path, problem) -> found[path] != problem }
        if (unexpected.isNotEmpty() || stale.isNotEmpty()) {
            val report = buildString {
                appendLine("${unexpected.size} unexpected and ${stale.size} stale differences in ${paths.size} corpus files.")
                unexpected.forEach { (path, problem) -> appendLine("NEW    $path\t$problem") }
                stale.forEach { (path, problem) -> appendLine("STALE  $path\t$problem (now: ${found[path] ?: "as expected"})") }
            }
            report.lines().forEach { Log.e(TAG, it) }
            fail(report)
        }
    }

    /**
     * [problemWith], where an argument or state error is a problem of the file rather than the end of the test: the
     * test only makes valid calls, so such an error means the engine blamed the caller for something in the file.
     */
    private suspend fun checkedProblemWith(engine: RemoteDocumentEngine, file: File, expectation: JSONObject): String? = try {
        problemWith(engine, file, expectation)
    } catch (e: IllegalArgumentException) {
        "valid call rejected: ${e.message}"
    } catch (e: IllegalStateException) {
        "valid call rejected: ${e.message}"
    }

    /** What is wrong with how the engine handled [file], or null if it behaved as expected. */
    private suspend fun problemWith(engine: RemoteDocumentEngine, file: File, expectation: JSONObject): String? {
        val kind = expectation.getString("kind")
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
            val result = withinBudget(engine) { engine.open(source) } ?: return "engine hang while opening"
            if (result is OpenResult.Opened) {
                result.session.use { session ->
                    renderProblem(engine, session, kind)
                        ?: pageCountProblem(session, kind, expectation)
                        ?: repairProblem(session, kind, file)
                        ?: pageSizesProblem(engine, session)
                        ?: pageLabelsProblem(engine, session)
                        ?: textProblem(engine, session)
                        ?: annotationsProblem(engine, session)
                }
            } else {
                refusalProblem(result, kind)
            }
        }
    }

    /** Whether the engine was right not to open the file. */
    private fun refusalProblem(result: OpenResult, kind: String): String? = when (result) {
        OpenResult.PasswordRequired -> if (kind == "password") null else "asks for a password; qpdf needs none"
        OpenResult.IncorrectPassword -> "reports a wrong password although none was given"
        is OpenResult.Failed -> when (result.reason) {
            OpenFailure.EngineDied -> "engine crash while opening"
            OpenFailure.ReadError -> "read error"
            OpenFailure.Unreadable -> if (kind == "valid" || kind == "password") "unreadable; qpdf reads it" else null
        }
        is OpenResult.Opened -> error("opened files are checked by problemWith")
    }

    private fun pageCountProblem(session: DocumentSession, kind: String, expectation: JSONObject): String? = when {
        kind == "password" -> "opens without a password; qpdf says one is needed"
        kind == "valid" && session.info.pageCount != expectation.getInt("pages") ->
            "${session.info.pageCount} pages; qpdf counts ${expectation.getInt("pages")}"
        else -> null
    }

    /** The reader is told about a repair, so it must not be claimed of a healthy file, nor missed on a damaged one. */
    private fun repairProblem(session: DocumentSession, kind: String, file: File): String? = when {
        kind == "valid" && session.info.repaired -> "repaired; qpdf finds it valid"
        file.toRelativeString(File(CORPUS_DIR)) in DAMAGED && !session.info.repaired -> "damaged, but not reported as repaired"
        else -> null
    }

    /** Renders page 1 about [THUMBNAIL_WIDTH] pixels wide; a damaged page is only a problem in a file qpdf finds valid. */
    private suspend fun renderProblem(engine: RemoteDocumentEngine, session: DocumentSession, kind: String): String? = try {
        val rendered = withinBudget(engine) {
            val size = session.pageSize(FIRST_PAGE)
            val zoom = min(THUMBNAIL_WIDTH / size.width, RenderRequest.MAX_ZOOM)
            session.render(RenderRequest.wholePage(FIRST_PAGE, size, zoom)).close()
        }
        if (rendered == null) "engine hang while rendering page 1" else null
    } catch (expected: DocumentDamagedException) {
        if (kind == "valid") "page 1 cannot be rendered; qpdf finds the file valid" else null
    } catch (expected: EngineDiedException) {
        "engine crash while rendering page 1"
    }

    /** Labels are a convenience: whatever the file holds, reading them must neither fail nor take long. */
    private suspend fun pageLabelsProblem(engine: RemoteDocumentEngine, session: DocumentSession): String? = try {
        if (withinBudget(engine) { session.pageLabels() } == null) "engine hang while reading page labels" else null
    } catch (expected: DocumentDamagedException) {
        "page labels reported as damage"
    } catch (expected: EngineDiedException) {
        "engine crash while reading page labels"
    }

    /** Screen readers and selection read the text of the pages on screen (ADR 0023, ADR 0024); damage ends only that. */
    private suspend fun textProblem(engine: RemoteDocumentEngine, session: DocumentSession): String? = try {
        if (withinBudget(engine) { session.textLayout(FIRST_PAGE) } == null) "engine hang while reading the text of page 1" else null
    } catch (expected: DocumentDamagedException) {
        null
    } catch (expected: EngineDiedException) {
        "engine crash while reading the text of page 1"
    }

    /** The annotations of the first [ANNOTATED_PAGES] pages, read as the annotation list does (ADR 0035); damage ends only a page. */
    private suspend fun annotationsProblem(engine: RemoteDocumentEngine, session: DocumentSession): String? {
        for (index in 0 until min(session.info.pageCount, ANNOTATED_PAGES)) {
            try {
                if (withinBudget(engine) { session.annotations(PageIndex(index)) } == null) {
                    return "engine hang while reading the annotations of page ${index + 1}"
                }
            } catch (expected: DocumentDamagedException) {
                // A damaged page has no annotations to read.
            } catch (expected: EngineDiedException) {
                return "engine crash while reading the annotations of page ${index + 1}"
            }
        }
        return null
    }

    /**
     * The viewer lays documents out from pageSizes, so it must agree with pageSize for the first [SIZED_PAGES] pages:
     * the same size, or null exactly where pageSize reports damage.
     */
    private suspend fun pageSizesProblem(engine: RemoteDocumentEngine, session: DocumentSession): String? {
        val count = min(session.info.pageCount, SIZED_PAGES)
        val problem = withinBudget(engine) {
            val batch = session.pageSizes(FIRST_PAGE, count)
            (0 until count).firstNotNullOfOrNull { index ->
                val single = try {
                    session.pageSize(PageIndex(index))
                } catch (expected: DocumentDamagedException) {
                    null
                }
                if (batch[index] == single) null else "page ${index + 1} is ${batch[index]} in pageSizes, $single alone"
            }.orEmpty()
        }
        return when (problem) {
            null -> "engine hang while reading page sizes"
            "" -> null
            else -> problem
        }
    }

    /**
     * Runs [block], giving up after [budget] of real time. A stuck engine call cannot always be cancelled (opening is
     * not interruptible), so on timeout the engine is crashed on purpose, which ends the call; the next open starts a
     * new engine. Returns null on timeout.
     */
    private suspend fun <T> withinBudget(
        engine: RemoteDocumentEngine,
        budget: Duration = BUDGET,
        block: suspend CoroutineScope.() -> T,
    ): T? = runBlocking(Dispatchers.IO) {
        val work = async(block = block)
        val result = withTimeoutOrNull(budget) { work.await() }
        if (result == null) {
            engine.crashEngineForTesting()
            work.join()
        }
        result
    }

    /** `path<TAB>problem<TAB>reason` lines; `#` starts a comment. */
    private fun knownDifferences(): Map<String, String> = instrumentation.context.assets.open(KNOWN_DIFFERENCES).bufferedReader()
        .readLines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .associate { line ->
            val fields = line.split('\t')
            require(fields.size == 3) { "Known difference needs path, problem and reason: $line" }
            fields[0] to fields[1]
        }

    private companion object {
        const val TAG = "CorpusEngineTest"
        const val CORPUS_DIR = "/data/local/tmp/papricot-corpus"
        const val KNOWN_DIFFERENCES = "corpus-known-differences.tsv"
        const val PROGRESS_EVERY = 500

        /** Files whose cross-reference data is missing, wrong or unreadable, which every reader must rebuild. */
        val DAMAGED = setOf(
            "pdfium/empty_xref.pdf",
            "pdfium/parser_rebuildxref_correct.pdf",
            "pdfium/trailer_unterminated.pdf",
            "qpdf/qpdf/bad-xref.pdf",
            "qpdf/qpdf/dangling-bad-xref.pdf",
            "qpdf/qpdf/recover-xref-stream.pdf",
        )
        const val THUMBNAIL_WIDTH = 256f
        const val SIZED_PAGES = 64

        /** Pages whose annotations are read: those of a commented document are mostly near its start. */
        const val ANNOTATED_PAGES = 10

        val BUDGET = 30.seconds
        val FIRST_PAGE = PageIndex(0)
    }
}
