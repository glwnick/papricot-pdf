// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect

/**
 * The edits that go through every page of [document] with annotations or form fields, of its [pageCount], loaded by
 * [pageAt]. Used under the document lock.
 */
internal class DocumentWideEdits(
    private val document: PDFDocument,
    private val pageCount: Int,
    private val pageAt: (Int) -> PDFPage,
) {
    /** Only pages that list annotations are loaded; the rest are read no further than their dictionary. */
    private val listing: List<Int> by lazy { (0 until pageCount).filter(document::listsAnnotations) }

    /** What makes [edit] inside a journal operation and returns the areas it changed; null if it would change nothing. */
    fun of(edit: DocumentEdit): (() -> List<PageChange>)? = when (edit) {
        is DocumentEdit.FlattenAllAnnotations -> flattenAnnotations()
        is DocumentEdit.FlattenForm -> FormFlattening(document, listing, pageAt).takeIf { it.changesAnything }?.let { it::make }
        is DocumentEdit.ResetForm -> FormReset(document, listing, pageAt).takeIf { it.changesAnything }?.let { reset ->
            {
                val changes = reset.make()
                XfaForms.dropUnlessSigned(document)
                AskedDrawings.writeIfAsked(document, pageCount, pageAt, changes)
            }
        }
        is DocumentEdit.PageEdit, is DocumentEdit.PagesEdit, is DocumentEdit.AddOutlineEntries,
        is DocumentEdit.SetDetails, is DocumentEdit.RemoveHiddenData, is DocumentEdit.MarkForRedaction,
        is DocumentEdit.ApplyRedactions,
        -> error("Not an edit of every page: $edit")
    }

    private fun flattenAnnotations(): (() -> List<PageChange>)? {
        fun flattening(index: Int) = pageAt(index).let { Flattening(document, it, PageAnnotations(it)) }
        val flattened = listing.filter { flattening(it).count(null) > 0 }
        if (flattened.isEmpty()) return null
        return {
            flattened.map { index ->
                val areas = mutableListOf<Rect>()
                flattening(index).flatten(ids = null, areas)
                PageChange(PageIndex(index), areas)
            }
        }
    }
}
