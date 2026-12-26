// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import eu.gn33.papricot.core.testing.storage.MemoryFolders
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/** Writing pages into files of their own (docs/adr/0069-extracting-and-splitting.md): what is there after, and what is said. */
@RunWith(AndroidJUnit4::class)
class PageExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private val files = MemoryFiles(File(context.cacheDir, "page-export-test"))

    // Pages are told apart by their width.
    private val document = FakeDocument(List(PAGES) { FakePage(size = PageSize(FIRST_WIDTH + it, HEIGHT)) })
    private val session: DocumentSession = open(document.asSource())
    private val changes = DocumentChanges(session, { }, files, REPORT, Dispatchers.IO)
    private val scope = CoroutineScope(Dispatchers.Main)

    @After
    fun close() {
        scope.cancel()
        changes.close()
        session.close()
        assertThat(files.directory.list().orEmpty()).isEmpty()
        files.directory.deleteRecursively()
        engine.assertNoLeaks()
    }

    private fun open(source: DocumentSource) =
        runBlocking { (engine.open(source) as OpenResult.Opened).session }

    private fun export(refused: String? = null) =
        PageExport(changes, toolsOf(files, MemoryFolders(files, refused)), scope) { throw AssertionError("The engine did not stop") }

    /** Runs [start] and waits for what came of it. */
    private fun PageExport.resultOf(start: PageExport.() -> Unit): ExportResult = runBlocking {
        withContext(Dispatchers.Main) { start() }
        result()
    }

    private suspend fun PageExport.result(): ExportResult = withContext(Dispatchers.Main) {
        while (progress != null) delay(5)
        checkNotNull(result)
    }

    /** Which pages of the document are in the file at [address]. */
    private fun pagesOf(address: String): List<Int> =
        open(ByteArraySource(address, files.documents.getValue(address))).use { written ->
            runBlocking { List(written.pageCount) { (written.pageSize(PageIndex(it)).width - FIRST_WIDTH).toInt() } }
        }

    private fun parts(vararg pages: List<Int>) = pages.map { DocumentPart(it) }

    @Test
    fun eachPartIsAFileAndNothingThereIsWrittenOver() {
        files.documents["folder/a.pdf"] = THEIRS
        val result = export().resultOf { split(parts(listOf(0, 1), listOf(4, 2)), listOf("a.pdf", "b.pdf"), "folder") }
        assertThat(result).isEqualTo(ExportResult(2, 2))
        assertThat(files.documents.keys).containsExactly("folder/a.pdf", "folder/a (1).pdf", "folder/b.pdf")
        assertThat(files.documents["folder/a.pdf"]).isEqualTo(THEIRS)
        assertThat(pagesOf("folder/a (1).pdf")).containsExactly(0, 1).inOrder()
        assertThat(pagesOf("folder/b.pdf")).containsExactly(4, 2).inOrder()
        assertThat(changes.hasUnsavedChanges).isFalse()
    }

    @Test
    fun pagesAreWrittenAsTheReaderSeesThem() {
        runBlocking { changes.edit(DocumentEdit.DeletePages(listOf(PageIndex(0)))) }
        files.documents["new"] = ByteArray(0)
        assertThat(export().resultOf { extract(listOf(0), "new") }).isEqualTo(ExportResult(1, 1))
        assertThat(pagesOf("new")).containsExactly(1)
    }

    @Test
    fun aFolderThatFailsHalfWayKeepsWhatIsWholeAndSaysHowMuch() {
        val names = listOf("a.pdf", "b.pdf", "c.pdf")
        val thirdIsRefused = export(refused = "c.pdf").resultOf { split(parts(listOf(0), listOf(1), listOf(2)), names, "folder") }
        assertThat(thirdIsRefused).isEqualTo(ExportResult(2, 3, ExportProblem.NotWritten))
        assertThat(files.documents.keys).containsExactly("folder/a.pdf", "folder/b.pdf")

        // The file is made, and the storage is full while it is written.
        files.documents.clear()
        files.beforeCopy = { if (it.endsWith("b.pdf")) throw IOException("Full") }
        val secondFails = export().resultOf { split(parts(listOf(0), listOf(1), listOf(2)), names, "folder") }
        assertThat(secondFails).isEqualTo(ExportResult(1, 3, ExportProblem.NotWritten))
        assertThat(files.documents.keys).containsExactly("folder/a.pdf")
    }

    @Test
    fun stoppedItKeepsWhatIsWhole() = runBlocking<Unit> {
        val reached = CompletableDeferred<Unit>()
        files.beforeCopy = {
            if (it.endsWith("b.pdf")) {
                reached.complete(Unit)
                awaitCancellation()
            }
        }
        val export = export()
        withContext(Dispatchers.Main) { export.split(parts(listOf(0), listOf(1)), listOf("a.pdf", "b.pdf"), "folder") }
        reached.await()
        withContext(Dispatchers.Main) {
            assertThat(export.progress).isEqualTo(ExportProgress(1, 2))
            export.stop()
        }
        val result = export.result()
        assertThat(result).isEqualTo(ExportResult(1, 2))
        assertThat(result.wasStopped).isTrue()
        assertThat(files.documents.keys).containsExactly("folder/a.pdf")
    }

    @Test
    fun aDocumentClosedMeanwhileStopsItAndPagesNotKnownWriteNothing() = runBlocking<Unit> {
        val held = CompletableDeferred<Unit>()
        files.beforeCopy = {
            held.await()
            session.close()
        }
        val export = export()
        withContext(Dispatchers.Main) { export.split(parts(listOf(0), listOf(1)), listOf("a.pdf", "b.pdf"), "folder") }
        held.complete(Unit)
        assertThat(export.result()).isEqualTo(ExportResult(1, 2))
        assertThat(files.documents.keys).containsExactly("folder/a.pdf")

        files.beforeCopy = {}
        files.documents["new"] = ByteArray(0)
        assertThat(export().resultOf { extract(emptyList(), "new") }).isEqualTo(ExportResult(0, 1, ExportProblem.PagesLost))
        assertThat(files.documents).doesNotContainKey("new")
    }

    @Test
    fun aNewFileGoesWhenThereIsNoRoomForItsPages() {
        files.failNewFiles = true
        val result = export().resultOf { split(parts(listOf(0)), listOf("a.pdf"), "folder") }
        assertThat(result).isEqualTo(ExportResult(0, 1, ExportProblem.NotWritten))
        assertThat(files.documents).isEmpty()
    }

    @Test
    fun aFileOfTheReadersIsNeverDeletedNorTheDocumentsOwnWrittenOver() {
        files.documents[REPORT] = THEIRS
        files.documents["elsewhere"] = THEIRS
        runBlocking { changes.learnFile() }
        // The same file may come under another address.
        for (own in listOf(REPORT, "elsewhere")) {
            assertThat(export().resultOf { extract(listOf(0), own) }).isEqualTo(ExportResult(0, 1, ExportProblem.OwnFile))
            assertThat(files.documents[own]).isEqualTo(THEIRS)
        }

        val other = byteArrayOf(9, 9)
        files.documents["other"] = other
        files.failWrites = true
        assertThat(export().resultOf { extract(listOf(0), "other") }).isEqualTo(ExportResult(0, 1, ExportProblem.NotWritten))
        assertThat(files.documents["other"]).isEqualTo(other)
        files.documents["empty"] = ByteArray(0)
        assertThat(export().resultOf { extract(listOf(0), "empty") }.problem).isEqualTo(ExportProblem.NotWritten)
        assertThat(files.documents).doesNotContainKey("empty")

        // Chosen to be written over, it is.
        files.failWrites = false
        assertThat(export().resultOf { extract(listOf(3), "other") }).isEqualTo(ExportResult(1, 1))
        assertThat(pagesOf("other")).containsExactly(3)
    }

    private companion object {
        const val REPORT = "report"
        const val PAGES = 5
        const val FIRST_WIDTH = 100f
        const val HEIGHT = 300f
        val THEIRS = byteArrayOf(1, 2, 3)
    }
}
