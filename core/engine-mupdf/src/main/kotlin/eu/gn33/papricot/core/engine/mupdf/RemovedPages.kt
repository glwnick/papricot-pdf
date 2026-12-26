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

    fun clear() {
        val haveAnnotations = gone.any { number ->
            document.newIndirect(
                number,
                0
            ).using { it.get("Annots").using { list -> list.isArray } }
        }
        val shared = if (haveAnnotations) sharedObjects() else emptySet()
        for (number in gone) numbered(number) { page -> collect(page, shared) }
        document.withForm { catalog, form ->
            if (widgets.isNotEmpty() && form.isDictionary) removeFields(catalog, form)
            catalog.get("StructTreeRoot").using { if (it.isDictionary && structureKeys.isNotEmpty()) removeStructure(it) }
        }
        for (number in annotations + gone) numbered(number, ::empty)
    }

    private inline fun numbered(number: Int, block: (PDFObject) -> Unit) = document.newIndirect(number, 0).using(block)

    /** The pages left and what is on them, by object number: a file may show one annotation on several pages. */
    private fun sharedObjects(): Set<Int> = left.toHashSet().also { shared ->
        for (number in left) {
            numbered(number) { page ->
                page.get("Annots").using { list ->
                    for (index in 0 until if (list.isArray) list.size() else 0) list.get(
                        index
                    ).using { if (it.isIndirect) shared += it.asIndirect() }
                }
            }
        }
    }

    private fun collect(page: PDFObject, shared: Set<Int>) {
        structureKey(page, "StructParents")
        page.get("Annots").using { list ->
            for (index in 0 until if (list.isArray) list.size() else 0) {
                list.get(index).using { annotation ->
                    if (!annotation.isDictionary || annotation.isIndirect && annotation.asIndirect() in shared) return@using
                    structureKey(annotation, "StructParent")
                    if (!annotation.isIndirect) return@using
                    annotations += annotation.asIndirect()
                    if (annotation.get("Subtype").using { it.isNamed("Widget") }) widgets += annotation.asIndirect()
                }
            }
        }
    }

    private fun structureKey(holder: PDFObject, name: String) =
        holder.get(name).using { if (it.isNumber) structureKeys += it.asInteger() }

    /** Takes out the fields of the [widgets], and the fields above them with nothing left below. */
    private fun removeFields(catalog: PDFObject, form: PDFObject) {
        val removed = HashSet<Int>()
        removeUpwards(widgets, "Parent", KIDS, removed)
        form.get("Fields").using { fields ->
            val left = without(fields, removed) ?: return@using
            left.using { if (it.size() > 0) form.put("Fields", it) else catalog.delete("AcroForm") }
        }
        form.get("CO").using { order ->
            without(order, removed)?.using { if (it.size() > 0) form.put("CO", it) else form.delete("CO") }
        }
        removed.forEach { number -> numbered(number, ::empty) }
    }

    /**
     * Takes the objects [first] out of the lists ([list]) of those above them ([above]), and then those with nothing left in
     * theirs, a level at a time, each list written once for each. All that goes is added to [removed].
     */
    private fun removeUpwards(first: Set<Int>, above: String, list: String, removed: MutableSet<Int>) {
        var going = first
        while (going.isNotEmpty()) {
            removed += going
            val parents = LinkedHashSet<Int>()
            for (number in going) {
                numbered(number) { it.get(above).using { up -> if (up.isDictionary && up.isIndirect) parents += up.asIndirect() } }
            }
            going = parents.filterTo(HashSet()) { number ->
                number !in removed && document.newIndirect(number, 0).using { isEmptied(it, list, removed) }
            }
        }
    }

    /** Takes [removed] out of [parent]'s [list]; returns whether nothing is left of it, though something was. */
    private fun isEmptied(parent: PDFObject, list: String, removed: Set<Int>): Boolean = parent.get(list).using { items ->
        if (items.isIndirect && !items.isArray || items.isDictionary) return@using items.isIndirect && items.asIndirect() in removed
        val left = without(items, removed) ?: return@using false
        left.using {
            parent.put(list, it)
            it.size() == 0
        }
    }

    /** What is left of [list] without the objects [removed]; null if none of them is in it. */
    private fun without(list: PDFObject, removed: Set<Int>): PDFObject? {
        if (!list.isArray) return null
        val left = document.newArray()
        for (index in 0 until list.size()) list.get(index).using { if (!it.isIndirect || it.asIndirect() !in removed) left.append(it) }
        return if (left.size() < list.size()) left else left.destroy().let { null }
    }

    /** Takes the content of the pages out of the structure under [root], and its elements with nothing else in them. */
    private fun removeStructure(root: PDFObject) {
        val elements = LinkedHashSet<Int>()
        root.get("ParentTree").using { parents ->
            if (!parents.isDictionary) return@using
            val left = KeyedTree(document, "Nums").prune(parents) { key, value ->
                val stays = !key.isNumber || key.asInteger() !in structureKeys
                if (!stays) elements += elementsIn(value)
                stays
            }
            if (!left) root.delete("ParentTree")
        }
        val emptied = elements.filterTo(
            HashSet()
        ) { number -> document.newIndirect(number, 0).using { it.isDictionary && isEmptiedOfContent(it) } }
        val removed = HashSet<Int>()
        removeUpwards(emptied, "P", CONTENT, removed)
        if (root.isIndirect && root.asIndirect() in removed) {
            removed -= root.asIndirect()
            root.forget(CONTENT)
        }
        root.get("IDTree").using { ids ->
            if (!ids.isDictionary) return@using
            if (!KeyedTree(
                    document,
                    "Names"
                ).prune(ids) { _, value -> !value.isIndirect || value.asIndirect() !in removed }
            ) {
                root.delete("IDTree")
            }
        }
        removed.forEach { number -> numbered(number, ::empty) }
    }

    /** The elements the list of parents names for a page (an array, by its marked content) or for an annotation (one). */
    private fun elementsIn(value: PDFObject): List<Int> = when {
        value.isArray -> (0 until value.size()).mapNotNull { index ->
            value.get(
                index
            ).using { if (it.isIndirect && it.isDictionary) it.asIndirect() else null }
        }
        value.isIndirect && value.isDictionary -> listOf(value.asIndirect())
        else -> emptyList()
    }

    /** Takes what [element] holds on the pages out of it; returns whether nothing is left in it. */
    private fun isEmptiedOfContent(element: PDFObject): Boolean {
        val isOnGone = element.get(PAGE).using { !it.isIndirect || it.asIndirect() in gone }
        val isEmpty = element.get(CONTENT).using { content ->
            if (!content.isArray) {
                val goes = isContentGone(content, isOnGone)
                if (goes) element.forget(CONTENT)
                return@using goes
            }
            document.newArray().using { left ->
                for (index in 0 until content.size()) content.get(index).using { if (!isContentGone(it, isOnGone)) left.append(it) }
                if (left.size() < content.size()) element.put(CONTENT, left)
                left.size() == 0
            }
        }
        if (!isEmpty && element.get(PAGE).using { it.isIndirect } && isOnGone) element.delete(PAGE)
        return isEmpty
    }

    /** Whether [item] of an element is marked content, or an annotation, of a page that is gone; [byDefault] if it does not say. */
    private fun isContentGone(item: PDFObject, byDefault: Boolean): Boolean = when {
        item.isNumber -> byDefault
        item.isDictionary && item.get("Type").using { type -> type.isNamed("MCR") || type.isNamed("OBJR") } ->
            item.get("Obj").using { it.isIndirect && it.asIndirect() in annotations } ||
                item.get(PAGE).using { if (it.isIndirect) it.asIndirect() in gone else byDefault }
        else -> item.isNull
    }

    /** Takes everything out of [dictionary], which nothing shows any more, though something may still refer to it. */
    private fun empty(dictionary: PDFObject) {
        for (key in dictionary.keyList()) key.using(dictionary::delete)
    }

    private companion object {
        const val KIDS = "Kids"
        const val CONTENT = "K"
        const val PAGE = "Pg"
    }
}
