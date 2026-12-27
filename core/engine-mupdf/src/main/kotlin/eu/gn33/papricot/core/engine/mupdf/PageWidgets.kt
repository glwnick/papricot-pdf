// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.PDFWidget
import eu.gn33.papricot.core.model.Rect

/** Runs [block] with every form widget of this page, hidden ones too, which are let go afterwards. Under the document lock. */
internal inline fun <T> PDFPage.withWidgets(block: (List<PDFWidget>) -> T): T {
    val widgets = widgets.orEmpty().toList()
    try {
        return block(widgets)
    } finally {
        widgets.forEach { it.destroy() }
    }
}

/** The areas the widgets [ids] cover on [page], by object number. */
internal fun coversOf(page: PDFPage, ids: Set<Int>): List<Rect> = page.withWidgets { widgets ->
    val origin = page.bounds
    widgets.filter { widget -> PageForm.idOf(widget)?.value in ids }.mapNotNull { it.bounds.toModelOrNull(origin) }
}

/** Whether page [index] has annotations or form widgets; a page the document counts but does not have shows nothing. */
internal fun PDFDocument.listsAnnotations(index: Int): Boolean = try {
    findPage(index).using { page -> page.get("Annots").using { it.isArray && it.size() > 0 } }
} catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") missing: RuntimeException) {
    false
}

/** Runs [block] with the dictionary of every annotation of page [index], and its place in the page's list, without loading the page. */
internal inline fun PDFDocument.forEachAnnotation(index: Int, block: (place: Int, annotation: PDFObject) -> Unit) {
    if (!listsAnnotations(index)) return
    findPage(index).using { page ->
        page.get("Annots").using { annotations ->
            for (place in 0 until annotations.size()) annotations.get(place).using { if (it.isDictionary) block(place, it) }
        }
    }
}

/**
 * Runs [block] with the dictionary of every form widget of page [index], without loading the page: MuPDF draws the widgets
 * that have no appearance each time it loads one, which takes long in a form of thousands. Under the document lock.
 */
internal inline fun PDFDocument.forEachWidget(index: Int, block: (PDFObject) -> Unit) {
    forEachAnnotation(index) { _, annotation ->
        if (annotation.get("Subtype").using { FormValues.nameOf(it) } == "Widget") block(annotation)
    }
}

/** The kind of the field of [widget], a widget's dictionary, as `pdf_field_type` decides it. */
internal fun fieldTypeOf(widget: PDFObject): Int {
    val flags = widget.getInheritable("Ff").using { if (it.isNumber) it.asInteger() else 0 }
    fun has(flag: Int) = flags and flag != 0
    return when (widget.getInheritable("FT").using { FormValues.nameOf(it) }) {
        "Btn" -> when {
            has(PDFWidget.BTN_FIELD_IS_PUSHBUTTON) -> PDFWidget.TYPE_BUTTON
            has(PDFWidget.BTN_FIELD_IS_RADIO) -> PDFWidget.TYPE_RADIOBUTTON
            else -> PDFWidget.TYPE_CHECKBOX
        }
        "Tx" -> PDFWidget.TYPE_TEXT
        "Ch" -> if (has(PDFWidget.CH_FIELD_IS_COMBO)) PDFWidget.TYPE_COMBOBOX else PDFWidget.TYPE_LISTBOX
        "Sig" -> PDFWidget.TYPE_SIGNATURE
        else -> PDFWidget.TYPE_BUTTON
    }
}
