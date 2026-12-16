// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * Counts the signature fields of a PDF: the widgets in its form's field tree (`/AcroForm /Fields`, through `/Kids`)
 * whose field type, inherited as fields inherit it, is `/Sig`, as MuPDF's `pdf_count_signatures` counts them.
 *
 * MuPDF walks every path through the tree, so a field listed twice by each of its parents is visited once for each
 * path, two to the power of the tree's depth: a 2 KB file took half a minute to open. This visits each field once, and
 * bounds depth and size, so a hostile tree can neither loop nor take long.
 */
internal class SignatureFields private constructor() {
    private val seen = HashSet<Int>()
    private val objects = mutableListOf<PDFObject>()
    private var visited = 0
    private var count = 0

    private fun walk(fields: PDFObject, inherited: String?, depth: Int) {
        if (depth > MAX_DEPTH || !fields.isArray) return
        for (index in 0 until fields.size()) {
            if (visited >= MAX_FIELDS) return
            val field = fields.child(index)
            // A field reached twice, by another path or a loop back up the tree, is counted once.
            val unseen = !field.isIndirect || seen.add(field.asIndirect())
            if (unseen && field.isDictionary) visit(field, inherited, depth)
        }
    }

    private fun visit(field: PDFObject, inherited: String?, depth: Int) {
        visited++
        val own = field.child("FT")
        val type = if (own.isName) own.asName() else inherited
        if (type == SIG && field.child("Type").isName(ANNOT) && field.child("Subtype").isName(WIDGET)) count++
        walk(field.child("Kids"), type, depth + 1)
    }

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
        private const val ANNOT = "Annot"
        private const val WIDGET = "Widget"

        /**
         * The number of signature fields in [document], counted up to where an object of the tree cannot be read.
         * Must be called with exclusive use of [document].
         */
        fun count(document: PDFDocument): Int {
            val walk = SignatureFields()
            try {
                val trailer = document.trailer.also(walk.objects::add)
                val fields = with(walk) { trailer.child("Root").child("AcroForm").child("Fields") }
                walk.walk(fields, inherited = null, depth = 0)
            } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") damaged: RuntimeException) {
                // MuPDF reports a broken object as a RuntimeException; the fields before it still count.
            } finally {
                walk.objects.forEach { it.destroy() }
            }
            return walk.count
        }
    }
}
