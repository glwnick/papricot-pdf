// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * How many widgets a form has: [signatures], signed or not, those of fields a reader can fill in ([fillable]), and those of
 * empty signature fields a reader can sign ([signable]).
 */
internal data class FieldCounts(val signatures: Int = 0, val fillable: Int = 0, val signable: Int = 0)

/**
 * Counts the widgets in a PDF's form field tree (`/AcroForm /Fields`, through `/Kids`) by their field's type and flags,
 * inherited as fields inherit them: those whose type is `/Sig`, as MuPDF's `pdf_count_signatures` counts them, and
 * those of text fields, checkboxes, radio buttons and choices that are not read-only, unless hidden, as the page's
 * form leaves those out; a signature field is signed once it has a value (`/V`).
 *
 * MuPDF walks every path through the tree, so a field listed twice by each of its parents is visited once for each
 * path, two to the power of the tree's depth: a 2 KB file took half a minute to open. This visits each field once, and
 * bounds depth and size, so a hostile tree can neither loop nor take long.
 */
internal class FormFields private constructor() {
    private val seen = HashSet<Int>()
    private val objects = mutableListOf<PDFObject>()
    private var visited = 0
    private var signatures = 0
    private var fillable = 0
    private var signable = 0

    private fun walk(fields: PDFObject, inherited: Inherited, depth: Int) {
        if (depth > MAX_DEPTH || !fields.isArray) return
        for (index in 0 until fields.size()) {
            if (visited >= MAX_FIELDS) return
            val field = fields.child(index)
            // A field reached twice, by another path or a loop back up the tree, is counted once.
            val unseen = !field.isIndirect || seen.add(field.asIndirect())
            if (unseen && field.isDictionary) visit(field, inherited, depth)
        }
    }

    private fun visit(field: PDFObject, inherited: Inherited, depth: Int) {
        visited++
        val own = field.child("FT")
        val flags = field.child("Ff")
        val here = Inherited(
            type = if (own.isName) own.asName() else inherited.type,
            flags = if (flags.isNumber) flags.asInteger() else inherited.flags,
            hasValue = field.child("V").isDictionary || inherited.hasValue,
        )
        if (field.child("Subtype").isName(WIDGET)) count(here, field.child("Type").isName(ANNOT), shown(field))
        walk(field.child("Kids"), here, depth + 1)
    }

    /**
     * Counts a widget of a field with [field]'s type and flags: a signature's only if it says it is an annotation, a
     * fillable field's only if it is [shown].
     */
    private fun count(field: Inherited, saysAnnotation: Boolean, shown: Boolean) {
        when (field.type) {
            SIG -> if (saysAnnotation) {
                signatures++
                if (shown && field.flags and READ_ONLY == 0 && !field.hasValue) signable++
            }
            TEXT, CHOICE -> if (shown && field.flags and READ_ONLY == 0) fillable++
            BUTTON -> if (shown && field.flags and (READ_ONLY or PUSH_BUTTON) == 0) fillable++
        }
    }

    /** Whether a widget is shown: neither hidden nor kept off screens by its annotation flags. */
    private fun shown(widget: PDFObject): Boolean {
        val flags = widget.child("F")
        return !flags.isNumber || flags.asInteger() and (HIDDEN or NO_VIEW) == 0
    }

    /** A field's type, flags and whether it has a signature's value, as its own or its parent's. */
    private data class Inherited(val type: String? = null, val flags: Int = 0, val hasValue: Boolean = false)

    private fun PDFObject.isName(name: String) = isName && asName() == name

    /** Objects are freed explicitly, under the document lock, rather than by finalizers on another thread. */
    private fun PDFObject.child(name: String): PDFObject = get(name).also(objects::add)

    private fun PDFObject.child(index: Int): PDFObject = get(index).also(objects::add)

    companion object {
        /** Deeper than any real form; MuPDF's own forms are two levels deep. */
        private const val MAX_DEPTH = 32

        /** Far more fields than any real form has. */
        private const val MAX_FIELDS = 100_000
        private const val SIG = "Sig"
        private const val TEXT = "Tx"
        private const val CHOICE = "Ch"
        private const val BUTTON = "Btn"
        private const val READ_ONLY = 1
        private const val PUSH_BUTTON = 1 shl 16
        private const val HIDDEN = 1 shl 1
        private const val NO_VIEW = 1 shl 5
        private const val ANNOT = "Annot"
        private const val WIDGET = "Widget"

        /**
         * The widgets of [document]'s form, counted up to where an object of the tree cannot be read. Must be called
         * with exclusive use of [document].
         */
        fun count(document: PDFDocument): FieldCounts {
            val walk = FormFields()
            try {
                val trailer = document.trailer.also(walk.objects::add)
                val fields = with(walk) { trailer.child("Root").child("AcroForm").child("Fields") }
                walk.walk(fields, Inherited(), depth = 0)
            } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") damaged: RuntimeException) {
                // MuPDF reports a broken object as a RuntimeException; the fields before it still count.
            } finally {
                walk.objects.forEach { it.destroy() }
            }
            return FieldCounts(walk.signatures, walk.fillable, walk.signable)
        }
    }
}
