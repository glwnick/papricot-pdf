// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/** Goes through the entries of an outline. Used under the document lock. */
internal object OutlineItems {
    private const val FIRST = "First"
    private const val NEXT = "Next"
    private const val COUNT = "Count"
    private const val MAX_ENTRIES = 100_000

    /** Runs [block] with each entry directly under [item], going no further than [MAX_ENTRIES] or round in circles. */
    fun forEachChild(item: PDFObject, block: (PDFObject) -> Unit) {
        val seen = mutableSetOf<Int>()
        var child = item.get(FIRST)

        // An entry that is no object of its own cannot be met again.
        fun isNew(entry: PDFObject) = !entry.isIndirect || seen.add(entry.asIndirect())
        while (child.isDictionary && seen.size < MAX_ENTRIES && isNew(child)) {
            block(child)
            val next = child.get(NEXT)
            child.destroy()
            child = next
        }
        child.destroy()
    }

    fun countChildren(item: PDFObject): Int {
        var count = 0
        forEachChild(item) { count++ }
        return count
    }

    /** How many entries the outline shows at first: each top-level one, and those an open one shows. */
    fun visibleCount(root: PDFObject): Int {
        var count = 0
        forEachChild(root) { item -> count += 1 + item.get(COUNT).using { if (it.isInteger) it.asInteger().coerceAtLeast(0) else 0 } }
        return count
    }
}

/** Puts copied entries into the outline of [document]. Used under the document lock, inside a journal operation. */
internal class OutlineInsertion(private val document: PDFDocument) {
    /**
     * Puts [entries], whose objects go into [sink], before the first entry under [root] that itself, or the first one below
     * it that leads somewhere, [isAfter]; else at the end.
     */
    fun insert(root: PDFObject, entries: List<ForeignEntry>, sink: ObjectSink, isAfter: (PDFObject) -> Boolean) {
        var next: Int? = null
        OutlineItems.forEachChild(root) { item -> if (next == null && item.isIndirect && leads(item, isAfter)) next = item.asIndirect() }
        val beside = next
        val previous = when (beside) {
            null -> root.get(LAST).using(::numberOf)
            else -> document.newIndirect(beside, 0).using { item -> item.get(PREVIOUS).using(::numberOf) }
        }
        val written = OutlineWriter(sink).write(entries, root.asIndirect(), previous, beside)
        link(root, if (previous == null) FIRST else NEXT, previous, written.first)
        link(root, if (beside == null) LAST else PREVIOUS, beside, written.last)
        root.put(COUNT, OutlineItems.visibleCount(root))
    }

    private fun numberOf(item: PDFObject): Int? = if (item.isDictionary && item.isIndirect) item.asIndirect() else null

    /** Has [key] of the entry [item], or of [root] if there is none, lead to the entry [target]. */
    private fun link(root: PDFObject, key: String, item: Int?, target: Int) = document.newIndirect(target, 0).using { entry ->
        if (item == null) root.put(key, entry) else document.newIndirect(item, 0).using { it.put(key, entry) }
    }

    /** Whether [item] [isAfter]; one that leads nowhere is where the first below it is. */
    private fun leads(item: PDFObject, isAfter: (PDFObject) -> Boolean, depth: Int = 0): Boolean {
        val isHeading = item.get(DEST).using { it.isNull } && item.get(ACTION).using { it.isNull }
        if (!isHeading || depth > MAX_HEADINGS) return isAfter(item)
        return item.get(FIRST).using { it.isDictionary && leads(it, isAfter, depth + 1) }
    }

    private companion object {
        const val FIRST = "First"
        const val LAST = "Last"
        const val NEXT = "Next"
        const val PREVIOUS = "Prev"
        const val COUNT = "Count"
        const val DEST = "Dest"
        const val ACTION = "A"

        /** Headings below headings gone through to see where they are. */
        const val MAX_HEADINGS = 16
    }
}
