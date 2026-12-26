// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.model.Certification

/**
 * How many widgets a form has: [signatures], at least as many as the [signed] fields, those of fields a reader can fill in
 * ([fillable]), and those of empty signature fields a reader can sign ([signable]). [certification] is what the strictest of
 * its signatures allows to change, if any certifies the document.
 */
internal data class FieldCounts(
    val signatures: Int = 0,
    val signed: Int = 0,
    val fillable: Int = 0,
    val signable: Int = 0,
    val certification: Certification? = null,
)

/**
 * Counts the widgets in a PDF's form field tree (`/AcroForm /Fields`, through `/Kids`) by their field's type and flags,
 * inherited as fields inherit them: those whose type is `/Sig`, and those of text fields, checkboxes, radio buttons and
 * choices that are not read-only, unless hidden, as the page's form leaves those out. The signed fields, those with a value
 * (`/V`), are counted themselves, with a widget or without, as an edit breaks a signature that shows nowhere too.
 *
 * MuPDF walks every path through the tree, so a field listed twice by each of its parents is visited once for each
 * path, two to the power of the tree's depth: a 2 KB file took half a minute to open. This visits each field once, and
 * bounds depth and size, so a hostile tree can neither loop nor take long.
 */
internal class FormFields private constructor(document: PDFDocument) {
    private val seen = HashSet<Int>()
    private val objects = mutableListOf<PDFObject>()
    private var visited = 0
    private var counts = FieldCounts()

    // Compared as MuPDF's own names, which takes a tenth of reading each field's names as text: forms have thousands.
    private val types = listOf(TEXT, BUTTON, CHOICE, SIG).map { it to document.newName(it).also(objects::add) }
    private val widget = document.newName(WIDGET).also(objects::add)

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
        val type = typeOf(own) ?: inherited.type
        // Only a signature's value counts, its own or that of a parent that leaves the type to its children.
        val value = if (type == SIG || type == null) field.child("V").takeIf { it.isDictionary } else null
        val here = Inherited(
            type = type,
            flags = if (flags.isNumber) flags.asInteger() else inherited.flags,
            hasValue = value != null || inherited.hasValue,
        )
        if (type == SIG && value != null) {
            counts = counts.copy(signed = counts.signed + 1)
            certificationBy(value)?.let(::certify)
        }
        if (field.child("Subtype").isSame(widget)) count(here, shown(field))
        walk(field.child("Kids"), here, depth + 1)
    }

    /** The field type [name] stands for, "" for one there is not, or null if it is no name. */
    private fun typeOf(name: PDFObject): String? = when {
        !name.isName -> null
        else -> types.firstOrNull { (_, type) -> name.isSame(type) }?.first.orEmpty()
    }

    /** Whether this is the name [name], itself or through a reference. */
    private fun PDFObject.isSame(name: PDFObject): Boolean =
        equals(name) || isIndirect && resolve().also(objects::add).equals(name)

    /** Counts a widget of a field with [field]'s type and flags; one a reader can use only if it is [shown]. */
    private fun count(field: Inherited, shown: Boolean) {
        val usable = shown && field.flags and READ_ONLY == 0
        counts = when (field.type) {
            SIG -> counts.copy(
                signatures = counts.signatures + 1,
                signable = counts.signable + if (usable && !field.hasValue) 1 else 0,
            )
            TEXT, CHOICE -> if (usable) counts.copy(fillable = counts.fillable + 1) else counts
            BUTTON -> if (usable && field.flags and PUSH_BUTTON == 0) counts.copy(fillable = counts.fillable + 1) else counts
            else -> counts
        }
    }

    private fun certify(certification: Certification) {
        val strictest = listOfNotNull(counts.certification, certification).min()
        counts = counts.copy(certification = strictest)
    }

    /** What [signature] allows to change after it, if it certifies the document: its `DocMDP` transform's `/P`. */
    private fun certificationBy(signature: PDFObject): Certification? {
        val references = signature.child("Reference")
        if (!references.isArray) return null
        val certifying = (0 until minOf(references.size(), MAX_REFERENCES)).map { references.child(it) }
            .firstOrNull { it.isDictionary && it.child("TransformMethod").isNamed("DocMDP") } ?: return null
        val allowed = certifying.child("TransformParams").child("P")
        return when (if (allowed.isNumber) allowed.asInteger() else 0) {
            1 -> Certification.NoChanges
            ANNOTATIONS_ALLOWED -> Certification.FormsAndAnnotations
            // What the format says of one that names nothing.
            else -> Certification.Forms
        }
    }

    /** Whether a widget is shown: neither hidden nor kept off screens by its annotation flags. */
    private fun shown(widget: PDFObject): Boolean {
        val flags = widget.child("F")
        return !flags.isNumber || flags.asInteger() and (HIDDEN or NO_VIEW) == 0
    }

    /** A field's type, flags and whether it has a signature's value, as its own or its parent's. */
    private data class Inherited(val type: String? = null, val flags: Int = 0, val hasValue: Boolean = false)

    /** Objects are freed explicitly, under the document lock, rather than by finalizers on another thread. */
    private fun PDFObject.child(name: String): PDFObject = get(name).also(objects::add)

    private fun PDFObject.child(index: Int): PDFObject = get(index).also(objects::add)

    companion object {
        /** Deeper than any real form; MuPDF's own forms are two levels deep. */
        private const val MAX_DEPTH = 32

        /** Far more fields than any real form has. */
        private const val MAX_FIELDS = 100_000

        /** More than one is unheard of. */
        private const val MAX_REFERENCES = 16

        /** `/P` where annotations may change as well. */
        private const val ANNOTATIONS_ALLOWED = 3
        private const val SIG = "Sig"
        private const val TEXT = "Tx"
        private const val CHOICE = "Ch"
        private const val BUTTON = "Btn"
        private const val READ_ONLY = 1
        private const val PUSH_BUTTON = 1 shl 16
        private const val HIDDEN = 1 shl 1
        private const val NO_VIEW = 1 shl 5
        private const val WIDGET = "Widget"

        /**
         * The widgets of [document]'s form, counted up to where an object of the tree cannot be read. Must be called
         * with exclusive use of [document].
         */
        fun count(document: PDFDocument): FieldCounts {
            val walk = FormFields(document)
            try {
                val trailer = document.trailer.also(walk.objects::add)
                val fields = with(walk) { trailer.child("Root").child("AcroForm").child("Fields") }
                walk.walk(fields, Inherited(), depth = 0)
            } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") damaged: RuntimeException) {
                // MuPDF reports a broken object as a RuntimeException; the fields before it still count.
            } finally {
                walk.objects.forEach { it.destroy() }
            }
            // A signed field with no widget is a signature field all the same.
            return walk.counts.run { copy(signatures = maxOf(signatures, signed)) }
        }
    }
}
