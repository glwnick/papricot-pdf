// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Document
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.PageIndex

/**
 * What a [MuPdfSession] keeps about saving (docs/adr/0036-saving.md): the pages edited since the document was opened or
 * last saved, the documents saves replaced, destroyed once no display list built from them is in use, each with the file
 * it was read from, closed with it, and the file the document is read from now, closed once that document is destroyed.
 * Only touched under the session's lock, but for [replacedLeft].
 */
internal class SessionSaves {
    private val edited = mutableSetOf<Int>()

    /** Documents saves replaced, with the file a save wrote that each was read from (null for the opened source). */
    private val replaced = mutableListOf<Pair<Document, AutoCloseable?>>()

    /** The file the last save wrote, which the document is read from now; null before a save. */
    private var current: WritableDocumentFile? = null

    /** The file the document is read from now, once a save wrote it. */
    val file: DocumentSource? get() = current

    /** Pages whose annotations changed since the document was opened or last saved. */
    val editedPages: Set<Int> get() = edited

    /** Whether a replaced document is still to be destroyed, read without the lock by renders that finish. */
    @Volatile
    var replacedLeft: Boolean = false
        private set

    /** Whether pages were moved, added or deleted since the document was opened or last saved. */
    var pagesChanged: Boolean = false
        private set

    /**
     * An edit, undo or redo made the changes in [result]; the pages edited before are now where it says. Returns how many
     * pages there are now, if they changed.
     */
    fun edited(result: EditResult): Int? {
        result.pages?.let { change ->
            val moved = edited.mapNotNull { change.order.placeOf(PageIndex(it))?.value }
            edited.clear()
            edited += moved
            edited += change.turned.map { it.value }
            edited += (0 until change.order.pageCount).filter { change.order.originOf(PageIndex(it)) == null }
            pagesChanged = pagesChanged || !change.order.isUnchanged
        }
        result.changes.forEach { edited += it.page.value }
        return result.pages?.order?.pageCount
    }

    /** A save replaced [document] by one reading [file]; nothing is edited since. */
    fun replaced(document: Document, file: WritableDocumentFile) {
        replaced += document to current
        current = file
        replacedLeft = true
        edited.clear()
        pagesChanged = false
    }

    /**
     * Destroys the replaced documents and closes the files they were read from with [close], unless one is [inUse], by
     * a display list built from it or a reader of its file.
     */
    fun destroyReplaced(inUse: Boolean, close: (AutoCloseable) -> Unit) {
        if (replaced.isEmpty() || inUse) return
        for ((document, file) in replaced) {
            document.destroy()
            file?.let(close)
        }
        replaced.clear()
        replacedLeft = false
    }

    /** Closes the file the last save wrote with [close], once the document reading it is destroyed. */
    fun closeCurrent(close: (AutoCloseable) -> Unit) {
        current?.let(close)
        current = null
    }
}
