// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * The pages of [document], for reading: those its page tree lists, or, where the tree counts others than it lists or goes
 * round in circles, those MuPDF shows, looked up one by one. Used under the document lock.
 */
internal class PagesToRead(private val document: PDFDocument) : AutoCloseable {
    private val count = document.countPages()
    private val tree: PageTree? = treeOrNull()
    private val pages: List<PDFObject> = if (tree == null) List(count, document::findPage) else emptyList()

    /** The number of each page's object, in order; 0 for one written into the tree itself. */
    val numbers: List<Int> = tree?.numbers ?: pages.map { if (it.isIndirect) it.asIndirect() else 0 }

    private fun treeOrNull(): PageTree? {
        val tree = try {
            PageTree(document)
        } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
            return null
        }
        if (tree.numbers.size == count) return tree
        tree.close()
        return null
    }

    /** The object of page [index], which stays this one's. */
    fun page(index: Int): PDFObject = tree?.page(index) ?: pages[index]

    override fun close() {
        tree?.close()
        pages.forEach { it.destroy() }
    }
}
