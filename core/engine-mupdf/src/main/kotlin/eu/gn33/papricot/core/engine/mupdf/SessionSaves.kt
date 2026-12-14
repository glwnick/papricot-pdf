// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Document
import eu.gn33.papricot.core.engine.api.EditResult

/**
 * What a [MuPdfSession] keeps about saving (docs/adr/0036-saving.md): the pages edited since the document was opened or
 * last saved, the documents saves replaced, destroyed once no display list built from them is in use, and the files
 * saves wrote, closed once the document reading the last of them is destroyed. Only touched under the session's lock,
 * but for [replacedLeft].
 */
internal class SessionSaves {
    private val edited = mutableSetOf<Int>()
    private val replaced = mutableListOf<Document>()
    private val files = mutableListOf<AutoCloseable>()

    /** Pages whose annotations changed since the document was opened or last saved. */
    val editedPages: Set<Int> get() = edited

    /** Whether a replaced document is still to be destroyed, read without the lock by renders that finish. */
    @Volatile
    var replacedLeft: Boolean = false
        private set

    fun edited(page: Int) {
        edited += page
    }

    /** An undo or redo changed the pages in [result]. */
    fun edited(result: EditResult) {
        result.changes.forEach { edited += it.page.value }
    }

    /** A save replaced [document] by one reading [file]; nothing is edited since. */
    fun replaced(document: Document, file: AutoCloseable) {
        replaced += document
        replacedLeft = true
        files += file
        edited.clear()
    }

    /** Destroys the replaced documents, unless a display list built from one is in use. */
    fun destroyReplaced(displayListsInUse: Boolean) {
        if (replaced.isEmpty() || displayListsInUse) return
        replaced.forEach { it.destroy() }
        replaced.clear()
        replacedLeft = false
    }

    /** Closes the files saves wrote, once the document reading the last of them is destroyed. */
    fun closeFiles(close: (AutoCloseable) -> Unit) {
        files.forEach(close)
        files.clear()
    }
}
