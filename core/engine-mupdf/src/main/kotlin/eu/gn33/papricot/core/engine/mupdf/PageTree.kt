// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.api.PagesPlan

/**
 * The page tree of [document] (`/Root /Pages`), read once and changed as a whole (docs/adr/0064-page-changes.md): only the
 * lists that change are written again, each once, so moving a thousand pages takes one pass, where MuPDF's own functions go
 * through the tree for every page. Used under the document lock; [make] inside a journal operation.
 */
internal class PageTree(private val document: PDFDocument) : AutoCloseable {
    /** A node of the tree: a list of pages and further nodes. */
    private class Node(val reference: PDFObject, val parent: Node?) {
        val kids = mutableListOf<Any>()
        var isChanged = false
    }

    /** A page, as the list of its [parent] refers to it. */
    private class Leaf(val reference: PDFObject, var parent: Node) {
        val number = if (reference.isIndirect) reference.asIndirect() else 0
    }

    private val objects = mutableListOf<PDFObject>()
    private val leaves = mutableListOf<Leaf>()
    private val root: Node

    init {
        val top = document.trailer.using { trailer -> trailer.get("Root").using { it.get("Pages") } }.also(objects::add)
        root = Node(top, parent = null)
        try {
            check(top.isDictionary && top.isIndirect) { "No page tree" }
            read(root, hashSetOf(top.asIndirect()), depth = 0)
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            close()
            throw e
        }
    }

    /** The number of each page's object, in order, as they are now; 0 for one written into the tree itself. */
    val numbers: List<Int> get() = leaves.map { it.number }

    /** The one of page [index] of [numbers], without going through all pages. */
    fun numberOf(index: Int): Int = leaves[index].number

    /** Whether a page is listed whose object the file does not have, or not as a page. */
    val hasUnreadablePages: Boolean get() = leaves.any { it.reference.isIndirect && !it.reference.isDictionary }

    private fun read(node: Node, seen: MutableSet<Int>, depth: Int) {
        check(depth < MAX_DEPTH) { "A page tree too deep" }
        node.reference.get(KIDS).using { kids ->
            for (index in 0 until if (kids.isArray) kids.size() else 0) {
                val kid = kids.get(index).also(objects::add)
                if (isNode(kid)) {
                    check(kid.isIndirect && seen.add(kid.asIndirect())) { "A page tree with a loop" }
                    node.kids += Node(kid, node).also { read(it, seen, depth + 1) }
                } else {
                    node.kids += Leaf(kid, node).also(leaves::add)
                }
            }
        }
    }

    /** Whether [kid] holds further pages, as MuPDF tells (`pdf_lookup_page_loc_imp`). */
    private fun isNode(kid: PDFObject): Boolean = kid.get("Type").using { type ->
        if (!type.isNull) type.isNamed("Pages") else kid.get(KIDS).using { !it.isNull } && kid.get("MediaBox").using { it.isNull }
    }

    /** Gives each page written into the tree itself an object of its own, so others can refer to it. */
    fun giveOwnObjects() {
        for ((index, leaf) in leaves.withIndex()) {
            if (leaf.reference.isIndirect) continue
            val own = Leaf(document.addOwnObject(leaf.reference).also(objects::add), leaf.parent)
            leaf.parent.kids[leaf.parent.kids.indexOf(leaf)] = own
            leaf.parent.isChanged = true
            leaves[index] = own
        }
        write()
    }

    /** The object of page [index], which stays this tree's. */
    fun page(index: Int): PDFObject = leaves[index].reference

    /** Puts [page] in place of page [index]. */
    fun replace(index: Int, page: PDFObject) {
        val leaf = leaves[index]
        val new = Leaf(page.also(objects::add), leaf.parent)
        leaf.parent.kids[leaf.parent.kids.indexOf(leaf)] = new
        leaf.parent.isChanged = true
        leaves[index] = new
        write()
    }

    /**
     * Changes the tree as [plan] says; [made] gives the object of a page put in that is new, which this tree lets go of.
     * What a page has from the nodes above it, such as its size, is written on the page before it leaves them.
     */
    fun make(plan: PagesPlan, made: (PagesPlan.Inserted) -> PDFObject) {
        val taken = plan.removed.associateWith { leaves[it] }
        val gone = plan.removed.toHashSet()
        val left = leaves.filterIndexed { index, _ -> index !in gone }
        val inserted = plan.inserted.map { page ->
            if (page is PagesPlan.Inserted.Moved) taken.getValue(page.index).reference else made(page).also(objects::add)
        }
        // Next to the page they go before, or after the last one. With no page left there is no place to look for.
        val next = left.getOrNull(plan.at)
        val beside = next ?: left.lastOrNull()
        val target = beside?.parent ?: root
        val chain = inheritedBy(target)
        inserted.forEach { PageInheritance.write(document, it, chain) }
        val removedLeaves = taken.values.toHashSet()
        removedLeaves.map { it.parent }.toSet().forEach { node ->
            node.kids.removeAll { it in removedLeaves }
            node.isChanged = true
        }
        val place = if (beside == null) target.kids.size else target.kids.indexOf(beside) + if (next == null) 1 else 0
        val newLeaves = inserted.map { Leaf(it, target) }
        target.kids.addAll(place, newLeaves)
        if (newLeaves.isNotEmpty()) target.isChanged = true
        for (leaf in newLeaves) leaf.reference.put(PARENT, target.reference)
        leaves.clear()
        leaves += left.subList(0, plan.at) + newLeaves + left.subList(plan.at, left.size)
        write()
    }

