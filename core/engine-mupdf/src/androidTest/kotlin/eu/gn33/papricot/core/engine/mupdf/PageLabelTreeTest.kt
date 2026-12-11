// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.Document
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabelRange
import eu.gn33.papricot.core.model.PageLabelStyle
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.testing.engine.PageLabelsDocument
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.min

/**
 * The engine reads page labels from the file's number tree itself, without loading pages, so it must label pages
 * exactly as MuPDF does when it labels a loaded page (`Page.getLabel`), and must survive the trees hostile files have.
 */
@RunWith(AndroidJUnit4::class)
class PageLabelTreeTest {
    private val context = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun labelsPagesAsMuPdfDoes() = runTest {
        val bytes = context.assets.open(PageLabelsDocument.ASSET).use { it.readBytes() }
        assertThat(muPdfLabels(bytes, PageLabelsDocument.LABELS.size)).containsExactlyElementsIn(PageLabelsDocument.LABELS).inOrder()
        assertThat(engineLabels(bytes)).containsExactlyElementsIn(PageLabelsDocument.LABELS).inOrder()
    }

    /**
     * Every corpus file qpdf finds valid and that mentions page labels, in this process; corpus files that only have
     * labels inside compressed object streams are not found by the quick scan, which is fine for a cross-check.
     */
    @Test
    fun labelsCorpusFilesAsMuPdfDoes() = runBlocking {
        val root = File(CORPUS_DIR)
        val expectationsFile = File(root, "expectations.json")
        if (!expectationsFile.canRead()) fail("No corpus at $CORPUS_DIR; run tools/corpus/push.sh first")
        val expectations = JSONObject(expectationsFile.readText()).getJSONObject("files")
        val differences = mutableListOf<String>()
        var checked = 0
        val candidates = expectations.keys().asSequence().sorted().filter { expectations.getJSONObject(it).getString("kind") == "valid" }
        for (path in candidates) {
            val bytes = File(root, path).readBytes()
            if (PAGE_LABELS_KEY in String(bytes, Charsets.ISO_8859_1)) {
                checked++
                differenceIn(path, bytes)?.let(differences::add)
            }
        }
        assertThat(checked).isAtLeast(MIN_CORPUS_FILES)
        assertThat(differences).isEmpty()
    }

    /** How MuPDF and the engine label the first pages of [bytes] differently, or null if they agree. */
    private suspend fun differenceIn(path: String, bytes: ByteArray): String? {
        val count = Document.openDocument(bytes, PDF_MAGIC).let { document ->
            try {
                min(document.countPages(), CHECKED_PAGES)
            } finally {
                document.destroy()
            }
        }
        val expected = muPdfLabels(bytes, count)
        val actual = engineLabels(bytes).take(count)
        return if (actual == expected) null else "$path: MuPDF $expected, engine $actual"
    }

    @Test
    fun aTreeThatRefersToItselfIsReadOnce() = runTest {
        val labels = labelsOf(
            """
            4 0 obj << /Kids [5 0 R 4 0 R] >> endobj
            5 0 obj << /Kids [4 0 R 5 0 R] /Nums [0 << /S /r >>] >> endobj
            """,
            pageLabels = "4 0 R",
        )
        assertThat(labels.ranges).containsExactly(PageLabelRange(PageIndex(0), PageLabelStyle.LowerRoman))
    }

    @Test
    fun entriesThatAreNotLabelsAreSkipped() = runTest {
        // A name as a key, a number as a label, a negative key, an unknown style, and an odd entry at the end.
        val labels = labelsOf(
            "",
            pageLabels = "<< /Nums [/One << /S /D >> 1 7 -1 << /S /R >> 1 << /S /Q /P (x) >> 2 << /S /a /St 0 >> 3] >>",
        )
        assertThat((0 until PAGES).map { labels.label(PageIndex(it)) }).containsExactly("1", "x", "a").inOrder()
    }

    @Test
    fun unsortedEntriesAreSorted() = runTest {
        val labels = labelsOf("", pageLabels = "<< /Nums [2 << /S /D >> 0 << /S /R >>] >>")
        assertThat((0 until PAGES).map { labels.label(PageIndex(it)) }).containsExactly("I", "II", "1").inOrder()
    }

    @Test
    fun aTreeTooDeepForAnyRealFileIsCutOff() = runTest {
        val depth = 40
        val nodes = (0 until depth).joinToString("\n") { level ->
            val number = 10 + level
            val node = if (level == depth - 1) "/Nums [0 << /S /r >>]" else "/Kids [${number + 1} 0 R]"
            "$number 0 obj << $node >> endobj"
        }
        assertThat(labelsOf(nodes, pageLabels = "10 0 R")).isEqualTo(PageLabels.numbers(PAGES))
    }

    @Test
    fun aDocumentWithBrokenLabelsIsNumbered() = runTest {
        // The label tree is a reference to an object the file does not have.
        assertThat(labelsOf("", pageLabels = "99 0 R")).isEqualTo(PageLabels.numbers(PAGES))
    }

    private suspend fun labelsOf(objects: String, pageLabels: String): PageLabels {
        val pages = (0 until PAGES).joinToString(" ") { "${20 + it} 0 R" }
        val pageObjects = (0 until PAGES).joinToString("\n") {
            "${20 + it} 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] >> endobj"
        }
        val pdf = """
            |%PDF-1.4
            |1 0 obj << /Type /Catalog /Pages 2 0 R /PageLabels $pageLabels >> endobj
            |2 0 obj << /Type /Pages /Kids [$pages] /Count $PAGES >> endobj
            |$pageObjects
            |${objects.trimIndent()}
            |trailer << /Root 1 0 R >>
            |%%EOF
        """.trimMargin()
        return MuPdfDocumentEngine().openOrFail(ByteArraySource("labels.pdf", pdf.encodeToByteArray())).use { it.pageLabels() }
    }

    private suspend fun engineLabels(bytes: ByteArray): List<String> =
        MuPdfDocumentEngine().openOrFail(ByteArraySource("labels.pdf", bytes)).use { session ->
            val labels = session.pageLabels()
            (0 until session.info.pageCount).map { labels.label(PageIndex(it)) }
        }

    /** The labels MuPDF gives the first [count] pages when it loads them; "?" for a page it cannot load. */
    private fun muPdfLabels(bytes: ByteArray, count: Int): List<String> {
        MuPdfDocumentEngine.loadNativeLibrary()
        val document = Document.openDocument(bytes, PDF_MAGIC)
        try {
            return (0 until count).map { index ->
                // MuPDF reports a page it cannot load as a RuntimeException.
                runCatching { document.loadPage(index) }.getOrNull()?.let { page ->
                    try {
                        page.label
                    } finally {
                        page.destroy()
                    }
                } ?: "?"
            }
        } finally {
            document.destroy()
        }
    }

    private companion object {
        const val PAGES = 3
        const val PDF_MAGIC = "application/pdf"
        const val CORPUS_DIR = "/data/local/tmp/papricot-corpus"
        const val CHECKED_PAGES = 64

        /** The corpus has about a hundred such files (counted on the host with grep). */
        const val MIN_CORPUS_FILES = 50
        const val PAGE_LABELS_KEY = "/PageLabels"
    }
}
