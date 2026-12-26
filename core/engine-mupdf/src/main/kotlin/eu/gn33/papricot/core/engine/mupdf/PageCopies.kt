// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * Makes copies of pages of [document] in the same document (docs/adr/0064-page-changes.md): the content and what it uses are
 * shared, as no edit changes a stream in place, and annotations and form fields are copied. Called under the document lock,
 * inside a journal operation.
 */
internal class PageCopies(private val document: PDFDocument) {
    private val fields = FieldCopies(document)

    /** The object numbers of the annotations copied so far, in order. */
    val ids: List<Int> field = mutableListOf()

    /** A copy of [page] as it is, but for where it is in the document; its annotations are the same objects. */
    fun plainCopyOf(page: PDFObject): PDFObject = ObjectCopies.dictionaryOf(document, page, without = TIED + "Parent").using { copy ->
        page.get("Parent").using { copy.put("Parent", it) }
        document.addOwnObject(copy)
    }

    /** A copy of [page] with annotations and fields of its own, not yet in the page tree; the caller lets it go. */
    fun copyOf(page: PDFObject): PDFObject {
        val made = ObjectCopies.dictionaryOf(document, page, without = TIED + "Parent" + ANNOTATIONS).using { copy ->
            for (key in PageInheritance.KEYS) {
                if (copy.get(key).using { !it.isNull }) continue
                page.getInheritable(key).using { found -> if (!found.isNull) found.withCopy(document) { copy.put(key, it) } }
            }
            document.addOwnObject(copy)
        }
        page.get(ANNOTATIONS).using { if (it.isArray && it.size() > 0) copyAnnotations(page, it, made) }
        return made
    }

    private fun copyAnnotations(page: PDFObject, annotations: PDFObject, copy: PDFObject) {
        val renumbered = HashMap<Int, PDFObject>()
        try {
            renumbered[page.asIndirect()] = document.newIndirect(copy.asIndirect(), 0)
            for (index in 0 until annotations.size()) {
                annotations.get(index).using {
                    val isNew = it.isIndirect && it.isDictionary && it.asIndirect() !in renumbered
                    if (isNew) renumbered[it.asIndirect()] = document.createObject()
                }
            }
            document.newArray().using { list ->
                for (index in 0 until annotations.size()) {
                    annotations.get(index).using { original ->
                        if (original.isDictionary) {
                            annotationOf(original, renumbered).using { made ->
                                val place = if (original.isIndirect) renumbered.getValue(original.asIndirect()) else null
                                place?.writeObject(made)
                                if (place != null) ids += place.asIndirect()
                                fields.add(original, place)
                                list.append(place ?: made)
                            }
                        }
                    }
                }
                copy.put(ANNOTATIONS, list)
            }
            fields.finishPage()
        } finally {
            renumbered.values.forEach { it.destroy() }
        }
    }

    private fun annotationOf(original: PDFObject, renumbered: Map<Int, PDFObject>): PDFObject {
        val left = mutableSetOf("StructParent", APPEARANCES, "Parent")
        // One that is not on the page itself belongs to the original.
        for (key in listOf("Popup", "IRT")) {
            original.get(key).using { if (it.isIndirect && it.asIndirect() !in renumbered) left += key }
        }
        return ObjectCopies.dictionaryOf(document, original, renumbered, left).also { made ->
            if (original.get("Subtype").using { it.isNamed("Popup") }) {
                original.get("Parent").using { parent -> parent.withCopy(document, renumbered) { if (!it.isNull) made.put("Parent", it) } }
            }
            original.get(APPEARANCES).using { if (it.isDictionary) appearancesOf(it).using { own -> made.put(APPEARANCES, own) } }
        }
    }

    /** A copy of [appearances] with streams of its own, which MuPDF writes again in place if they are new in this session. */
    private fun appearancesOf(appearances: PDFObject): PDFObject = document.newDictionary().also { copy ->
        for (key in appearances) {
            key.using {
                appearances.get(key).using { look ->
                    when {
                        look.isStream -> streamOf(look).using { copy.put(key, it) }
                        look.isDictionary -> statesOf(look).using { copy.put(key, it) }
                    }
                }
            }
        }
    }

    private fun statesOf(states: PDFObject): PDFObject = document.newDictionary().also { copy ->
        for (state in states) {
            state.using { states.get(state).using { look -> if (look.isStream) streamOf(look).using { copy.put(state, it) } } }
        }
    }

    private fun streamOf(stream: PDFObject): PDFObject = ObjectCopies.dictionaryOf(
        document,
        stream,
        without = setOf("StructParent", "StructParents")
    ).using { dictionary ->
        val bytes = stream.readRawStreamBuffer()
        try {
            document.addRawStream(bytes, dictionary)
        } finally {
            bytes.destroy()
        }
    }

    private companion object {
        const val ANNOTATIONS = "Annots"
        const val APPEARANCES = "AP"

        /** What ties a page to its place in the structure and in article threads, which stay the original's. */
        val TIED = setOf("StructParents", "B")
    }
}

