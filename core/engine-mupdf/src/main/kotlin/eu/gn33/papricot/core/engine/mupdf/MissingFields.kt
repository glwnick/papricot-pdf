// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFWidget
import eu.gn33.papricot.core.model.FieldKind

/**
 * The fields the form of [document] requires that have no value (docs/adr/0054-reset-flatten-xfa.md), found from their
 * widgets without loading a page, so asking before a save takes no time in a form of thousands. Called under the document
 * lock.
 */
internal class MissingFields(private val document: PDFDocument) {
    /** How many there are on the first [pageCount] pages, or were met until [stop] asked to. */
    fun count(pageCount: Int, stop: () -> Boolean): Int {
        val missing = HashSet<Int>()
        for (index in 0 until pageCount) {
            if (stop()) break
            if (document.listsAnnotations(index)) {
                document.forEachWidget(index) { widget ->
                    // The field each widget shows, so one shown in many places counts once.
                    if (isMissing(widget)) missing += headOf(document.newIndirect(widget.asIndirect(), 0)).using { it.asIndirect() }
                }
            }
        }
        return missing.size
    }

    private fun isMissing(widget: PDFObject): Boolean {
        if (!widget.isIndirect || !FlattenedContent.isShown(widget)) return false
        val flags = widget.getInheritable("Ff").using { if (it.isNumber) it.asInteger() else 0 }
        if (flags and ASKED != PDFWidget.FIELD_IS_REQUIRED) return false
        val kind = PageForm.kindOf(fieldTypeOf(widget))
        if (kind == FieldKind.PushButton || kind == FieldKind.Signature) return false
        return widget.getInheritable("V").using { FormValues.heldBy(it).isEmpty() }
    }

    private companion object {
        /** A field is asked for if it is required and can be filled in: of these two flags, it has only the first. */
        const val ASKED = PDFWidget.FIELD_IS_REQUIRED or PDFWidget.FIELD_IS_READ_ONLY
    }
}
