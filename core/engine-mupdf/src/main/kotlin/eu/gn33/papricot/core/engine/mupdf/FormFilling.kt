// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.PDFWidget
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
    /** Loads page [Int], keeping it loaded. */
    private val pageAt: (Int) -> PDFPage,
    /** The index of the page whose object has the number given; null for none. */
    private val pageOfObject: (Int) -> Int?,
) {
    /**
     * Throws [IllegalArgumentException] for an edit that cannot be made; returns false for one that would change nothing:
     * a value the field has already, or a radio button that is on and cannot turn off.
     */
    fun check(edit: DocumentEdit.FieldEdit): Boolean {
        val form = PageForm(pageAt(edit.page.value))
        return when (edit) {
            is DocumentEdit.FillField -> {
                val widget = form.widget(edit.widget)
                requireFillable(widget)
                require(widget.kind in FILLED) { "A ${widget.kind} is not filled with a value" }
                requireAccepts(widget, edit.value)
                widget.value != edit.value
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
     * Makes [edit], checked by [check], and returns the areas it changed, page by page; null if the field refused the
     * value, which leaves the document as it was for the caller to abandon the operation.
     */
    fun fill(edit: DocumentEdit.FieldEdit): List<PageChange>? {
        val form = PageForm(pageAt(edit.page.value))
        val (accepted, shown) = form.withWidget(edit.widget) { widget ->
            val accepted = when (edit) {
                is DocumentEdit.FillField -> if (widget.isText) widget.setTextValue(edit.value) else widget.setChoiceValue(edit.value)
                is DocumentEdit.ToggleField -> widget.toggle()
            }
            accepted to widgetsOfField(widget, edit.page.value)
        }
        if (!accepted) return null
        return shown.map { (index, ids) ->
            val shownOn = pageAt(index)
            // MuPDF draws the new appearances when it brings the page up to date, which inside the operation makes them part
            // of the step, rather than of whatever step is the last when the page is drawn next.
            val _ = shownOn.update()
            PageChange(PageIndex(index), coversOf(shownOn, ids))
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
        val FILLED = setOf(FieldKind.Text, FieldKind.ComboBox, FieldKind.ListBox)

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
