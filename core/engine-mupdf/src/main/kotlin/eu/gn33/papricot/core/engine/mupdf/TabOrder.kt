// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.PDFWidget
import eu.gn33.papricot.core.model.Rect

/**
 * The order a reader goes through the fields of [page] in (docs/adr/0052-field-navigation.md): the one its `/Tabs` asks
 * for (rows, columns, the document's structure, or as the page lists them), or by rows. Called under the document lock.
 */
internal class TabOrder(private val page: PDFPage) {
    /** The indices of [widgets], which show at [bounds] on the page, in the order a reader goes through them. */
    fun of(widgets: List<PDFWidget>, bounds: List<Rect>): List<Int> {
        if (widgets.size < 2) return widgets.indices.toList()
        val tabs = page.getObject().using { it.get("Tabs").using(FormValues::nameOf) }
        return when (tabs) {
            ANNOTATIONS, WIDGETS -> widgets.indices.toList()
            COLUMNS -> TabRows.byColumns(bounds, isRightToLeft())
            STRUCTURE -> byStructure(widgets, bounds)
            else -> TabRows.byRows(bounds, isRightToLeft())
        }
    }

    /** As the structure tree has the widgets, then the ones outside of it by rows. */
    private fun byStructure(widgets: List<PDFWidget>, bounds: List<Rect>): List<Int> {
        val byRows = TabRows.byRows(bounds, isRightToLeft())
        val places = withRoot { root -> root.get("StructTreeRoot").using { tree -> StructurePlaces(tree).of(widgets) } }
        val (inTree, outside) = byRows.partition { places[it] != null }
        return inTree.sortedWith { a, b -> compare(places[a].orEmpty(), places[b].orEmpty()) } + outside
    }

    /** Whether the document reads from right to left, as its viewer preferences say. */
    private fun isRightToLeft(): Boolean = withRoot { root ->
        root.get("ViewerPreferences").using { it.get("Direction").using(FormValues::nameOf) == RIGHT_TO_LEFT }
    }

    private fun <T> withRoot(block: (PDFObject) -> T): T {
        val document = page.document
        val pdf = document.asPDF()
        try {
            return pdf.trailer.using { trailer -> trailer.get("Root").using(block) }
        } finally {
            pdf.destroy()
            document.destroy()
        }
    }

    private companion object {
        const val ANNOTATIONS = "A"
        const val WIDGETS = "W"
        const val COLUMNS = "C"
        const val STRUCTURE = "S"
        const val RIGHT_TO_LEFT = "R2L"

        /** Which of two places in a tree comes first: the one of the first branch where they part. */
        fun compare(a: List<Int>, b: List<Int>): Int {
            for ((one, other) in a.zip(b)) if (one != other) return one.compareTo(other)
            return a.size.compareTo(b.size)
        }
    }
}

/** Fields in the rows or columns they stand in on the page, whatever order the file has them in. */
internal object TabRows {
    /** The indices of [fields] row by row down the page, each row from the side reading starts. */
    fun byRows(fields: List<Rect>, rightToLeft: Boolean): List<Int> = inBands(
        fields.map { Span(it.top, it.bottom) },
        fields.map { if (rightToLeft) -it.right else it.left },
    )

    /** The indices of [fields] column by column from the side reading starts, each column down the page. */
    fun byColumns(fields: List<Rect>, rightToLeft: Boolean): List<Int> = inBands(
        fields.map { if (rightToLeft) Span(-it.right, -it.left) else Span(it.left, it.right) },
        fields.map { it.top },
    )

    private class Span(val start: Float, val end: Float) {
        val length: Float get() = end - start
    }

    /**
     * Fields that share most of their [spans] are in one band, and in it go by where they [start] along it. A band is only
     * what all its fields share, so one tall field does not make the rows beside it one.
     */
    private fun inBands(spans: List<Span>, start: List<Float>): List<Int> {
        val order = ArrayList<Int>(spans.size)
        val band = ArrayList<Int>()
        var shared = Span(0f, 0f)
        fun endBand() {
            order += band.sortedWith(compareBy({ start[it] }, { spans[it].start }))
            band.clear()
        }
        for (index in spans.indices.sortedBy { spans[it].start }) {
            val span = spans[index]
            val overlap = Span(maxOf(shared.start, span.start), minOf(shared.end, span.end))
            val isInBand = band.isNotEmpty() && overlap.length >= minOf(shared.length, span.length) / 2
            if (!isInBand) endBand()
            shared = if (isInBand) overlap else span
            band += index
        }
        endBand()
        return order
    }
}

/**
 * Where widgets are in a document's structure [tree] (`/StructTreeRoot`): the way down to each from the root, as the
 * index to take at each step. The tree comes from the file, so what is not as the specification says gives no place, and
 * a tree that comes back to itself or is far too large ends the search.
 */
private class StructurePlaces(private val tree: PDFObject) {
    /** The way to each element read, by its number; null for one that cannot be reached from the root. */
    private val places = HashMap<Int, List<Int>?>()

    /** The index of each child of an element or of the root, by the numbers of the parent and the child. */
    private val children = HashMap<Int, Map<Int, Int>>()
    private var read = 0

