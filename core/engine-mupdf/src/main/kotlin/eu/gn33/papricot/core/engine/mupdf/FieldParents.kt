// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * Some apps list a widget among the kids of its field without naming the field in the widget, which the format asks for
 * (ISO 32000-2, 12.7.4.1). Everything here finds a widget's field through the widget, so it is told, as readers that go through the
 * form from its top do. Called under the document lock, inside a journal operation.
 */
internal class FieldParents(private val document: PDFDocument) {
    /**
     * Has the widgets on [pages] name their fields. The form is gone through only if one of them names none, and has no
     * name itself, as a field with one widget does.
     */
    fun complete(pages: List<PDFObject>) {
        if (pages.none(::hasWidgetWithoutField)) return
        document.withForm { _, form -> form.get("Fields").using { if (it.isArray) completeKids(it) } }
    }

    private fun hasWidgetWithoutField(page: PDFObject): Boolean = page.get("Annots").using { list ->
        (0 until if (list.isArray) list.size() else 0).any { index ->
            list.get(index).using { annotation ->
                annotation.isIndirect && annotation.get("Subtype").using { it.isNamed("Widget") } &&
                    annotation.get(PARENT).using { it.isNull } && annotation.get("T").using { it.isNull }
            }
        }
    }

    /** Goes through the fields under [roots] once each, a level at a time. */
    private fun completeKids(roots: PDFObject) {
        val seen = HashSet<Int>()
        var level = numbersIn(roots).filter(seen::add)
        while (level.isNotEmpty()) {
            level = level.flatMap { number ->
                document.newIndirect(number, 0).using { field ->
                    val kids = field.get("Kids").using(::numbersIn).filter(seen::add)
                    for (kid in kids) {
                        document.newIndirect(kid, 0).using {
                            if (it.isDictionary && it.get(PARENT).using { above -> above.isNull }) it.put(PARENT, field)
                        }
                    }
                    kids
                }
            }
        }
    }

    private fun numbersIn(list: PDFObject): List<Int> = (0 until if (list.isArray) list.size() else 0).mapNotNull { index ->
        list.get(index).using { if (it.isIndirect) it.asIndirect() else null }
    }

    private companion object {
        const val PARENT = "Parent"
    }
}
