// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.testing.engine.openOrFail
import java.io.File
import java.io.RandomAccessFile

/** The file [pdf] is once [edit] is made and saved. */
internal suspend fun savedAfter(pdf: ByteArray, edit: suspend (DocumentSession) -> Unit): SavedForm {
    val file = File.createTempFile("whole-form", ".pdf", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
    try {
        MuPdfDocumentEngine().openOrFail(ByteArraySource("form.pdf", pdf)).use { session ->
            edit(session)
            val access = RandomAccessFile(file, "rw")
            session.save(FileDescriptorFile(file.name, access.fd, access))
        }
        return SavedForm(file.readBytes())
    } finally {
        file.delete()
    }
}

/** A saved file, read with MuPDF itself. */
internal class SavedForm(private val bytes: ByteArray) {
    private fun <T> read(block: (PDFDocument) -> T): T {
        val document = Document.openDocument(bytes, "application/pdf") as PDFDocument
        try {
            return block(document)
        } finally {
            document.destroy()
        }
    }

    private fun <T> readForm(block: (PDFObject) -> T): T = read { block(it.trailer.get("Root").get("AcroForm")) }

    fun catalog(): String = read { it.trailer.get("Root").toString(true, true) }

    /** The annotations of the first page, printed. */
    fun pages(): String = read { document ->
        document.findPage(
            0
        ).get("Annots").all().joinToString { it.resolve().toString(true, true) }
    }

    /** The names of what the first page draws. */
    fun drawings(): List<String> = read { document -> document.findPage(0).get("Resources").get("XObject").keys() }

    /** Every field and widget with a name, printed, by name. */
    fun fields(): Map<String, String> = readForm { form ->
        fun under(fields: PDFObject): List<PDFObject> = fields.all().flatMap { listOf(it) + under(it.get("Kids")) }
        under(
            form.get("Fields")
        ).filter { it.get("T").isString }.associate { it.get("T").asString() to it.resolve().toString(true, true) }
    }

    fun formKeys(): List<String> = readForm { form -> form.keys() }

    /** The names of the form's top fields, its keys, and the numbers of the fields calculated. */
    fun form(): Map<String, List<String>> = readForm { form ->
        mapOf(
            "names" to form.get("Fields").all().map { it.get("T").asString() },
            "keys" to form.keys(),
            "calculated" to form.get("CO").all().map { "${it.asIndirect()}" },
        )
    }

    fun appearanceOf(number: Int): String =
        read { it.newIndirect(number, 0).get("AP").get("N").readStream().toString(Charsets.ISO_8859_1) }

    private fun PDFObject.keys(): List<String> = iterator().asSequence().map { it.asName() }.toList()

    private fun PDFObject.all(): List<PDFObject> = if (isArray) (0 until size()).map { get(it) } else emptyList()
}