/**
 * Gives the widgets of copied pages fields of their own, next to the ones they were copied from and under a new name, so the
 * copy is filled in by itself. A copied signature field is not signed, and calculations stay with the original fields, as
 * they name what they add up.
 */
internal class FieldCopies(private val document: PDFDocument) {
    /** The copies of fields whose widgets are objects of their own, by the number of the original, with their new widgets. */
    private val copied = LinkedHashMap<Int, PDFObject>()
    private val names = HashMap<Int, MutableSet<String>>()

    /** Ties the copy of the widget [original], held at [place], to a field; anything but a widget is left alone. */
    fun add(original: PDFObject, place: PDFObject?) {
        if (place == null || !original.get("Subtype").using { it.isNamed("Widget") }) return
        val isSignature = original.getInheritable("FT").using { it.isNamed("Sig") }
        if (isSignature) place.forget(VALUE)
        // The look of a signed field says that it is signed.
        if (isSignature && original.getInheritable(VALUE).using { !it.isNull }) place.forget("AP")
        withoutCalculation(place)
        if (original.get(NAME).using { !it.isNull }) {
            original.get(PARENT).using { parent -> join(place, parent, original) }
            return
        }
        namedAbove(original)?.using { field ->
            val copy = copied.getOrPut(field.asIndirect()) { copyOf(field, isSignature) }
            place.put(PARENT, copy)
            copy.get(KIDS).using { it.append(place) }
        }
    }

    /** Called once every widget of a page is added, so the copies of two pages are fields of their own. */
    fun finishPage() {
        for (field in copied.values) {
            dropMissingState(field)
            field.destroy()
        }
        copied.clear()
    }

    private fun copyOf(field: PDFObject, isSignature: Boolean): PDFObject {
        val without = setOf(KIDS, PARENT) + if (isSignature) setOf(VALUE) else emptySet()
        val copy = ObjectCopies.dictionaryOf(document, field, without = without).using { made ->
            document.newArray().using { made.put(KIDS, it) }
            document.addOwnObject(made)
        }
        withoutCalculation(copy)
        field.get(PARENT).using { parent -> join(copy, parent, field) }
        return copy
    }

    /** Lists [field] under [parent], or in the form itself, with a name nothing else there has, made of that of [original]. */
    private fun join(field: PDFObject, parent: PDFObject, original: PDFObject) = document.withForm { _, form ->
        val inParent = parent.isDictionary && parent.isIndirect
        (if (inParent) parent.get(KIDS) else form.get("Fields")).using { siblings ->
            if (!siblings.isArray) return@withForm
            val taken = names.getOrPut(if (inParent) parent.asIndirect() else 0) { namesIn(siblings) }
            val name = original.get(NAME).using { if (it.isString) it.asString().orEmpty() else "" }
            val own = generateSequence(2) { it + 1 }.map { "$name $it" }.first { it !in taken }
            taken += own
            document.newString(own).using { field.put(NAME, it) }
            if (inParent) field.put(PARENT, parent)
            siblings.append(field)
        }
    }

    private fun namesIn(fields: PDFObject): MutableSet<String> = (0 until fields.size()).mapNotNullTo(HashSet()) { index ->
        fields.get(index).using { field -> field.get(NAME).using { if (it.isString) it.asString() else null } }
    }

    /** The field [widget] belongs to: the nearest above it with a name, if it is an object of its own. */
    private fun namedAbove(widget: PDFObject): PDFObject? {
        var field = widget.get(PARENT)
        repeat(MAX_PARENTS) {
            if (field.isDictionary && field.isIndirect && field.get(NAME).using { !it.isNull }) return field
            val above = field.get(PARENT)
            field.destroy()
            field = above
        }
        field.destroy()
        return null
    }

    private fun withoutCalculation(field: PDFObject) = field.get(ACTIONS).using { actions ->
        if (actions.isDictionary && actions.get(CALCULATE).using { !it.isNull }) {
            ObjectCopies.dictionaryOf(document, actions, without = setOf(CALCULATE)).using { field.put(ACTIONS, it) }
        }
    }

    /** A group of buttons whose chosen one is not on the copied page has none chosen. */
    private fun dropMissingState(field: PDFObject) {
        if (!field.getInheritable("FT").using { it.isNamed("Btn") }) return
        val value = field.get(VALUE).using { FormValues.nameOf(it) } ?: return
        val isShown = field.get(KIDS).using { kids ->
            (0 until kids.size()).any { index -> kids.get(index).using { kid -> kid.get("AS").using { it.isNamed(value) } } }
        }
        if (!isShown) field.forget(VALUE)
    }

    private companion object {
        const val NAME = "T"
        const val VALUE = "V"
        const val KIDS = "Kids"
        const val PARENT = "Parent"
        const val ACTIONS = "AA"
        const val CALCULATE = "C"
        const val MAX_PARENTS = 32
    }
}
