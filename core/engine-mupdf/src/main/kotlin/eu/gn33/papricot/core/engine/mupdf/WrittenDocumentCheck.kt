// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.api.DocumentEditing
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.Annotation
import java.io.IOException

/**
 * Checks what [DocumentWriter] wrote by opening it as MuPDF opens any file (docs/adr/0036-saving.md).
 * Only used under the session's document lock.
 */
internal object WrittenDocumentCheck {
    /**
     * Opens what [target] holds, as [password] allows, and checks it against [document]: it needs no repair, has the
     * same number of pages, the same ones in the same order if [pagesChanged], and on each of [editedPages] the same
     * annotations. Returns the opened document, or throws
     * [IOException] if it does not pass.
     */
    fun reopen(
        target: WritableDocumentFile,
        password: DocumentPassword?,
        document: PDFDocument,
        editedPages: Set<Int>,
        pagesChanged: Boolean = false,
    ): PDFDocument {
        val opened = open(target)
        val problem = try {
            problemWith(opened, password, document, editedPages)
                ?: "The written document has its pages in another order".takeIf { pagesChanged && pagesOf(document) != pagesOf(opened) }
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            opened.destroy()
            throw IOException("The written document cannot be read", e)
        }
        if (problem != null) {
            opened.destroy()
            throw IOException(problem)
        }
        return opened as PDFDocument
    }

    /** Opens what [target] holds, which was written without a password, and throws [IOException] unless it has [count] pages in order. */
    fun requirePages(target: WritableDocumentFile, count: Int) {
        val opened = open(target)
        try {
            val isWhole = opened is PDFDocument && !opened.needsPassword() && !opened.wasRepaired() && pagesOf(opened).size == count
            if (!isWhole) throw IOException("The written document does not have its pages")
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            throw IOException("The written document cannot be read", e)
        } finally {
            opened.destroy()
        }
    }

    private fun open(target: WritableDocumentFile): Document = try {
        Document.openDocument(SourceInputStream(target), PDF_MAGIC)
    } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
        throw IOException("The written document does not open", e)
    }

    /** Why [opened] does not pass, or null if it does. */
    private fun problemWith(opened: Document, password: DocumentPassword?, document: PDFDocument, editedPages: Set<Int>): String? {
        val written = opened as? PDFDocument ?: return "The written document is not a PDF"
        return when {
            written.needsPassword() && (password == null || !written.authenticatePassword(password.value)) ->
                "The written document does not take the password"
            written.wasRepaired() -> "The written document needed repair"
            written.countPages() != document.countPages() -> "The written document has other pages"
            else -> editedPages.sorted()
                .firstOrNull { page -> !sameAnnotations(annotationsOf(document, page), annotationsOf(written, page)) }
                ?.let { page -> "The written document lost edits on page ${page + 1}" }
        }
    }

    private fun pagesOf(document: Document): List<Int> = PageTree(document as PDFDocument).use { it.numbers }

    private fun annotationsOf(document: PDFDocument, page: Int): List<Annotation> {
        val loaded = document.loadPage(page)
        try {
            return (loaded as? PDFPage)?.let { PageAnnotations(it).read(DocumentEditing.MAX_ANNOTATIONS) }.orEmpty()
        } finally {
            loaded.destroy()
        }
    }

    private fun sameAnnotations(expected: List<Annotation>, written: List<Annotation>): Boolean =
        expected.size == written.size && expected.indices.all { i ->
            expected[i].id == written[i].id && WrittenAnnotations.alike(expected[i].content, written[i].content)
        }
}
