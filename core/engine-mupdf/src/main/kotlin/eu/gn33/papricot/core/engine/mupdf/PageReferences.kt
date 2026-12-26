// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageOrder

/**
 * Keeps what leads to the pages of [document] right after they changed (docs/adr/0064-page-changes.md): the pages were the
 * objects numbered [before], and went where [order] says. A destination names the object of its page, which stays the same,
 * so only one that counts pages instead is written again. What leads to a page that is [gone], by object number, goes too:
 * named destinations, links, and entries of the outline with nothing below them. Called under the document lock, inside a
 * journal operation.
 */
internal class PageReferences(
    private val document: PDFDocument,
    private val before: List<Int>,
    private val order: PageOrder,
    private val gone: Set<Int>,
) {
    /** The names of the destinations on pages that are gone. */
    private val deadNames = HashSet<String>()

    fun update(tree: PageTree) = document.withForm { catalog, _ ->
        updateNames(catalog)
        catalog.get("OpenAction").using { action ->
            if (if (action.isArray) isDead(action, 0) else isDeadAction(action)) catalog.delete("OpenAction")
        }
        catalog.get("Outlines").using { outline ->
            if (outline.isDictionary && OutlineCleanup(::isDeadItem).clean(outline)) catalog.delete("Outlines")
        }
        for (index in tree.numbers.indices) updateAnnotations(tree.page(index))
    }

    private fun updateNames(catalog: PDFObject) {
        catalog.get("Dests").using { names ->
            val keys = names.keyList()
            val dead = keys.filterIndexed { place, _ -> names.valueAt(place).using { isDead(it, 0) } }
            for (key in dead) names.delete(key.also(::markDead))
            keys.forEach { it.destroy() }
        }
        catalog.get("Names").using { names ->
            names.get("Dests").using { tree ->
                if (!tree.isDictionary) return@using
                val left = KeyedTree(document, "Names").prune(tree) { key, value -> !isDead(value, 0).also { if (it) markDead(key) } }
                if (!left) names.delete("Dests")
            }
        }
    }

    private fun markDead(name: PDFObject) {
        nameIn(name)?.let(deadNames::add)
    }

    /** Whether [destination] leads to a page that is gone; one that counts pages is made to name its page. */
    private fun isDead(destination: PDFObject, depth: Int): Boolean = when {
        depth > MAX_DEPTH -> false
        destination.isArray -> destination.size() > 0 && destination.get(0).using { page ->
            when {
                page.isIndirect -> page.asIndirect() in gone
                page.isInteger -> isDeadCount(destination, page.asInteger())
                else -> false
            }
        }
        destination.isDictionary -> destination.get("D").using { isDead(it, depth + 1) }
        else -> nameIn(destination)?.let { it in deadNames } == true
    }

    private fun isDeadCount(destination: PDFObject, index: Int): Boolean {
        val number = before.getOrNull(index) ?: return false
        if (order.placeOf(PageIndex(index))?.value != index && number !in gone) {
            document.newIndirect(number, 0).using { destination.put(0, it) }
        }
        return number in gone
    }

    private fun isDeadAction(action: PDFObject): Boolean =
        action.isDictionary && action.get("S").using { it.isNamed("GoTo") } && action.get("D").using { isDead(it, 0) }

    private fun isDeadItem(item: PDFObject): Boolean =
        item.get(DESTINATION).using { isDead(it, 0) } || item.get(ACTION).using(::isDeadAction)

    /** Takes the links that lead nowhere off [page]; anything else with such an action stays without it. */
    private fun updateAnnotations(page: PDFObject) = page.get("Annots").using { annotations ->
        if (!annotations.isArray) return@using
        val dead = HashSet<Int>()
        for (index in 0 until annotations.size()) {
            annotations.get(index).using { annotation ->
                if (!annotation.isDictionary || !isDeadItem(annotation)) return@using
                if (annotation.get("Subtype").using { it.isNamed("Link") }) {
                    dead += index
                } else {
                    annotation.forget(DESTINATION)
                    annotation.forget(ACTION)
                }
            }
        }
        if (dead.isEmpty()) return@using
        document.newArray().using { left ->
            for (index in 0 until annotations.size()) if (index !in dead) annotations.get(index).using(left::append)
            if (left.size() > 0) page.put("Annots", left) else page.delete("Annots")
        }
    }

    internal companion object {
        const val DESTINATION = "Dest"
        const val ACTION = "A"
        private const val MAX_DEPTH = 8

        /** The bytes of a name or string, as text of one character each, as either may name a destination. */
        fun nameIn(value: PDFObject): String? = when {
            value.isName -> FormValues.nameOf(value)?.let { String(it.toByteArray(), Charsets.ISO_8859_1) }
            value.isString -> value.asByteString()?.let { String(it, Charsets.ISO_8859_1) }
            else -> null
        }
    }
}

/** The keys of this dictionary, read before it changes; the caller lets each go. */
internal fun PDFObject.keyList(): List<PDFObject> = if (isDictionary) asSequence().toList() else emptyList()

/** Takes the entries whose destination [isDead] out of an outline, but for those with others below them, which only lose it. */
private class OutlineCleanup(private val isDead: (PDFObject) -> Boolean) {
    private val seen = HashSet<Int>()

    /** Cleans what is under [root]; returns whether nothing is left there, though something was. */
    fun clean(root: PDFObject): Boolean {
        if (root.isIndirect) seen += root.asIndirect()
        val level = level(root, 0)
        if (level.changed) root.put(COUNT, level.shown)
        return level.changed && level.isEmpty
    }

    /** What is under an entry: whether anything there changed, how many entries it shows when open, and whether there are none. */
    private class Level(val changed: Boolean, val shown: Int, val isEmpty: Boolean)

