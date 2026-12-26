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
 * Has MuPDF write the appearances of form fields into the file, with what it leaves out: the text a combo box shows for its
 * value, and the rows a list box has chosen. Called under the document lock, inside a journal operation.
 */
internal class FieldDrawing(private val document: PDFDocument) {
    /** Draws the widgets of [page] that are [chosen]; a checkbox or radio button is left to [button]. */
    fun draw(page: PDFPage, chosen: (PDFWidget) -> Boolean, button: (PDFWidget) -> Unit) {
        val marks = mutableListOf<Pair<Int, List<Int>>>()
        val shown = mutableListOf<ShownText>()
        page.withWidgets { widgets ->
            for (widget in widgets.filter(chosen)) {
                val kind = PageForm.kindOf(widget.fieldType)
                if (kind == FieldKind.ComboBox) shownText(widget)?.let { shown += it }
                if (kind == FieldKind.ListBox) PageForm.idOf(widget)?.let { marks += it.value to rowsChosen(widget) }
                if (kind == FieldKind.Checkbox || kind == FieldKind.RadioButton) button(widget) else widget.requestResynthesis()
            }
        }
        val _ = page.update()
        shown.forEach { it.restore() }
        for ((id, rows) in marks) if (rows.isNotEmpty()) ListMarks.write(page, setOf(id), rows)
    }

    /**
     * Readies the buttons on [page] with the numbers [ids], of one field, for MuPDF to turn [tapped] on or off: one the file
     * does not draw is drawn into it once the page is brought up to date, and a radio button drawn as on though its field has
     * another's value counts as off, as MuPDF goes by the drawing and would leave the field as it is.
     */
    fun readyButtons(page: PDFPage, ids: Set<Int>, tapped: Int) = page.withWidgets { widgets ->
        for (widget in widgets.filter { PageForm.idOf(it)?.value in ids }) {
            val onState = FormValues.onStateOf(widget)
            if (onState == null) {
                // One drawing for both states goes, or MuPDF would name the on state after a key of its stream.
                widget.getObject().using { it.delete("AP") }
                widget.requestResynthesis()
            }
            val isTappedRadio = PageForm.idOf(widget)?.value == tapped && PageForm.kindOf(widget.fieldType) == FieldKind.RadioButton
            if (isTappedRadio && FormValues.buttonValueOf(widget) != (onState ?: FormValues.YES)) {
                widget.getObject().using { button -> document.newName(OFF).using { button.put(STATE, it) } }
            }
        }
    }

    private fun rowsChosen(widget: PDFWidget): List<Int> {
        val options = FormValues.optionsOf(widget)
        return FormValues.chosenOf(widget, options).map { value -> options.indexOfFirst { it.value == value } }
    }

    /** A combo box's [field] given the text it shows, for MuPDF to draw, until [restore] gives it its [value] back. */
    class ShownText(private val field: PDFObject, private val value: PDFObject) {
        fun restore() = field.using { field -> value.using { field.put(VALUE, it) } }
    }

    /** Gives the combo box of [widget] the text shown for its value; null if that is its value. */
    fun shownText(widget: PDFWidget): ShownText? {
        val value = widget.value.orEmpty()
        val text = ChoiceLooks.shownOf(FormValues.optionsOf(widget), value)
        if (text == value) return null
        val head = headOf(widget)
        val held = head.get(VALUE)
        document.newString(text).using { head.put(VALUE, it) }
        return ShownText(head, held)
    }

    private companion object {
        const val VALUE = "V"
        const val STATE = "AS"
        const val OFF = "Off"
    }
}

/**
 * A form that asks whoever opens it to draw its fields themselves (`/NeedAppearances`), as its drawings are missing or out
 * of date (docs/adr/0055-saving-filled-forms.md). MuPDF does so for the screen only, and other apps each in their own way or
 * not at all, so once the form changes, every field is drawn into the file, and the form no longer asks. Called under the
 * document lock.
 */
internal object AskedDrawings {
    private const val NEED_APPEARANCES = "NeedAppearances"

    /** Whether [document] asks for its fields to be drawn, and may be changed to stop asking: a signed one stays as signed. */
    fun isAsked(document: PDFDocument): Boolean =
        document.withForm { _, form -> form.get(NEED_APPEARANCES).using { it.isBoolean && it.asBoolean() } } && !XfaForms.isSigned(document)

    /**
     * Draws every field on the pages of [document], [pageCount] of them, which [pageAt] loads, if the form asks for it, once
     * an edit made [changes]; returns the areas that may look different, those of [changes] too, one for each page.
     */
    fun writeIfAsked(document: PDFDocument, pageCount: Int, pageAt: (Int) -> PDFPage, changes: List<PageChange>): List<PageChange> {
        if (!isAsked(document)) return changes
        val drawn = draw(document, (0 until pageCount).filter(document::listsAnnotations), pageAt)
        document.withForm { _, form -> form.delete(NEED_APPEARANCES) }
        val all = changes + drawn
        return all.groupBy { it.page }.map { (page, of) -> PageChange(page, of.flatMap { it.areas }) }
    }

    /** Draws every field on [pages], which [pageAt] loads; returns the areas that may look different. */
    fun draw(document: PDFDocument, pages: List<Int>, pageAt: (Int) -> PDFPage): List<PageChange> {
        val drawing = FieldDrawing(document)
        val changes = pages.inNestedOperations(document) { index ->
            val page = pageAt(index)
            val drawn = HashSet<Int>()
            drawing.draw(
                page,
                chosen = { widget ->
                    val id = PageForm.idOf(widget)?.value
                    val isDrawn = widget.fieldType != PDFWidget.TYPE_SIGNATURE && widget.getObject().using(FlattenedContent::isField)
                    if (isDrawn && id != null) drawn += id
                    isDrawn
                },
                button = PDFWidget::requestResynthesis,
            )
            PageChange(PageIndex(index), coversOf(page, drawn))
        }
        return changes.filter { it.areas.isNotEmpty() }
    }
}
