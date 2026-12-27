// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.PDFWidget
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect

/**
 * Flattens the form into the content of its [pages] (docs/adr/0054-reset-flatten-xfa.md): each field a reader sees is drawn
 * as it is shown ([FlattenedContent]), and its widgets go, with those of hidden fields. Signature fields stay, and so do
 * widgets only seen when printing or in optional content, in a form with nothing else in it. Called under the document lock;
 * [make] inside a journal operation.
 *
 * [forPrint], signatures that show something are drawn too, and buttons that say they are not for paper go.
 */
internal class FormFlattening(
    private val document: PDFDocument,
    /** The pages that list annotations. */
    private val pages: List<Int>,
    private val pageAt: (Int) -> PDFPage,
    private val forPrint: Boolean = false,
) {
    /** The widgets that stay, by object number, found while flattening. */
    private val staying = HashSet<Int>()

    /** Whether there are fields to flatten. */
    val changesAnything: Boolean by lazy { pages.any(::hasFields) }

    private fun hasFields(index: Int): Boolean {
        document.forEachWidget(index) { if (goes(it)) return true }
        return false
    }

    /**
     * Flattens the form; returns the areas that changed, page by page. The pages loaded then still list the widgets that
     * went, and must be loaded again: MuPDF's own way to delete a widget goes through the form's fields and the whole step
     * each time, which took minutes for a form of six thousand.
     */
    fun make(): List<PageChange> = document.trailer.using { trailer ->
        trailer.get("Root").using { catalog ->
            catalog.get(FORM).using { form ->
                // MuPDF draws the fields of such a form anew whenever it loads a page, whatever the file has for them.
                val anew = form.get(NEED_APPEARANCES).using { it.isBoolean && it.asBoolean() }
                val changes = pages.inNestedOperations(document) { flatten(it, anew) }.filterNotNull()
                if (form.isDictionary) FormRemains(document, staying).write(catalog, form)
                changes
            }
        }
    }

    /** Flattens the fields of page [index]; returns null for a page without any. */
    private fun flatten(index: Int, anew: Boolean): PageChange? {
        val unseen = HashSet<Int>()
        var seen = false
        document.forEachWidget(index) { widget ->
            when {
                !goes(widget) -> if (widget.isIndirect) staying += widget.asIndirect()
                widget.isIndirect && showsNothing(widget, anew) -> unseen += widget.asIndirect()
                else -> seen = true
            }
        }
        if (unseen.isEmpty() && !seen) return null
        // Before the page is loaded, as MuPDF would first draw nothing for each of them, thousands in a large form.
        document.findPage(index).using { remove(it, unseen) }
        return PageChange(PageIndex(index), if (seen) flattenSeen(pageAt(index), anew) else emptyList())
    }

    /** Flattens the fields a reader sees on [page]; returns the areas they cover. */
    private fun flattenSeen(page: PDFPage, anew: Boolean): List<Rect> {
        val content = FlattenedContent(document, page)
        val _ = page.update()
        return page.withWidgets { widgets ->
            // A page loaded before may still list those that went.
            val chosen = widgets.filter { widget -> widget.getObject().using { goes(it) && !showsNothing(it, anew) } }
            // What a signature looks like is in the file, or it has no look.
            content.writeAppearances(chosen.filterNot { it.getObject().using(::isSignature) }, anew)
            content.draw(chosen)
            page.getObject().using { remove(it, chosen.mapNotNullTo(HashSet()) { widget -> PageForm.idOf(widget)?.value }) }
            val origin = page.bounds
            val areas = chosen.mapNotNull { it.bounds.toModelOrNull(origin) }
            // One written into the page's list itself has no number to be found by.
            chosen.filter { PageForm.idOf(it) == null }.forEach(page::deleteAnnotation)
            areas
        }
    }

    /** Whether [widget] goes: a field that is shown, or one that never is, which other readers might show. */
    private fun goes(widget: PDFObject): Boolean {
        if (!forPrint && isSignature(widget)) return false
        return isNeverShown(widget) || FlattenedContent.isShown(widget)
    }

    private fun isSignature(widget: PDFObject): Boolean = fieldTypeOf(widget) == PDFWidget.TYPE_SIGNATURE

    /** Whether [widget] is on screen only: a button without the flag to print it, or an empty place to sign. */
    private fun isOnlyOnScreen(widget: PDFObject): Boolean = when (fieldTypeOf(widget)) {
        PDFWidget.TYPE_BUTTON -> widget.get("F").using { !it.isNumber || it.asInteger() and PDFAnnotation.IS_PRINT == 0 }
        PDFWidget.TYPE_SIGNATURE -> FlattenedContent.appearanceOf(document, widget)?.using { false } ?: true
        else -> false
    }

    /** Whether [widget] is hidden, or no field at all, as MuPDF draws none without a type or a name. */
    private fun isNeverShown(widget: PDFObject): Boolean = !FlattenedContent.isField(widget) ||
        widget.get("F").using { it.isNumber && it.asInteger() and PDFAnnotation.IS_HIDDEN != 0 }

    /**
     * Whether a reader sees nothing of [widget]: it is never shown, or MuPDF draws it, as it has no appearance or all are drawn
     * [anew], and there is nothing to draw, as for an empty text field or a button that is off, without border or background.
     */
    private fun showsNothing(widget: PDFObject, anew: Boolean): Boolean {
        if (isNeverShown(widget) || forPrint && isOnlyOnScreen(widget)) return true
        val isDrawn = anew || FlattenedContent.appearanceOf(document, widget)?.using { false } ?: true
        return isDrawn && isEmpty(widget) && widget.get("MK").using { look ->
            COLORS.all { name -> look.get(name).using { !it.isArray || it.size() == 0 } }
        }
    }

    private fun isEmpty(widget: PDFObject): Boolean = when (fieldTypeOf(widget)) {
        // A format script may write something for nothing.
        PDFWidget.TYPE_TEXT, PDFWidget.TYPE_COMBOBOX ->
            widget.getInheritable("V").using { it.isNull || it.isString && it.asString().isNullOrEmpty() } &&
                CONTENT.all { name -> widget.getInheritable(name).using { it.isNull } }
        PDFWidget.TYPE_CHECKBOX, PDFWidget.TYPE_RADIOBUTTON -> widget.get("AS").using { it.isNull || FormValues.nameOf(it) == "Off" }
        else -> false
    }

    /** Takes the widgets [gone], by object number, out of the annotations of [page]. */
    private fun remove(page: PDFObject, gone: Set<Int>) = if (gone.isEmpty()) {
        Unit
    } else {
        page.get(ANNOTATIONS).using { annotations ->
            document.newArray().using { left ->
                for (index in 0 until annotations.size()) {
                    annotations.get(index).using { if (!it.isIndirect || it.asIndirect() !in gone) left.append(it) }
                }
                if (left.size() > 0) page.put(ANNOTATIONS, left) else page.delete(ANNOTATIONS)
            }
        }
    }

    private companion object {
        const val FORM = "AcroForm"
        const val ANNOTATIONS = "Annots"

        /** The colors of a field's border and background, in how it looks (`/MK`). */
        val COLORS = listOf("BC", "BG")

        /** What may give an empty field something to show: scripts, and rich text. */
        val CONTENT = listOf("AA", "RV")
        const val NEED_APPEARANCES = "NeedAppearances"
    }
}

