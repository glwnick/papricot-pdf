// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.PageIndex

/**
 * Takes the values out of form fields of [document] that were shown under marks (docs/adr/0080-redaction.md), wherever else
 * they are shown, on any of its [pageCount] pages, which [pageAt] loads. A button that is off under a mark says nothing.
 * Called under the document lock, inside a journal operation, while the [marked] widgets, by object number, are still there.
 */
internal class RedactedFields(
    private val document: PDFDocument,
    private val pageCount: Int,
    private val pageAt: (Int) -> PDFPage,
    private val marked: Set<Int>,
) {
    /** Empties the fields; returns what changed on the pages that show them elsewhere. */
    fun empty(): List<PageChange> {
        val fields = marked.mapNotNullTo(HashSet()) { number -> document.newIndirect(number, 0).using(::fieldShownBy) }
        if (fields.isEmpty()) return emptyList()
        val elsewhere = (0 until pageCount).filter(document::listsAnnotations).associateWith { widgetsOf(it, fields) - marked }
        for (field in fields) document.newIndirect(field, 0).using(::emptyUpwards)
        return elsewhere.filterValues { it.isNotEmpty() }.map { (index, widgets) ->
            val page = pageAt(index)
            FieldDrawing(document).draw(page, { PageForm.idOf(it)?.value in widgets }) { button ->
                button.getObject().using { dictionary -> document.newName(OFF).using { dictionary.put(STATE, it) } }
            }
            PageChange(PageIndex(index), coversOf(page, widgets))
        }
    }

    /** The field whose value [widget] shows, by number; null if it shows none. */
    private fun fieldShownBy(widget: PDFObject): Int? {
        val kind = PageForm.kindOf(fieldTypeOf(widget))
        val isButton = kind == FieldKind.Checkbox || kind == FieldKind.RadioButton
        val showsValue = when {
            kind == null || kind == FieldKind.PushButton || kind == FieldKind.Signature -> false
            isButton -> widget.getInheritable(VALUE).using(FormValues::heldBy) == FormValues.onStateOf(widget)
            else -> true
        }
        return if (showsValue) headNumberOf(widget) else null
    }

    private fun headNumberOf(widget: PDFObject): Int? {
        if (!widget.isIndirect) return null
        return headOf(document.newIndirect(widget.asIndirect(), 0)).using { if (it.isIndirect) it.asIndirect() else null }
    }

    private fun widgetsOf(page: Int, fields: Set<Int>): Set<Int> = buildSet {
        document.forEachWidget(page) { widget -> if (headNumberOf(widget) in fields) add(widget.asIndirect()) }
    }

    /** Takes the value of [field] out, and of those above it, from which it would be inherited. */
    private fun emptyUpwards(field: PDFObject) {
        for (key in VALUES) field.forget(key)
        var above = field.get(PARENT)
        repeat(MAX_PARENTS) {
            if (above.isDictionary) for (key in VALUES) above.forget(key)
            above = above.using { it.get(PARENT) }
        }
        above.destroy()
    }

    private companion object {
        const val VALUE = "V"
        const val STATE = "AS"
        const val OFF = "Off"
        const val PARENT = "Parent"
        const val MAX_PARENTS = 32

        /** The value, the one the form came with, both with their looks, and which options were chosen. */
        val VALUES = listOf(VALUE, "DV", "RV", "I", "TI")
    }
}
