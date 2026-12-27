// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.TestPdf
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** What the app writes differently into a document made for archives, by its part (docs/adr/0081-pdf-a-after-changes.md). */
@RunWith(AndroidJUnit4::class)
class ArchiveDocumentsTest {
    @Test
    fun theLastPartHasItsDetailsInTheMetadataOnly() = runTest {
        for ((part, isInDictionary) in listOf("4" to false, "2" to true, null to true)) {
            opened(part) { session ->
                session.edit(DETAILS)
                assertThat(session.metadata().title).isEqualTo(TITLE)
                session.undo()
                assertThat(session.metadata().title).isNull()
                session.redo()
                val saved = written(session)
                assertWithMessage("/Title in PDF/A-$part").that("/Title" in saved).isEqualTo(isInDictionary)
                assertThat(saved).contains("$TITLE</rdf:li>")
            }
        }
    }

    @Test
    fun onlyTheFirstPartSaysWhichCharactersAFontHas() = runTest {
        for ((part, isListed) in listOf("1" to true, "2" to false, "10" to false, null to false)) {
            opened(part) { session ->
                val text = AnnotationContent(AnnotationKind.FreeText, Rect(10f, 10f, 90f, 30f), color = 0, text = "Émile שלום")
                session.edit(DocumentEdit.AddAnnotation(PageIndex(0), text))
                assertWithMessage("/CIDSet in PDF/A-$part").that("/CIDSet" in written(session)).isEqualTo(isListed)
            }
        }
    }

    private suspend fun opened(part: String?, block: suspend (DocumentSession) -> Unit) {
        val claim = if (part == null) "" else "<pdfaid:part>$part</pdfaid:part>"
        val packet = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">" +
            "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
            "<rdf:Description rdf:about=\"\" xmlns:pdfaid=\"http://www.aiim.org/pdfa/ns/id/\">$claim" +
            "</rdf:Description></rdf:RDF></x:xmpmeta>"
        val file = TestPdf.of(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /Metadata 4 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>",
                "<< /Type /Metadata /Subtype /XML /Length ${packet.length} >>\nstream\n$packet\nendstream",
            ),
        )
        MuPdfDocumentEngine().openOrFail(ByteArraySource("archive.pdf", file)).use { block(it) }
    }

    private suspend fun written(session: DocumentSession): String {
        val file = File.createTempFile("archive", ".pdf", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            val access = RandomAccessFile(file, "rw")
            val _ = session.save(FileDescriptorFile(file.name, access.fd, access))
            return file.readText(Charsets.ISO_8859_1)
        } finally {
            file.delete()
        }
    }

    private companion object {
        const val TITLE = "Annual report"
        val DETAILS = DocumentEdit.SetDetails(TITLE, "", "", "")
    }
}
