// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.api.LaterChanges

/**
 * What changed between the version of a document that was [signed] and the document [now]
 * (docs/adr/0062-signature-validation.md). It goes through everything the signed version is made of, from its catalog on,
 * and compares each object with the one that has its number now. A difference counts as [LaterChanges.Other] unless it is in
 * one of the few places a form is filled in, a document is signed or its details are kept.
 *
 * MuPDF's own check (`pdf_validate_signature`) compares each version only with the last state of an object, so it misses
 * what a later version covers up, and takes the page that a signature field was added to for tampered with.
 *
 * Must be called with exclusive use of both documents. [locks] are the fields the signature lets nobody change.
 */
internal class VersionComparison(
    private val signed: PDFDocument,
    private val now: PDFDocument,
    private val locks: FieldLocks,
    private val stop: () -> Boolean,
) {
    /** An object still to be compared; a difference in it is a change of the kind [counts]. */
    private data class Step(val number: Int, val counts: LaterChanges)

    private val steps = ArrayDeque<Step>()
    private val seen = HashSet<Step>()

    /** The fields of the signed version, by the number of their object. */
    private val fields = HashMap<Int, NamedField>()
    private var found = LaterChanges.None

    /** What changed, or [LaterChanges.Unknown] if [stop] said to give up, or a document turned out to be damaged. */
    fun compare(): LaterChanges {
        SignatureFields.forEach(signed) { field, _ -> true.also { field.number?.let { fields[it] = field } } }
        signed.trailer.using { before -> now.trailer.using { after -> compareTrailers(before, after) } }
        while (found < LaterChanges.Other) {
            val step = steps.removeLastOrNull() ?: break
            if (stop() || seen.size > MAX_OBJECTS) return LaterChanges.Unknown
            signed.numbered(step.number).using { before -> now.numbered(step.number).using { compareObjects(step, before, it) } }
        }
        return if (signed.wasRepaired() || now.wasRepaired()) LaterChanges.Unknown else found
    }

    private fun PDFDocument.numbered(number: Int) = newIndirect(number, 0)

    private fun changed(kind: LaterChanges) {
        found = maxOf(found, kind)
    }

    private fun compareTrailers(before: PDFObject, after: PDFObject) {
        before.pairs(after, "Info") { a, b -> compareValues(a, b, LaterChanges.Details) }
        before.pairs(after, "Root") { a, b ->
            if (a.text() != b.text()) return@pairs changed(LaterChanges.Other)
            // Gone through here, key by key, though signatures and others refer to it.
            LaterChanges.entries.forEach { seen += Step(a.asIndirect(), it) }
            forEachPair(a, b) { key, old, new ->
                when (key) {
                    "AcroForm" -> compareForms(old, new)
                    in DETAILS -> compareValues(old, new, LaterChanges.Details)
                    else -> compareValues(old, new, LaterChanges.Other)
                }
            }
        }
    }

    private fun compareForms(before: PDFObject, after: PDFObject) {
        // Signing a document without a form gives it one.
        forEachPair(before, after) { key, old, new ->
            when (key) {
                "Fields" -> compareLists(old, new)
                // It only says that there are signatures.
                "SigFlags" -> compareValues(old, new, LaterChanges.Details)
                in FORM_DETAILS -> compareValues(old, new, LaterChanges.Forms)
                else -> compareValues(old, new, LaterChanges.Other)
            }
        }
    }

    /** Compares two lists of fields or annotations: all in the first is still there, in its order, and only signature fields are new. */
    private fun compareLists(before: PDFObject, after: PDFObject) {
        val old = before.itemTexts()
        val new = after.itemTexts()
        if (old == null || new == null) return changed(LaterChanges.Other)
        var next = 0
        for (item in new) {
            if (next < old.size && item == old[next]) {
                enqueue(item, LaterChanges.Other)
                next++
            } else {
                changed(kindOfNew(item))
            }
        }
        if (next < old.size) changed(LaterChanges.Other)
    }

    /**
     * What it counts as that a list has [item] now: signing, if it is a signature field, or a widget of one, that the signed
     * version does not have, and no more than a detail if what is in it is a timestamp of the document.
     */
    private fun kindOfNew(item: String): LaterChanges {
        val number = numberIn(item) ?: return LaterChanges.Other
        val isNew = signed.numbered(number).using { it.contentText() == NO_OBJECT }
        return now.numbered(number).using { field ->
            val isWidget = field.isDictionary && field.get("Subtype").using { it.isNull || it.isNamed("Widget") }
            when {
                !isNew || !isWidget || !field.getInheritable("FT").using { it.isNamed("Sig") } -> LaterChanges.Other
                field.getInheritable("V").using { value -> value.get("Type").using { it.isNamed("DocTimeStamp") } } -> LaterChanges.Details
                else -> LaterChanges.Forms
            }
        }
    }

    /** Runs [block] on what each of two dictionaries has for each key; one that cannot be looked up is no key of what may change. */
    private fun forEachPair(before: PDFObject, after: PDFObject, block: (key: String, PDFObject, PDFObject) -> Unit) {
        val (plain, other) = (before.keyTexts() + after.keyTexts()).distinct().partition(::isPlain)
        for (key in plain.map { it.removePrefix("/") }) before.pairs(after, key) { old, new -> block(key, old, new) }
        if (other.isEmpty()) return
        val (old, new) = before.entryTexts() to after.entryTexts()
        for (key in other) {
            val held = old[key] ?: NO_OBJECT
            if (held != (new[key] ?: NO_OBJECT)) changed(LaterChanges.Other) else enqueue(held, LaterChanges.Other)
        }
    }

    /** Compares two values written in the same place, and later on what they refer to. */
    private fun compareValues(before: PDFObject, after: PDFObject, counts: LaterChanges) {
        val old = before.text()
        if (old != after.text()) changed(counts) else enqueue(old, counts)
    }

    private fun enqueue(text: String, counts: LaterChanges) {
        for (number in referencesIn(text)) {
            val step = Step(number, counts)
            if (seen.add(step)) steps.addLast(step)
        }
    }

    private fun compareObjects(step: Step, before: PDFObject, after: PDFObject) {
        val field = fields[step.number]
        val old = before.contentText()
        val new = after.contentText()
        when {
            // What a field shows may change even where the field itself is as it was, so it is gone through by key.
            field != null && step.counts == LaterChanges.Other -> compareFields(field, before, after)
            before.isDictionary && before.get("Type").using { it.isNamed("Page") } -> comparePages(before, after)
            old != new -> changed(step.counts)
            else -> {
                if (before.isStream != after.isStream || (before.isStream && !sameStreams(before, after))) changed(step.counts)
                enqueue(old, step.counts)
            }
        }
    }

    /** Only what a field holds and how that looks may change, unless it is locked or was signed already. */
    private fun compareFields(field: NamedField, before: PDFObject, after: PDFObject) {
        if (!after.isDictionary) return changed(LaterChanges.Other)
        val isFixed = field.isSigned || locks.lock(field.name)
        forEachPair(before, after) { key, old, new ->
            when {
                isFixed || key !in FILLED_IN -> compareValues(old, new, LaterChanges.Other)
                key == "AP" -> compareValues(old, new, LaterChanges.Forms)
                // A signature's value refers back to the whole document.
                old.text() != new.text() || old.contentText() != new.contentText() -> changed(LaterChanges.Forms)
            }
        }
    }

    private fun comparePages(before: PDFObject, after: PDFObject) {
        if (!after.isDictionary) return changed(LaterChanges.Other)
        forEachPair(before, after) { key, old, new ->
            if (key == "Annots") compareLists(old, new) else compareValues(old, new, LaterChanges.Other)
        }
    }

    private companion object {
        /** More than any real document has. */
        private const val MAX_OBJECTS = 5_000_000

        /** What the catalog keeps besides the document itself. */
        private val DETAILS = setOf("DSS", "Extensions", "Metadata", "MarkInfo", "Version")

        /** What the form says about how its fields look, which filling them in may change. */
        private val FORM_DETAILS = setOf("DR", "DA", "Q", "NeedAppearances")

        /** What filling a field in changes. `/I` and `/TI` go with the value of a choice. */
        private val FILLED_IN = setOf("V", "AP", "AS", "F", "DA", "Q", "Ff", "Type", "I", "TI")
    }
}
