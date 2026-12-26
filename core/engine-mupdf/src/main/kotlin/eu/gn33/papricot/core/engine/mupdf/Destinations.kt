// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/** Finds the pages the destinations of [document], whose page objects are [pages], lead to. Used under the document lock. */
internal class Destinations(private val document: PDFDocument, pages: List<Int>) : AutoCloseable {
    private val pageCount = pages.size
    private val indexes = HashMap<Int, Int>().apply {
        pages.forEachIndexed { index, number -> if (number != 0) putIfAbsent(number, index) }
    }

    /** What each name leads to, read once the first is asked for. */
    private val names = lazy(LazyThreadSafetyMode.NONE, ::readNames)

    /** The place in the document of the page [destination] leads to; null if to none. */
    fun pageOf(destination: PDFObject): Int? = listOf(destination)?.using { list ->
        list.get(0).using { page ->
            when {
                page.isIndirect -> indexes[page.asIndirect()]
                page.isInteger -> page.asInteger().takeIf { it in 0 until pageCount }
                else -> null
            }
        }
    }

    /** [destination] as a list that starts with its page, for the caller to let go; null if it is none. */
    fun listOf(destination: PDFObject, depth: Int = 0): PDFObject? = when {
        depth > MAX_DEPTH -> null
        destination.isArray -> if (destination.size() > 0) destination.resolve() else null
        destination.isDictionary -> destination.get("D").using { listOf(it, depth + 1) }
        else -> PageReferences.nameIn(destination)?.let { names.value[it] }?.let { listOf(it, depth + 1) }
    }

    private fun readNames(): Map<String, PDFObject> = HashMap<String, PDFObject>().also { found ->
        document.withForm { catalog, _ ->
            catalog.get("Dests").using { names ->
                names.keyList().forEachIndexed { place, key ->
                    key.using { PageReferences.nameIn(key)?.let { found.put(it, names.valueAt(place))?.destroy() } }
                }
            }
            catalog.get("Names").using { names -> names.get("Dests").using { readTree(it, found, HashSet(), 0) } }
        }
    }

    private fun readTree(node: PDFObject, found: MutableMap<String, PDFObject>, seen: MutableSet<Int>, depth: Int) {
        val isNew = !node.isIndirect || seen.add(node.asIndirect())
        if (depth > MAX_TREE_DEPTH || !node.isDictionary || !isNew) return
        node.get("Names").using { list ->
            for (index in 0 until (if (list.isArray) list.size() else 0) - 1 step 2) {
                val name = list.get(index).using(PageReferences::nameIn) ?: continue
                found.put(name, list.get(index + 1))?.destroy()
            }
        }
        node.get("Kids").using { kids ->
            for (index in 0 until if (kids.isArray) kids.size() else 0) kids.get(index).using { readTree(it, found, seen, depth + 1) }
        }
    }

    override fun close() {
        if (names.isInitialized()) names.value.values.forEach { it.destroy() }
    }

    companion object {
        private const val MAX_DEPTH = 8
        private const val MAX_TREE_DEPTH = 32

        /** Where [item], a link or an entry of the outline, goes within the document; the caller lets it go. Null if it does not. */
        fun goingTo(item: PDFObject): PDFObject? {
            val destination = item.get("Dest")
            if (!destination.isNull) return destination
            destination.destroy()
            return item.get("A").using { action ->
                if (action.isDictionary && action.get("S").using { it.isNamed("GoTo") }) action.get("D") else null
            }
        }
    }
}
