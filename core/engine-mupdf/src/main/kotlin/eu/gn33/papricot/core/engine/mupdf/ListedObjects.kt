// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * Takes objects of [document] out of the lists that name them, and out of the file.
 * Called under the document lock, inside a journal operation.
 */
internal class ListedObjects(private val document: PDFDocument) {
    /**
     * Takes the objects [first] out of the lists ([list]) of those above them ([above]), and then those with nothing left in
     * theirs, a level at a time, each list written once for each. All that goes is added to [removed].
     */
    fun removeUpwards(first: Set<Int>, above: String, list: String, removed: MutableSet<Int>) {
        var going = first
        while (going.isNotEmpty()) {
            removed += going
            val parents = LinkedHashSet<Int>()
            for (number in going) {
                document.newIndirect(number, 0).using { listed ->
                    listed.get(above).using { if (it.isDictionary && it.isIndirect) parents += it.asIndirect() }
                }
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
    fun without(list: PDFObject, removed: Set<Int>): PDFObject? {
        if (!list.isArray) return null
        val left = document.newArray()
        for (index in 0 until list.size()) list.get(index).using { if (!it.isIndirect || it.asIndirect() !in removed) left.append(it) }
        return if (left.size() < list.size()) left else left.destroy().let { null }
    }

    /** Takes everything out of [dictionary], which nothing shows any more, though something may still refer to it. */
    fun empty(dictionary: PDFObject) {
        for (key in dictionary.keyList()) key.using(dictionary::delete)
    }
}
