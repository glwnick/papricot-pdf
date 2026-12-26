// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * Takes what lay on pages that are [gone], and [annotations] that are, by object number, out of the structure that describes
 * [document], where they are called [keys]. Called under the document lock, inside a journal operation.
 */
internal class RemovedStructure(
    private val document: PDFDocument,
    private val gone: Set<Int>,
    private val annotations: Set<Int>,
    private val keys: Set<Int>,
) {
    private val listed = ListedObjects(document)

    /** Takes them out of the structure under [root], and its elements with nothing else in them. */
    fun clear(root: PDFObject) {
        val elements = LinkedHashSet<Int>()
        root.get("ParentTree").using { parents ->
            if (!parents.isDictionary) return@using
            val left = KeyedTree(document, "Nums").prune(parents) { key, value ->
                val stays = !key.isNumber || key.asInteger() !in keys
                if (!stays) elements += elementsIn(value)
                stays
            }
            if (!left) root.delete("ParentTree")
        }
        val emptied = elements.filterTo(HashSet()) { number ->
            document.newIndirect(number, 0).using { it.isDictionary && isEmptiedOfContent(it) }
        }
        val removed = HashSet<Int>()
        listed.removeUpwards(emptied, "P", CONTENT, removed)
        if (root.isIndirect && root.asIndirect() in removed) {
            removed -= root.asIndirect()
            root.forget(CONTENT)
        }
        root.get("IDTree").using { ids ->
            if (!ids.isDictionary) return@using
            val left = KeyedTree(document, "Names").prune(ids) { _, value -> !value.isIndirect || value.asIndirect() !in removed }
            if (!left) root.delete("IDTree")
        }
        removed.forEach { number -> document.newIndirect(number, 0).using(listed::empty) }
    }

    /** The elements the list of parents names for a page (an array, by its marked content) or for an annotation (one). */
    private fun elementsIn(value: PDFObject): List<Int> = when {
        value.isArray -> (0 until value.size()).mapNotNull { index ->
            value.get(index).using { if (it.isIndirect && it.isDictionary) it.asIndirect() else null }
        }
        value.isIndirect && value.isDictionary -> listOf(value.asIndirect())
        else -> emptyList()
    }

    /** Takes what [element] holds on the pages out of it; returns whether nothing is left in it. */
    private fun isEmptiedOfContent(element: PDFObject): Boolean {
        val isOnGone = gone.isNotEmpty() && element.get(PAGE).using { !it.isIndirect || it.asIndirect() in gone }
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

    private companion object {
        const val CONTENT = "K"
        const val PAGE = "Pg"
    }
}
