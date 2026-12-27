// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.WritableDocumentFile

/**
 * A document that is written for a printer (docs/adr/0028-print.md). [copy] is a document of its own, which changes for it, as
 * the one the reader has open must not. Only used under the session's document lock.
 */
internal class PrintedDocument(private val copy: PDFDocument) {
    private val pageCount = copy.countPages()

    /** Makes what is shown over the pages part of them, comments and files only with [annotations], and writes it all to [target]. */
    fun write(target: WritableDocumentFile, annotations: Boolean) {
        val _ = JournalSteps(copy).make("Print", page = null) {
            if (!annotations) HiddenAnnotations(copy, pageCount).remove(LEFT_OUT)
            flatten()
            JournalSteps.Step(emptyList())
        }
        // Written anew, so nothing of what was left out is in it.
        DocumentWriter.write(copy, target, "garbage=yes,encrypt=none")
        WrittenDocumentCheck.requirePages(target, pageCount)
    }

    private fun flatten() {
        val listing = (0 until pageCount).filter(copy::listsAnnotations)
        val pages = HashMap<Int, PDFPage>()
        val pageAt = { index: Int -> pages.getOrPut(index) { copy.loadPage(index) as PDFPage } }
        try {
            val _ = listing.inNestedOperations(copy) { index ->
                val page = pageAt(index)
                Flattening(copy, page, PageAnnotations(page)).flatten(ids = null, mutableListOf())
            }
            // Over the annotations, as they are drawn on screen.
            val _ = FormFlattening(copy, listing, pageAt, forPrint = true).make()
        } finally {
            pages.values.forEach { it.destroy() }
        }
    }

    companion object {
        private val LEFT_OUT = setOf(HiddenData.Comments, HiddenData.Attachments)

        /** Whether anything but links lies over page [index] of [document]. */
        fun hasMoreThanPage(document: PDFDocument, index: Int): Boolean {
            document.forEachAnnotation(index) { _, annotation ->
                if (annotation.get("Subtype").using { FormValues.nameOf(it) } != "Link") return true
            }
            return false
        }
    }
}
