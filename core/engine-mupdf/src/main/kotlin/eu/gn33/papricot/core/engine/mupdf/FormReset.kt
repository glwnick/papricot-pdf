// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.PDFWidget
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.PageIndex

/**
 * Gives the fields of a form their default values (`/DV`, docs/adr/0054-reset-flatten-xfa.md), or none where they have no
 * default, as MuPDF's `pdf_reset_form` does, which its binding does not offer; and draws them as [FormFilling] does, with
 * the text a combo box shows and the rows a list box has chosen. Only fields with widgets on [pages] are reset, as the
 * reader sees no others. Called under the document lock; [make] inside a journal operation.
 */
internal class FormReset(
    private val document: PDFDocument,
    /** The pages that list annotations. */
    private val pages: List<Int>,
    private val pageAt: (Int) -> PDFPage,
) {
    /** A field, its widgets by page as object numbers, and whether it holds anything but its default. */
    private class Field(val kind: FieldKind) {
        val widgets = LinkedHashMap<Int, MutableSet<Int>>()
        var isChanged = false
    }

    /** The fields that do not have their default, by the number of the object that holds their value. */
    private val changed: Map<Int, Field> by lazy {
        val fields = LinkedHashMap<Int, Field>()
        for (index in pages) document.forEachWidget(index) { read(it, index, fields) }
        fields.filterValues { it.isChanged }
    }

    /** Whether any field has something else than its default. */
    val changesAnything: Boolean get() = changed.isNotEmpty()

    private fun read(widget: PDFObject, page: Int, fields: MutableMap<Int, Field>) {
        if (!widget.isIndirect) return
        val kind = PageForm.kindOf(fieldTypeOf(widget))?.takeIf { it != FieldKind.PushButton && it != FieldKind.Signature } ?: return
        val id = widget.asIndirect()
        val head = headOf(document.newIndirect(id, 0)).using { if (it.isIndirect) it.asIndirect() else return }
        val field = fields.getOrPut(head) { Field(kind) }
        field.widgets.getOrPut(page) { mutableSetOf() } += id
        if (!field.isChanged) field.isChanged = isChanged(widget, kind)
    }

    private fun isChanged(widget: PDFObject, kind: FieldKind): Boolean {
        if (widget.getInheritable(VALUE).using(FormValues::heldBy) != widget.getInheritable(DEFAULT).using(FormValues::heldBy)) return true
        // A button is drawn in its own state, which files are found to have without a value.
        return isButton(kind) && FormValues.onStateOf(widget) != null && stateOf(widget) != widget.get(STATE).using(FormValues::heldBy)
    }

    /** Resets the fields and draws their widgets; returns the areas that changed, page by page. */
    fun make(): List<PageChange> {
        // Each field with the first page that shows it.
        val byPage = changed.entries.groupBy { it.value.widgets.keys.first() }
        val widgets = LinkedHashMap<Int, MutableSet<Int>>()
        for (field in changed.values) for ((page, ids) in field.widgets) widgets.getOrPut(page) { mutableSetOf() } += ids
        return widgets.keys.sorted().inNestedOperations(document) { index ->
            for ((number, field) in byPage[index].orEmpty()) {
                document.newIndirect(number, 0).using { writeDefault(it, isButton(field.kind)) }
            }
            val ids = widgets.getValue(index)
            draw(pageAt(index), ids)
            PageChange(PageIndex(index), coversOf(pageAt(index), ids))
        }
    }

    /** Gives [field] its default; one without has no value, or an empty one over a value it would inherit. */
    private fun writeDefault(field: PDFObject, isButton: Boolean) {
        field.getInheritable(DEFAULT).using { default ->
            if (!default.isNull) {
                field.put(VALUE, default)
                return
            }
        }
        field.delete(VALUE)
        if (field.getInheritable(VALUE).using { it.isNull }) return
        (if (isButton) document.newName(OFF) else document.newString("")).using { field.put(VALUE, it) }
    }

    /** Draws the widgets [ids] of [page] with the values their fields have now. */
    private fun draw(page: PDFPage, ids: Set<Int>) {
        val marks = mutableListOf<Pair<Int, List<Int>>>()
        // MuPDF draws a combo box's value, so for that it holds the text shown for it.
        val shown = mutableListOf<Int>()
        page.withWidgets { widgets ->
            for (widget in widgets.filter { PageForm.idOf(it)?.value in ids }) {
                val kind = checkNotNull(PageForm.kindOf(widget.fieldType))
                if (kind == FieldKind.ComboBox && showText(widget)) shown += headOf(widget).using { it.asIndirect() }
                if (kind == FieldKind.ListBox) marks += checkNotNull(PageForm.idOf(widget)).value to choose(page, widget)
                if (isButton(kind)) turn(widget) else widget.requestResynthesis()
            }
        }
        val _ = page.update()
        for (number in shown) document.newIndirect(number, 0).using { writeDefault(it, isButton = false) }
        for ((id, rows) in marks) if (rows.isNotEmpty()) ListMarks.write(page, setOf(id), rows)
    }

    /** Turns the button [widget] on or off, as its field's default says; its appearances, one for each state, stay. */
    private fun turn(widget: PDFWidget) {
        widget.getObject().using { dictionary ->
            document.newName(stateOf(dictionary).ifEmpty { OFF }).using { dictionary.put(STATE, it) }
        }
    }

    /** Gives the combo box of [widget] the text shown for its value; returns whether that is another. */
    private fun showText(widget: PDFWidget): Boolean {
        val value = widget.value.orEmpty()
        val text = ChoiceLooks.shownOf(FormValues.optionsOf(widget), value)
        if (text == value) return false
        document.newString(text).using { shown -> headOf(widget).using { it.put(VALUE, shown) } }
        return true
    }

    /** Writes which options the list box of [widget] has chosen and the first row shown, and returns them. */
    private fun choose(page: PDFPage, widget: PDFWidget): List<Int> {
        val options = FormValues.optionsOf(widget)
        val chosen = FormValues.chosenOf(widget, options).map { value -> options.indexOfFirst { it.value == value } }
        val top = PageForm(page).rowsOf(widget)?.topShowing(chosen.firstOrNull() ?: 0, options.size)
        headOf(widget).using { head ->
            if (chosen.isEmpty()) {
                head.delete(INDICES)
            } else {
                document.newArray().using { array ->
                    chosen.forEach { index -> document.newInteger(index).using(array::append) }
                    head.put(INDICES, array)
                }
            }
            if (top != null) head.put(TOP_INDEX, top)
        }
        return chosen
    }

    /**
     * The state the button [widget] shows with its field's default: its own if that is the default, else none, for off; one
     * that does not say which is its own shows the default.
     */
    private fun stateOf(widget: PDFObject): String {
        val default = widget.getInheritable(DEFAULT).using(FormValues::heldBy)
        val own = FormValues.onStateOf(widget) ?: default
        return default.takeIf { it == own }.orEmpty()
    }

    private companion object {
        const val VALUE = "V"
        const val DEFAULT = "DV"
        const val STATE = "AS"
        const val INDICES = "I"
        const val TOP_INDEX = "TI"
        const val OFF = "Off"

        fun isButton(kind: FieldKind): Boolean = kind == FieldKind.Checkbox || kind == FieldKind.RadioButton
    }
}
