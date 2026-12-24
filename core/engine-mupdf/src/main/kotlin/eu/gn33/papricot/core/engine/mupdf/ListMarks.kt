// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage

/**
 * Marks the chosen rows of list boxes in the appearances MuPDF wrote, which mark none ([ChoiceLooks.highlighted]). Called
 * under the document lock, inside a journal operation.
 */
internal object ListMarks {
    /** Marks the [chosen] rows of the list box widgets [ids] on [page]. */
    fun write(page: PDFPage, ids: Set<Int>, chosen: List<Int>) = page.withWidgets { widgets ->
        for (widget in widgets.filter { PageForm.idOf(it)?.value in ids }) {
            val rows = PageForm(page).rowsOf(widget) ?: continue
            widget.getObject().using { dictionary ->
                dictionary.get("AP").using { it.get("N").using { normal -> if (normal.isStream) highlight(normal, rows, chosen) } }
            }
        }
    }

    private fun highlight(appearance: PDFObject, rows: ListRows, chosen: List<Int>) {
        val content = appearance.readStream()
        val marked = ChoiceLooks.highlighted(content, rows, chosen)
        if (marked === content) return
        val buffer = Buffer()
        try {
            buffer.writeBytes(marked)
            appearance.writeStream(buffer)
        } finally {
            buffer.destroy()
        }
    }
}