/**
 * What stays of a form (`/AcroForm`) once it is flattened: the signature fields and those of the widgets that [stay], by
 * object number, with the fields they belong to. Each field is visited once, as [FormFields] does, so a hostile tree
 * neither loops nor takes long. Called under the document lock.
 */
internal class FormRemains(private val document: PDFDocument, private val stay: Set<Int>) {
    /** Whether each field visited stays, by object number; one being visited does not, so a loop ends. */
    private val stays = HashMap<Int, Boolean>()

    /** Writes what stays of [form], of the document's [catalog]; a form with nothing left goes. */
    fun write(catalog: PDFObject, form: PDFObject) {
        val remaining = form.get("Fields").using { remaining(it, isSignature = false, depth = 0) }
        if (remaining == null) {
            catalog.delete("AcroForm")
            return
        }
        remaining.using { form.put("Fields", it) }
        XfaForms.drop(form)
        form.delete("NeedAppearances")
        form.get(CALCULATED).using { calculated ->
            if (!calculated.isArray) return
            document.newArray().using { array ->
                for (index in 0 until calculated.size()) {
                    calculated.get(index).using { if (it.isIndirect && stays[it.asIndirect()] == true) array.append(it) }
                }
                if (array.size() > 0) form.put(CALCULATED, array) else form.delete(CALCULATED)
            }
        }
    }

    /** Those of [fields] that stay, as a new array; null for none. */
    private fun remaining(fields: PDFObject, isSignature: Boolean, depth: Int): PDFObject? {
        val array = document.newArray()
        for (index in 0 until if (fields.isArray) fields.size() else 0) {
            fields.get(index).using { if (it.isDictionary && stays(it, isSignature, depth)) array.append(it) }
        }
        return array.takeIf { it.size() > 0 } ?: array.destroy().let { null }
    }

    private fun stays(field: PDFObject, inSignature: Boolean, depth: Int): Boolean {
        val number = if (field.isIndirect) field.asIndirect() else 0
        stays[number]?.let { return it }
        if (number > 0) stays[number] = false
        val isSignature = field.get("FT").using { type -> if (type.isNull) inSignature else FormValues.nameOf(type) == "Sig" }
        val result = field.get(KIDS).using { kids ->
            when {
                !kids.isArray || kids.size() == 0 -> isSignature || number in stay
                depth >= MAX_DEPTH -> true
                else -> remaining(kids, isSignature, depth + 1)?.using { left ->
                    if (left.size() != kids.size()) field.put(KIDS, left)
                    true
                } ?: false
            }
        }
        if (number > 0) stays[number] = result
        return result
    }

    private companion object {
        const val CALCULATED = "CO"
        const val KIDS = "Kids"

        /** Deeper than any real form. */
        const val MAX_DEPTH = 32
    }
}