    /** What a page directly under [node] has from the nodes above it. */
    private fun inheritedBy(node: Node): Set<String> = PageInheritance.KEYS.filterTo(HashSet()) { key ->
        generateSequence(node) { it.parent }.any { above -> above.reference.get(key).using { !it.isNull } }
    }

    /** Writes the changed lists, without nodes left empty, and the counts of every node above them. */
    private fun write() {
        write(root)
    }

    /** Writes [node] if it or a node below it changed; returns how many pages it has, and whether that was so. */
    private fun write(node: Node): Pair<Int, Boolean> {
        var count = 0
        var changed = node.isChanged
        val empty = mutableListOf<Any>()
        for (kid in node.kids) {
            if (kid is Node) {
                val (pages, isChanged) = write(kid)
                count += pages
                changed = changed || isChanged
                if (pages == 0 && isChanged) empty += kid
            } else {
                count++
            }
        }
        if (empty.isNotEmpty()) {
            node.kids.removeAll(empty)
            node.isChanged = true
        }
        if (node.isChanged) {
            document.newArray().using { kids ->
                for (kid in node.kids) kids.append(if (kid is Node) kid.reference else (kid as Leaf).reference)
                node.reference.put(KIDS, kids)
            }
            node.isChanged = false
        }
        if (changed) node.reference.put("Count", count)
        return count to changed
    }

    override fun close() {
        objects.forEach { it.destroy() }
        objects.clear()
    }

    private companion object {
        const val KIDS = "Kids"
        const val PARENT = "Parent"

        /** Deeper than any real tree. */
        const val MAX_DEPTH = 256
    }
}

/** What a page has from the nodes of the page tree above it (ISO 32000-2, 7.7.3.4). Used under the document lock. */
internal object PageInheritance {
    val KEYS = listOf("Resources", "MediaBox", "CropBox", "Rotate")

    /**
     * Writes on [page] all it has from the nodes above it now, and, for what it has not but would have from the nodes it goes
     * under, which have [chain], that it is as it was without.
     */
    fun write(document: PDFDocument, page: PDFObject, chain: Set<String>) {
        for (key in KEYS) {
            if (page.get(key).using { !it.isNull }) continue
            page.getInheritable(key).using { found ->
                when {
                    !found.isNull -> found.withCopy(document) { page.put(key, it) }
                    key in chain -> writeDefault(document, page, key)
                }
            }
        }
    }

    private fun writeDefault(document: PDFDocument, page: PDFObject, key: String) {
        when (key) {
            "Resources" -> document.newDictionary().using { page.put(key, it) }
            "Rotate" -> page.put(key, 0)
            // Without a crop box a page shows its whole media box; MuPDF takes one without either for a US letter page.
            "CropBox" -> page.get("MediaBox").using { box ->
                if (box.isNull) page.put(key, LETTER) else box.withCopy(document) { page.put(key, it) }
            }
            else -> page.put(key, LETTER)
        }
    }

    private val LETTER = com.artifex.mupdf.fitz.Rect(0f, 0f, 612f, 792f)
}

/**
 * Runs [block] with a copy of this value for another place in the document: a dictionary or array written in place is
 * copied, with what is written in it, as one held in two places would change in both; what it refers to stays shared, but
 * for the objects in [renumbered], by number, in whose place the copy refers to others.
 */
internal inline fun <T> PDFObject.withCopy(
    document: PDFDocument,
    renumbered: Map<Int, PDFObject> = emptyMap(),
    block: (PDFObject) -> T,
): T {
    val copy = ObjectCopies.copyOf(document, this, renumbered) ?: return block(this)
    return copy.using(block)
}

internal object ObjectCopies {
    /** Deeper than anything a document writes in place. */
    private const val MAX_DEPTH = 64

    /** A copy of [value] as [withCopy] makes it, for the caller to let go; null where the value itself will do. */
    fun copyOf(document: PDFDocument, value: PDFObject, renumbered: Map<Int, PDFObject>, depth: Int = 0): PDFObject? {
        check(depth < MAX_DEPTH) { "Values nested too deep" }
        return when {
            value.isIndirect -> renumbered[value.asIndirect()]?.let { document.newIndirect(it.asIndirect(), 0) }
            value.isDictionary -> dictionaryOf(document, value, renumbered, emptySet(), depth)
            value.isArray -> document.newArray().also { copy ->
                for (index in 0 until value.size()) {
                    value.get(index).using { item ->
                        val own = copyOf(document, item, renumbered, depth + 1)
                        if (own == null) copy.append(item) else own.using(copy::append)
                    }
                }
            }
            else -> null
        }
    }

    /** A copy of the entries of [dictionary], itself or the one it refers to, but for those [without]. */
    fun dictionaryOf(
        document: PDFDocument,
        dictionary: PDFObject,
        renumbered: Map<Int, PDFObject> = emptyMap(),
        without: Set<String> = emptySet(),
        depth: Int = 0,
    ): PDFObject = document.newDictionary().also { copy ->
        dictionary.forEachEntry { key, item ->
            if (FormValues.nameOf(key) in without) return@forEachEntry
            val own = copyOf(document, item, renumbered, depth + 1)
            if (own == null) copy.put(key, item) else own.using { copy.put(key, it) }
        }
    }
}
