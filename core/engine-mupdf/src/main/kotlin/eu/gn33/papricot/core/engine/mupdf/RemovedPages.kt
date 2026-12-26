// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * Clears away what belonged to the pages of [document] that are [gone], by object number (docs/adr/0064-page-changes.md):
 * form fields shown nowhere else, their part of the structure, and what the pages held, so nothing that still refers to them
 * keeps it. What one of the [left] pages shows too stays. Called under the document lock, inside a journal operation.
 */
internal class RemovedPages(private val document: PDFDocument, private val gone: Set<Int>, private val left: Set<Int>) {
    /** The annotations of those pages, by object number, and among them the widgets. */
    private val annotations = HashSet<Int>()
    private val widgets = HashSet<Int>()

    /** What the pages and their annotations are called in the structure's list of parents. */
    private val structureKeys = HashSet<Int>()
    private val listed = ListedObjects(document)

    fun clear() {
        val haveAnnotations = gone.any { number ->
            document.newIndirect(number, 0).using { it.get("Annots").using { list -> list.isArray } }
        }
        val shared = if (haveAnnotations) sharedObjects() else emptySet()
        for (number in gone) numbered(number) { page -> collect(page, shared) }
        clearCollected()
    }

    /** Clears away the annotations numbered [numbers], which no page lists any more, as those of a page that is gone. */
    fun clearAnnotations(numbers: Set<Int>) {
        for (number in numbers) numbered(number, ::collectAnnotation)
        clearCollected()
    }

    private fun clearCollected() {
        document.withForm { catalog, form ->
            if (widgets.isNotEmpty() && form.isDictionary) removeFields(catalog, form)
            catalog.get("StructTreeRoot").using { root ->
                if (!root.isDictionary || structureKeys.isEmpty()) return@using
                RemovedStructure(document, gone, annotations, structureKeys).clear(root)
            }
        }
        for (number in annotations + gone) numbered(number, listed::empty)
    }

    private inline fun numbered(number: Int, block: (PDFObject) -> Unit) = document.newIndirect(number, 0).using(block)

    /** The pages left and what is on them, by object number: a file may show one annotation on several pages. */
    private fun sharedObjects(): Set<Int> = left.toHashSet().also { shared ->
        for (number in left) {
            numbered(number) { page ->
                page.get("Annots").using { list ->
                    for (index in 0 until if (list.isArray) list.size() else 0) {
                        list.get(index).using { if (it.isIndirect) shared += it.asIndirect() }
                    }
                }
            }
        }
    }

    private fun collect(page: PDFObject, shared: Set<Int>) {
        structureKey(page, "StructParents")
        page.get("Annots").using { list ->
            for (index in 0 until if (list.isArray) list.size() else 0) {
                list.get(index).using { annotation ->
                    if (!annotation.isIndirect || annotation.asIndirect() !in shared) collectAnnotation(annotation)
                }
            }
        }
    }

    private fun collectAnnotation(annotation: PDFObject) {
        if (!annotation.isDictionary) return
        structureKey(annotation, "StructParent")
        if (!annotation.isIndirect) return
        annotations += annotation.asIndirect()
        if (annotation.get("Subtype").using { it.isNamed("Widget") }) widgets += annotation.asIndirect()
    }

    private fun structureKey(holder: PDFObject, name: String) =
        holder.get(name).using { if (it.isNumber) structureKeys += it.asInteger() }

    /** Takes out the fields of the [widgets], and the fields above them with nothing left below. */
    private fun removeFields(catalog: PDFObject, form: PDFObject) {
        val removed = HashSet<Int>()
        listed.removeUpwards(widgets, "Parent", KIDS, removed)
        form.get("Fields").using { fields ->
            val left = listed.without(fields, removed) ?: return@using
            left.using { if (it.size() > 0) form.put("Fields", it) else catalog.delete("AcroForm") }
        }
        form.get("CO").using { order ->
            listed.without(order, removed)?.using { if (it.size() > 0) form.put("CO", it) else form.delete("CO") }
        }
        removed.forEach { number -> numbered(number, listed::empty) }
    }

    private companion object {
        const val KIDS = "Kids"
    }
}
