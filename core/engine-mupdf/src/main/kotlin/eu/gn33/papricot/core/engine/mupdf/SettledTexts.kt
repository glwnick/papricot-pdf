// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.Page
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.engine.api.SaveReport
import eu.gn33.papricot.core.engine.api.WritableDocumentFile

/**
 * Runs [write], which writes [document] or takes pages from it, with the text added to its [pages] made part of them
 * (docs/adr/0079-text-on-pages.md), and takes that back afterwards, so the open document keeps its text as it is, and every
 * step that can be undone. [write] is given the pages this was done on. Text that cannot be made part of its page is
 * written as the stamp it is, rather than not at all. The pages loaded, by [pageAt], must be let go afterwards if there are any.
 */
internal fun <T> DocumentJournal.settling(
    document: PDFDocument,
    pages: Set<Int>,
    pageAt: (Int) -> PDFPage,
    write: (settled: List<Int>) -> T,
): T {
    val withText = pages.filter { document.hasPageText(it) }.sorted()
    if (withText.isEmpty()) return write(emptyList())
    var written: Result<T>? = null
    steps.temporarily {
        if (settle(document, withText, pageAt)) written = runCatching { write(withText) }
    }
    return written?.getOrThrow() ?: write(emptyList())
}

/**
 * Writes [document], open in a session with its [journal], [saves] and loaded [pages], with the text added to its pages part of
 * them ([settling]), and leaves it as it was.
 */
internal class SettledDocument(
    private val document: PDFDocument,
    private val journal: DocumentJournal,
    private val saves: SessionSaves,
    private val pages: MutableMap<Int, Page>,
) {
    /** As [DocumentJournal.writeChecked]. */
    fun writeChecked(target: WritableDocumentFile, password: DocumentPassword?): Pair<PDFDocument, SaveReport> =
        withPages { journal.writeChecked(document, target, password, saves, it) }

    /** Writes a copy with [protection] into [target], as [DocumentProtector.write]. */
    fun protect(target: WritableDocumentFile, protection: Protection) {
        withPages { pageAt ->
            journal.writing {
                journal.settling(document, saves.editedPages, pageAt) { DocumentProtector.write(document, target, protection, saves) }
            }
        }
        journal.writtenInFull()
    }

    /** Runs [block], which copies pages of the document. */
    fun <T> reading(block: () -> T): T = withPages { pageAt -> journal.settling(document, saves.editedPages, pageAt) { block() } }

    /** Runs [write] with what loads the pages it changes for a while; none that shows them so is kept. */
    private fun <T> withPages(write: (pageAt: (Int) -> PDFPage) -> T): T {
        var changed = false
        try {
            return write { index ->
                changed = true
                pages.toEdit(document, index)
            }
        } finally {
            if (changed) pages.letGo()
        }
    }
}

/** Whether all the text of [pages] could be made part of them. */
private fun settle(document: PDFDocument, pages: List<Int>, pageAt: (Int) -> PDFPage): Boolean = try {
    for (index in pages) {
        val page = pageAt(index)
        val annotations = PageAnnotations(page)
        Flattening(document, page, annotations).flatten(annotations.pageTexts(), mutableListOf())
    }
    true
} catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
    false
}

private fun PDFDocument.hasPageText(page: Int): Boolean = listsAnnotations(page) && findPage(page).using { holder ->
    holder.get("Annots").using { list ->
        (0 until list.size()).any { place -> list.get(place).using { it.isDictionary && PageTexts.isPageText(it) } }
    }
}
