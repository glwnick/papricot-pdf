// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.PDFWidget
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect

/**
 * Fills form fields (docs/adr/0049-forms-in-the-engine.md): [check] refuses what cannot be made before the journal's
 * operation begins, and [fill] makes it inside it, bringing every page that shows the field up to date there, so the new
 * appearances belong to the same step. Called under the document lock.
 */
internal class FormFilling(
    private val document: PDFDocument,
    /** Loads page [Int], keeping it loaded. */
    private val pageAt: (Int) -> PDFPage,
    /** The index of the page whose object has the number given; null for none. */
    private val pageOfObject: (Int) -> Int?,
) {
    /** Whether [edit] changes its field, as [check] says; throws [DocumentDamagedException] if the form cannot be read. */
    fun changes(edit: DocumentEdit.FieldEdit): Boolean = try {
        check(edit)
    } catch (e: IllegalArgumentException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
        throw DocumentDamagedException(edit.page, e)
    }

    /**
     * Throws [IllegalArgumentException] for an edit that cannot be made; returns false for one that would change nothing:
     * a value the field has already, or a radio button that is on and cannot turn off.
     */
    private fun check(edit: DocumentEdit.FieldEdit): Boolean {
        val form = PageForm(pageAt(edit.page.value))
        return when (edit) {
            is DocumentEdit.FillField -> {
                val widget = form.widget(edit.widget)
                requireFillable(widget)
                require(widget.kind in FILLED) { "A ${widget.kind} is not filled with a value" }
                requireAccepts(widget, edit.value)
                widget.value != edit.value
            }
            is DocumentEdit.ChooseOptions -> {
                val widget = form.widget(edit.widget)
                requireFillable(widget)
                chosenIn(widget, edit.values) != widget.chosen
            }
            is DocumentEdit.ToggleField -> {
                val widget = form.widget(edit.widget)
                requireFillable(widget)
                require(widget.kind == FieldKind.Checkbox || widget.kind == FieldKind.RadioButton) { "A ${widget.kind} does not toggle" }
                !(widget.isOn && widget.kind == FieldKind.RadioButton && widget.flags.keepsOneOn)
            }
        }
    }

    /**
     * Makes [edit], checked by [check], and returns the areas it changed, page by page: those of its field, and of the
     * fields the scripts of [run] changed (docs/adr/0053-form-scripts.md), if they run. Null if the field refused the
     * value, or a script asks what the reader has not answered, for the caller to abandon the operation.
     */
    fun fill(edit: DocumentEdit.FieldEdit, run: ScriptRunner.Run?): List<PageChange>? {
        val choice = choiceOf(edit, form(edit).widget(edit.widget))
        val (accepted, field) = form(edit).withWidget(edit.widget) { widget ->
            choice?.topIndex?.let { top -> headOf(widget).using { it.put(TOP_INDEX, top) } }
            accepted(widget, edit, choice, run) to widgetsOfField(widget, edit.page.value)
        }
        if (!accepted || run?.question != null) {
            run?.settle()
            return null
        }
        val scripted = run?.let { calculated(edit, choice, it) }
        if (run?.question != null) return null
        val shown = if (scripted == null) field else merged(field, scripted.widgets)
        val texts = scripted?.let { ScriptedFields(document, pageAt).shownTexts(it, except = field) }.orEmpty()
        val changes = shown.map { (index, ids) ->
            val shownOn = pageAt(index)
            // MuPDF draws the new appearances when it brings the page up to date, which inside the operation makes them part
            // of the step, rather than of whatever step is the last when the page is drawn next.
            val _ = shownOn.update()
            PageChange(PageIndex(index), coversOf(shownOn, ids))
        }
        texts.forEach { it.restore() }
        // What MuPDF drew from the text it was given, the field's own value now replaces, without asking for new drawings.
        if (choice != null) {
            writeInto(edit) { choice.write(it, document) }
            if (choice.marked.isNotEmpty()) for ((index, ids) in field) mark(pageAt(index), ids, choice.marked)
        }
        return changes
    }

    /** Gives [widget]'s field what [edit] says, as its scripts allow; returns whether it took it. */
    private fun accepted(widget: PDFWidget, edit: DocumentEdit.FieldEdit, choice: Choice?, run: ScriptRunner.Run?): Boolean {
        val value = when (edit) {
            is DocumentEdit.ToggleField -> return widget.toggle()
            is DocumentEdit.FillField -> choice?.drawn ?: edit.value
            is DocumentEdit.ChooseOptions -> checkNotNull(choice).drawn
        }
        if (run == null || value.isNotEmpty()) return if (widget.isText) widget.setTextValue(value) else widget.setChoiceValue(value)
        // The checks MuPDF has for Acrobat's functions refuse an empty value, so a number or date once written could not be
        // cleared: it is written past them, and written again as scripts do so that the fields calculated from it follow.
        return run.quietly {
            widget.isEditing = true
            try {
                widget.setTextValue(value)
            } finally {
                widget.isEditing = false
            }.also { val _ = widget.setValue(value) }
        }
    }

    /** Runs the calculations [edit] calls for, on the value its field holds rather than the text MuPDF draws for a [choice]. */
    private fun calculated(edit: DocumentEdit.FieldEdit, choice: Choice?, run: ScriptRunner.Run): ScriptRunner.Changes {
        if (choice != null) writeInto(edit) { choice.write(it, document) }
        val changes = run.calculate()
        if (choice != null) writeInto(edit) { head -> document.newString(choice.drawn).using { head.put(VALUE, it) } }
        ScriptedFields(document, pageAt).nameButtonStates(changes)
        return changes
    }

    /** Runs [write] on the dictionary that holds the value of [edit]'s field. */
    private fun writeInto(edit: DocumentEdit.FieldEdit, write: (PDFObject) -> Unit) =
        form(edit).withWidget(edit.widget) { widget -> headOf(widget).using(write) }

    private fun merged(one: Map<Int, Set<Int>>, other: Map<Int, Set<Int>>): Map<Int, Set<Int>> =
        (one.keys + other.keys).associateWith { one[it].orEmpty() + other[it].orEmpty() }

    /**
     * How [edit] of [widget] chooses: the text MuPDF draws, the values and marked rows written after it; null for an edit
     * MuPDF draws as it is (a text field, a toggle, a combo box showing its value).
     */
    private fun choiceOf(edit: DocumentEdit.FieldEdit, widget: FormWidget): Choice? = when {
        edit is DocumentEdit.ChooseOptions -> {
            val values = chosenIn(widget, edit.values)
            val indices = values.map { value -> widget.options.indexOfFirst { it.value == value } }
            val rows = form(edit).rowsOf(edit.widget)
            val top = rows?.topShowing(indices.firstOrNull() ?: -1, widget.options.size)
            Choice(
                drawn = values.firstOrNull().orEmpty(),
                values = values,
                indices = indices,
                topIndex = top?.takeIf { it != rows.topIndex }
            )
        }
        edit is DocumentEdit.FillField && widget.kind == FieldKind.ComboBox -> {
            val shown = ChoiceLooks.shownOf(widget.options, edit.value)
            if (shown == edit.value) null else Choice(drawn = shown, values = listOf(edit.value))
        }
        else -> null
    }

    private fun form(edit: DocumentEdit.FieldEdit) = PageForm(pageAt(edit.page.value))

    /** Marks the [chosen] rows of the list box widgets [ids] on [page] in their appearances. */
    private fun mark(page: PDFPage, ids: Set<Int>, chosen: List<Int>) {
        val widgets = page.widgets.orEmpty().toList()
        try {
            for (widget in widgets.filter { PageForm.idOf(it)?.value in ids }) {
                val rows = PageForm(page).rowsOf(widget) ?: continue
                widget.getObject().using { dictionary ->
                    dictionary.get("AP").using { it.get("N").using { normal -> if (normal.isStream) highlight(normal, rows, chosen) } }
                }
            }
        } finally {
            widgets.forEach { it.destroy() }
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

    /**
     * A combo or list box's choice: [drawn] is the text MuPDF writes the appearance from, [values] what the field holds
     * after it, [indices] the options chosen in a list box, whose rows are [marked], and [topIndex] its new first row.
     */
    private class Choice(
        val drawn: String,
        val values: List<String>,
        val indices: List<Int> = emptyList(),
        val topIndex: Int? = null,
    ) {
        val marked: List<Int> get() = indices

        /** Writes [values] into the field [head], as one text, several, or none, and for a list box which options they are. */
        fun write(head: PDFObject, document: PDFDocument) {
            when (values.size) {
                0 -> head.delete(VALUE)
                1 -> document.newString(values.single()).using { head.put(VALUE, it) }
                else -> document.newArray().using { array ->
                    values.forEach { value -> document.newString(value).using(array::append) }
                    head.put(VALUE, array)
                }
            }
            if (indices.isEmpty()) {
                head.delete(INDICES)
            } else {
                document.newArray().using { array ->
                    indices.forEach { index -> document.newInteger(index).using(array::append) }
                    head.put(INDICES, array)
                }
            }
        }
    }

    /** The widgets of the field [widget] belongs to, by page: their object numbers. */
    private fun widgetsOfField(widget: PDFWidget, page: Int): Map<Int, Set<Int>> = widget.getObject().using { dictionary ->
        val own = dictionary.asIndirect()
        // A widget with a name is a field of its own; one without is a widget of its parent's.
        val field = if (dictionary.get("T").using { it.isString }) null else dictionary.get("Parent")
        try {
            if (field != null && !field.isDictionary) return@using mapOf(page to setOf(own))
            val kids = field?.get("Kids")
            try {
                val numbers = if (kids != null && kids.isArray) {
                    (0 until minOf(kids.size(), MAX_KIDS)).mapNotNull { index ->
                        kids.get(index).using { kid -> if (kid.isIndirect) kid.asIndirect() to pageOf(kid, page) else null }
                    }
                } else {
                    listOf(own to page)
                }
                numbers.groupBy({ it.second }, { it.first }).mapValues { it.value.toSet() }
            } finally {
                kids?.destroy()
            }
        } finally {
            field?.destroy()
        }
    }

    /** The page [widget] says it is on, or [fallback] if it does not say or names no page. */
    private fun pageOf(widget: PDFObject, fallback: Int): Int =
        widget.get("P").using { if (it.isIndirect) pageOfObject(it.asIndirect()) else null } ?: fallback

    private fun coversOf(page: PDFPage, ids: Set<Int>): List<Rect> {
        val origin = page.bounds
        val widgets = page.widgets.orEmpty().toList()
        try {
            return widgets.filter { widget -> PageForm.idOf(widget)?.value in ids }.mapNotNull { it.bounds.toModelOrNull(origin) }
        } finally {
            widgets.forEach { it.destroy() }
        }
    }

    private companion object {
        val FILLED = setOf(FieldKind.Text, FieldKind.ComboBox)
        const val VALUE = "V"
        const val INDICES = "I"
        const val TOP_INDEX = "TI"

        /** The [values] a list box [widget] takes, in the order of its options, or [IllegalArgumentException]. */
        fun chosenIn(widget: FormWidget, values: List<String>): List<String> {
            require(widget.kind == FieldKind.ListBox) { "A ${widget.kind} has no values to choose" }
            require(values.size <= 1 || widget.flags.multiSelect) { "Field ${widget.name} takes one value" }
            val options = widget.options.map { it.value }
            require(values.all { it in options }) { "Field ${widget.name} has no choice ${values - options.toSet()}" }
            return options.filter { it in values }.distinct()
        }

        /** More widgets than any field shows; a hostile field stops here. */
        const val MAX_KIDS = 10_000

        fun requireFillable(widget: FormWidget) = require(widget.isFillable) { "Field ${widget.name} cannot be filled" }

        /** Whether [widget]'s field takes [value]: one line unless multiline, within its length, one of its choices. */
        fun requireAccepts(widget: FormWidget, value: String) {
            when (widget.kind) {
                FieldKind.Text -> {
                    require(widget.flags.multiline || '\n' !in value && '\r' !in value) { "Field ${widget.name} takes one line" }
                    val length = value.codePointCount(0, value.length)
                    require(
                        widget.maxLength == 0 || length <= widget.maxLength
                    ) { "Field ${widget.name} takes ${widget.maxLength} characters" }
                }
                else -> require(widget.flags.editable || value.isEmpty() || widget.options.any { it.value == value }) {
                    "Field ${widget.name} has no choice $value"
                }
            }
        }
    }
}

/** The field [widget] shows, where MuPDF keeps its value: the widget or the first of its parents with a name. */
internal fun headOf(widget: PDFWidget): PDFObject {
    var field = widget.getObject()
    repeat(MAX_PARENTS) {
        if (field.get("T").using { !it.isNull }) return field
        val parent = field.get("Parent")
        if (!parent.isDictionary) {
            parent.destroy()
            return field
        }
        field.destroy()
        field = parent
    }
    return field
}

/** More parents than any field has; a field tree with a loop stops here. */
private const val MAX_PARENTS = 32

/** Which page each page object is, read once, as no edit adds or moves pages. Used under the document lock. */
internal class PageObjects(private val document: PDFDocument) {
    private var numbers: Map<Int, Int>? = null

    /** The index of the page whose object has [number]; null for none. */
    fun pageOf(number: Int): Int? {
        val pages = numbers ?: try {
            (0 until document.countPages()).associateBy { index -> document.findPage(index).using { it.asIndirect() } }
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") damaged: RuntimeException) {
            // A broken page tree names no page; each widget is then taken to be on the page it was found on.
            emptyMap()
        }.also { numbers = it }
        return pages[number]
    }
}
