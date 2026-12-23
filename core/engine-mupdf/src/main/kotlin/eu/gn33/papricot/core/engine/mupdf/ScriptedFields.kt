// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.PDFWidget

/**
 * Puts right what MuPDF writes when a script sets a field (docs/adr/0053-form-scripts.md): a button's value as text rather
 * than the name of its state, and a combo box drawn with the value it sets rather than the text shown for it. Called under
 * the document lock.
 */
internal class ScriptedFields(private val document: PDFDocument, private val pageAt: (Int) -> PDFPage) {
    /** Writes the value of each checkbox and radio button scripts set as the name of a state, as the PDF format has it. */
    fun nameButtonStates(changes: ScriptRunner.Changes) {
        for (number in changes.objects) {
            document.newIndirect(number, 0).using { field ->
                val isButton = field.getInheritable("FT").using { FormValues.nameOf(it) == BUTTON }
                val state = field.get(VALUE).using { if (isButton && it.isString) it.asString() else null }
                if (state != null) document.newName(state.ifEmpty { OFF }).using { field.put(VALUE, it) }
            }
        }
    }

    /** A combo box's [field] given the text it shows, for MuPDF to draw, until [restore] gives it its value back. */
    class ShownText(private val document: PDFDocument, private val field: PDFObject, private val value: String) {
        fun restore() = field.using { field -> document.newString(value).using { field.put(VALUE, it) } }
    }

    /**
     * Gives each combo box scripts set, [except] the ones of the field being filled, the text its choice shows in place of
     * its value, to be drawn, and returns them to be restored.
     */
    fun shownTexts(changes: ScriptRunner.Changes, except: Map<Int, Set<Int>>): List<ShownText> =
        changes.widgets.flatMap { (page, ids) ->
            val combos = (ids - except[page].orEmpty()).filter { it in changes.choices }
            if (combos.isEmpty()) emptyList() else shownOn(pageAt(page), combos.toSet())
        }

    private fun shownOn(page: PDFPage, combos: Set<Int>): List<ShownText> {
        val widgets = page.widgets.orEmpty().toList()
        try {
            return widgets.filter { PageForm.idOf(it)?.value in combos && it.fieldType == PDFWidget.TYPE_COMBOBOX }.mapNotNull(::shown)
        } finally {
            widgets.forEach { it.destroy() }
        }
    }

    private fun shown(widget: PDFWidget): ShownText? {
        val value = widget.value.orEmpty()
        val text = ChoiceLooks.shownOf(FormValues.optionsOf(widget), value)
        if (text == value) return null
        val head = headOf(widget)
        document.newString(text).using { head.put(VALUE, it) }
        return ShownText(document, head, value)
    }

    private companion object {
        const val VALUE = "V"
        const val BUTTON = "Btn"
        const val OFF = "Off"
    }
}
