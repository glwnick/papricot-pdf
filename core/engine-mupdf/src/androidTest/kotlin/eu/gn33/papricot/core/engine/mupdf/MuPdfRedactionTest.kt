// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.PDFDocument
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.RedactDocument
import eu.gn33.papricot.core.testing.engine.RedactionContract
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** The contract for redacting against MuPDF running in the test process. */
@RunWith(AndroidJUnit4::class)
class MuPdfRedactionTest : RedactionContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context

    override fun createEngine(): DocumentEngine = MuPdfDocumentEngine()

    override fun smokeSource(): DocumentSource = context.assetSource(SmokeDocument.ASSET)

    override fun redactSource(): DocumentSource = context.assetSource(RedactDocument.ASSET)

    override fun scratchDirectory(): File = instrumentation.targetContext.cacheDir

    /** Also not in one that only something nobody reads refers to, as a save keeps those. */
    @Test
    fun noObjectOfTheSavedFileHoldsWhatWasMarked() = runBlocking<Unit> {
        assertHoldsNothingMarked { target ->
            MuPdfDocumentEngine().openOrFail(redactSource()).use { session ->
                val _ = session.edit(DocumentEdit.ApplyRedactions(titles = true))
                val _ = session.save(target)
            }
        }
    }

    /** What is drawn beside the page is not seen, but other programs find it. */
    @Test
    fun aWholePageGoesWithWhatIsDrawnBesideIt() = runBlocking<Unit> {
        val original = File.createTempFile("beside-", ".pdf", instrumentation.targetContext.cacheDir)
        try {
            original.writeBytes(textBesideThePage())
            assertHoldsNothingMarked { target ->
                val access = RandomAccessFile(original, "r")
                MuPdfDocumentEngine().openOrFail(FileDescriptorSource(original.name, access.fd, access)).use { session ->
                    val _ = session.edit(DocumentEdit.MarkForRedaction(listOf(DocumentEdit.RedactionArea(PageIndex(0)))))
                    val _ = session.edit(DocumentEdit.ApplyRedactions())
                    val _ = session.save(target)
                }
            }
        } finally {
            val _ = original.delete()
        }
    }

    /** Has [write] write a file, and looks into every object of it. */
    private suspend fun assertHoldsNothingMarked(write: suspend (FileDescriptorFile) -> Unit) {
        val file = File.createTempFile("redacted-", ".pdf", instrumentation.targetContext.cacheDir)
        try {
            val access = RandomAccessFile(file, "rw")
            write(FileDescriptorFile(file.name, access.fd, access))
            for ((name, content) in objectsOf(file)) assertWithMessage(name).that(content).doesNotContain(RedactDocument.MARK)
        } finally {
            val _ = file.delete()
        }
    }

    /** Every object of [file] and what its stream holds, by number. */
    private fun objectsOf(file: File): Map<String, String> {
        val document = PDFDocument.openDocument(file.absolutePath) as PDFDocument
        try {
            return buildMap {
                for (number in 1 until document.countObjects()) {
                    val one = document.newIndirect(number, 0)
                    put("object $number", one.resolve().toString(true).orEmpty())
                    if (one.isStream) put("stream $number", one.readStream().toString(Charsets.ISO_8859_1))
                }
            }
        } finally {
            document.destroy()
        }
    }

    /** A page turned to the right, cut to its middle, with the marked word on it, on the part cut off and beside the paper. */
    private fun textBesideThePage(): ByteArray {
        val words = listOf(120 to 150, 5 to 20, -400 to 150).joinToString("\n") { (x, y) ->
            "BT /F 10 Tf 1 0 0 1 $x $y Tm (${RedactDocument.MARK}-text) Tj ET"
        }
        return listOf(
            "%PDF-1.7",
            "1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj",
            "2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj",
            "3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 400 300] /CropBox [100 100 300 200] /Rotate 90 " +
                "/Contents 4 0 R /Resources << /Font << /F 5 0 R >> >> >> endobj",
            "4 0 obj << /Length ${words.length} >> stream\n$words\nendstream endobj",
            "5 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj",
            "trailer << /Root 1 0 R >>\n%%EOF\n",
        ).joinToString("\n").encodeToByteArray()
    }
}