    private fun level(parent: PDFObject, depth: Int): Level {
        val items = mutableListOf<PDFObject>()
        try {
            var item = parent.get(FIRST)
            while (item.isDictionary && item.isIndirect && seen.add(item.asIndirect())) {
                val _ = items.add(item)
                item = item.get(NEXT)
            }
            item.destroy()
            var changed = false
            var shown = 0
            val left = items.filter { entry ->
                val below = if (depth < MAX_DEPTH) level(entry, depth + 1) else Level(changed = false, 0, isEmpty = false)
                changed = changed || below.changed
                val stays = settle(entry, below)
                if (stays) shown += 1 + entry.get(COUNT).using { if (it.isNumber) it.asInteger().coerceAtLeast(0) else 0 }
                stays
            }
            if (left.size < items.size) {
                changed = true
                link(parent, left)
            }
            return Level(changed, shown, left.isEmpty())
        } finally {
            items.forEach { it.destroy() }
        }
    }

    /** Puts [entry] right for what is [below] it now; returns whether it stays. */
    private fun settle(entry: PDFObject, below: Level): Boolean {
        val dead = isDead(entry)
        val isHeading = entry.get(PageReferences.DESTINATION).using { it.isNull } && entry.get(PageReferences.ACTION).using { it.isNull }
        val losesAll = dead || isHeading && below.changed
        if (below.isEmpty && losesAll) return false
        if (dead) {
            entry.forget(PageReferences.DESTINATION)
            entry.forget(PageReferences.ACTION)
        }
        if (below.changed) {
            val isOpen = entry.get(COUNT).using { it.isNumber && it.asInteger() > 0 }
            if (below.isEmpty) entry.forget(COUNT) else entry.put(COUNT, if (isOpen) below.shown else -below.shown)
        }
        return true
    }

    private fun link(parent: PDFObject, items: List<PDFObject>) {
        for ((index, item) in items.withIndex()) {
            items.getOrNull(index - 1)?.let { item.put(PREVIOUS, it) } ?: item.forget(PREVIOUS)
            items.getOrNull(index + 1)?.let { item.put(NEXT, it) } ?: item.forget(NEXT)
        }
        items.firstOrNull()?.let { parent.put(FIRST, it) } ?: parent.forget(FIRST)
        items.lastOrNull()?.let { parent.put(LAST, it) } ?: parent.forget(LAST)
    }

    private companion object {
        const val FIRST = "First"
        const val LAST = "Last"
        const val NEXT = "Next"
        const val PREVIOUS = "Prev"
        const val COUNT = "Count"
        const val MAX_DEPTH = 64
    }
}

/** Takes entries out of a name or number tree (ISO 32000-2, 7.9.6), whose leaves list keys and values in [entries]. */
internal class KeyedTree(private val document: PDFDocument, private val entries: String) {
    private val seen = HashSet<Int>()

    /** Keeps the entries of [root] that [keep] says; returns whether any are left. */
    fun prune(root: PDFObject, keep: (key: PDFObject, value: PDFObject) -> Boolean): Boolean = prune(root, 0, keep)

    private fun prune(node: PDFObject, depth: Int, keep: (PDFObject, PDFObject) -> Boolean): Boolean {
        if (depth > MAX_DEPTH || node.isIndirect && !seen.add(node.asIndirect())) return true
        val inKids = node.get(KIDS).using { kids -> if (kids.isArray) pruneKids(node, kids, depth, keep) else null }
        val inLeaf = node.get(entries).using { list -> if (list.isArray) pruneEntries(node, list, keep) else null }
        return inKids == true || inLeaf == true || inKids == null && inLeaf == null
    }

    private fun pruneKids(node: PDFObject, kids: PDFObject, depth: Int, keep: (PDFObject, PDFObject) -> Boolean): Boolean =
        document.newArray().using { left ->
            for (index in 0 until kids.size()) kids.get(index).using { if (prune(it, depth + 1, keep)) left.append(it) }
            val count = left.size()
            if (count < kids.size()) node.put(KIDS, left)
            if (count > 0) {
                left.get(0).using { first ->
                    left.get(count - 1).using { last -> limit(node, limitOf(first, 0), limitOf(last, 1)) }
                }
            }
            count > 0
        }

    private fun pruneEntries(node: PDFObject, list: PDFObject, keep: (PDFObject, PDFObject) -> Boolean): Boolean =
        document.newArray().using { left ->
            for (index in 0 until list.size() - 1 step 2) {
                list.get(index).using { key ->
                    list.get(index + 1).using { value ->
                        if (keep(key, value)) {
                            left.append(key)
                            left.append(value)
                        }
                    }
                }
            }
            val count = left.size()
            if (count < list.size()) {
                node.put(entries, left)
                if (count > 0) limit(node, left.get(0), left.get(count - 2))
            }
            count > 0
        }

    private fun limitOf(node: PDFObject, end: Int): PDFObject = node.get(LIMITS).using { it.get(end) }

    /** Writes the lowest and highest key under [node], which it lets go of, if it says them and they changed; the root says none. */
    private fun limit(node: PDFObject, lowest: PDFObject, highest: PDFObject) = lowest.using {
        highest.using {
            node.get(LIMITS).using { limits ->
                val isSaid = limits.isArray && limits.size() == 2
                if (!isSaid || lowest.isNull || highest.isNull) return@using
                val now = limits.get(0).using { it.text() } to limits.get(1).using { it.text() }
                if (now == lowest.text() to highest.text()) return@using
                document.newArray().using { new ->
                    new.append(lowest)
                    new.append(highest)
                    node.put(LIMITS, new)
                }
            }
        }
    }

    private companion object {
        const val KIDS = "Kids"
        const val LIMITS = "Limits"
        const val MAX_DEPTH = 32
    }
}