    /** The place of each of [widgets]; null for one outside of the tree. */
    fun of(widgets: List<PDFWidget>): List<List<Int>?> {
        if (!tree.isDictionary || !tree.isIndirect) return widgets.map { null }
        places[tree.asIndirect()] = emptyList()
        return tree.get("ParentTree").using { parents -> widgets.map { widget -> widget.getObject().using { placeOf(it, parents) } } }
    }

    private fun placeOf(widget: PDFObject, parents: PDFObject): List<Int>? {
        val key = widget.get("StructParent").using { if (it.isNumber) it.asInteger() else null } ?: return null
        return lookUp(parents, key, depth = 0)?.using { element ->
            if (!element.isIndirect || !element.isDictionary) return@using null
            // One element may hold several widgets, as a group of radio buttons does.
            pathTo(element)?.plus(indexIn(element, widget))
        }
    }

    /** What the number tree [node] has for [key], which the caller lets go; null for nothing. */
    private fun lookUp(node: PDFObject, key: Int, depth: Int): PDFObject? {
        if (depth > MAX_TREE_DEPTH || !node.isDictionary) return null
        node.get("Nums").using { nums ->
            // Pairs of a number and what it stands for, sorted by number.
            val pair = if (nums.isArray) search(nums.size() / 2) { index -> key.compareTo(nums.intAt(2 * index)) } else null
            if (pair != null) return nums.get(2 * pair + 1)
        }
        return node.get("Kids").using { kids ->
            val kid = if (!kids.isArray) null else search(kids.size()) { index -> kids.get(index).using { sideOf(it, key) } }
            if (kid == null) null else kids.get(kid).using { lookUp(it, key, depth + 1) }
        }
    }

    /** Whether [key] is before (negative), after (positive) or within (0) the numbers of the tree node [kid]. */
    private fun sideOf(kid: PDFObject, key: Int): Int = kid.get("Limits").using { limits ->
        val first = if (limits.isArray) limits.intAt(0) else 0
        val last = if (limits.isArray) limits.intAt(1) else Int.MAX_VALUE
        if (key < first) -1 else if (key > last) 1 else 0
    }

    /** The index from 0 until [size] that [side] says is the one (0), being told where to look otherwise; null for none. */
    private inline fun search(size: Int, side: (Int) -> Int): Int? {
        var low = 0
        var high = size - 1
        while (low <= high) {
            val middle = (low + high) / 2
            val where = side(middle)
            if (where == 0) return middle
            if (where < 0) high = middle - 1 else low = middle + 1
        }
        return null
    }

    /** The way down to [element]: up its parents to one whose place is known, in a loop, as the chain may be of any length. */
    private fun pathTo(element: PDFObject): List<Int>? {
        val steps = ArrayList<Pair<Int, Int>>()
        var current = element
        try {
            while (isUnread(current) && steps.size <= MAX_DEPTH) {
                val number = current.asIndirect()
                // Until its place is found it has none, so a chain that comes back to itself ends here.
                places[number] = null
                val parent = current.get("P")
                steps += number to (if (parent.isIndirect) childrenOf(parent)[number] ?: NOWHERE else NOWHERE)
                if (current !== element) current.destroy()
                current = parent
            }
            var place = if (current.isIndirect) places[current.asIndirect()] else null
            for ((number, index) in steps.asReversed()) {
                place = if (index == NOWHERE) null else place?.plus(index)
                places[number] = place
            }
            return place
        } finally {
            if (current !== element) current.destroy()
        }
    }

    private fun isUnread(element: PDFObject): Boolean =
        element.isIndirect && element.isDictionary && element.asIndirect() !in places

    private fun childrenOf(parent: PDFObject): Map<Int, Int> = children.getOrPut(parent.asIndirect()) {
        val indices = HashMap<Int, Int>()
        forEachKid(parent) { index, kid -> if (kid.isIndirect) indices.putIfAbsent(kid.asIndirect(), index) }
        indices
    }

    /** Which child of [element] stands for [widget]: an object reference (`/OBJR`) to it; 0 where none says so. */
    private fun indexIn(element: PDFObject, widget: PDFObject): Int {
        var found = 0
        forEachKid(element) { index, kid ->
            val isWidget = kid.isDictionary && kid.get("Obj").using { it.isIndirect && it.asIndirect() == widget.asIndirect() }
            if (isWidget) found = index
        }
        return found
    }

    /** Runs [block] with each child of [element], one or an array of them, while there are not far too many in all. */
    private inline fun forEachKid(element: PDFObject, block: (Int, PDFObject) -> Unit) {
        element.get("K").using { kids ->
            if (!kids.isArray) {
                block(0, kids)
            } else {
                for (index in 0 until kids.size()) {
                    if (read++ >= MAX_KIDS) break
                    kids.get(index).using { block(index, it) }
                }
            }
        }
    }

    private fun PDFObject.intAt(index: Int): Int = get(index).using { if (it.isNumber) it.asInteger() else 0 }

    private companion object {
        const val NOWHERE = -1

        /** Elements from a widget's up to the root, and nodes down the number tree, at most: far more than in any real file. */
        const val MAX_DEPTH = StructureNames.MAX_ELEMENT_DEPTH
        const val MAX_TREE_DEPTH = 32

        /** Children read for one page, at most, so that a hostile tree cannot take long. */
        const val MAX_KIDS = 200_000
    }
}
