// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.api.DocumentEdit

/**
 * Adds entries to a PDF's outline (docs/adr/0046-outline-stamps-flattening.md), under one top-level heading at its end,
 * written straight into its objects: MuPDF's outline iterator leaves the `/Count` of the entries above a new one as it
 * was, which other readers use to know how many entries an open one shows.
 *
 * Each entry goes to the top of its page (`/XYZ null top null`, the zoom and the place across left as they are). The
 * heading is closed (a negative `/Count`), so the outline the document came with looks as before until it is opened.
 * Called under the document lock; [add] inside a journal operation.
 */
internal class OutlineEntries(private val document: PDFDocument) {
    /** The entries of [edit] not already under its heading, as page objects' numbers with their titles. */
    fun missing(edit: DocumentEdit.AddOutlineEntries): List<DocumentEdit.OutlineEntry> {
        val present = withRoot(create = false) { root ->
            root?.let { lastTopLevel(it, edit.heading) }?.using { heading -> childrenOf(heading).toSet() }
        }.orEmpty()
        val pages = edit.entries.map { it.page.value }.distinct().associateWith { pageNumber(it) }
        return edit.entries.distinct().filter { entry -> (entry.title to pages[entry.page.value]) !in present }
    }

    /** Adds [entries], which [missing] gave, under [heading], making it and the outline if needed. */
    fun add(heading: String, entries: List<DocumentEdit.OutlineEntry>) {
        withRoot(create = true) { root ->
            checkNotNull(root)
            val parent = lastTopLevel(root, heading) ?: newItem(root, heading, entries.first().page.value).also { appendChild(root, it) }
            parent.using {
                for (entry in entries) newItem(parent, entry.title, entry.page.value).using { appendChild(parent, it) }
                val children = countChildren(parent)
                // Closed, as the reader's bookmarks are a list of their own, not part of the document's contents.
                parent.put(COUNT, -children)
            }
            root.put(COUNT, visibleCount(root))
        }
    }

    /**
     * Runs [block] with the document's `/Outlines`, or null. Only with [create], inside a journal operation, is anything
     * written: a missing outline is made, and one written in the catalog itself becomes an object of its own. Without, it
     * is read as it is, as MuPDF takes no new object outside an operation.
     */
    private fun <T> withRoot(create: Boolean, block: (PDFObject?) -> T): T {
        val catalog = document.trailer.using { it.get(ROOT) }
        return catalog.using { held ->
            val outlines = held.get(OUTLINES)
            when {
                outlines.isDictionary && (outlines.isIndirect || !create) -> outlines.using(block)
                // Entries name their parent, so the outline must be an object of its own.
                outlines.isDictionary -> outlines.using { document.addOwnObject(it) }.using { made ->
                    held.put(OUTLINES, made)
                    block(made)
                }
                !create -> outlines.using { block(null) }
                else -> {
                    outlines.destroy()
                    val made = document.newDictionary().using { dictionary ->
                        dictionary.put(TYPE, document.newName(OUTLINES))
                        document.addOwnObject(dictionary)
                    }
                    made.using {
                        held.put(OUTLINES, it)
                        block(it)
                    }
                }
            }
        }
    }

    /** The last top-level entry titled [title] that is an object of its own, or null. */
    private fun lastTopLevel(root: PDFObject, title: String): PDFObject? {
        var found: Int? = null
        forEachChild(root) { item ->
            if (item.isIndirect && item.get(TITLE).using { it.isString && it.asString() == title }) found = item.asIndirect()
        }
        return found?.let { document.newIndirect(it, 0) }
    }

    /** The titles of the entries under [item], with the number of the page object each goes to, if it says. */
    private fun childrenOf(item: PDFObject): List<Pair<String, Int?>> {
        val children = mutableListOf<Pair<String, Int?>>()
        forEachChild(item) { child ->
            val title = child.get(TITLE).using { if (it.isString) it.asString() else null }
            if (title != null) children += title to destinationPage(child)
        }
        return children
    }

    /** The number of the page object [item]'s destination array names: its `/Dest`, or a go-to action's `/D`. */
    private fun destinationPage(item: PDFObject): Int? {
        val destination = item.get(DEST).let { dest ->
            if (dest.isArray) {
                dest
            } else {
                dest.destroy()
                item.get(ACTION).using { action ->
                    if (action.get(KIND).using { it.isName && it.asName() == GO_TO }) action.get(DESTINATION) else null
                }
            }
        }
        return destination?.using {
            if (it.isArray && it.size() > 0) {
                it.get(
                    0
                ).using { page -> if (page.isIndirect) page.asIndirect() else null }
            } else {
                null
            }
        }
    }

    /** Runs [block] with each entry directly under [item], going no further than [MAX_ENTRIES] or round in circles. */
    private fun forEachChild(item: PDFObject, block: (PDFObject) -> Unit) {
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

    private fun countChildren(item: PDFObject): Int {
        var count = 0
        forEachChild(item) { count++ }
        return count
    }

    /** How many entries the outline shows at first: each top-level one, and those an open one shows. */
    private fun visibleCount(root: PDFObject): Int {
        var count = 0
        forEachChild(root) { item -> count += 1 + item.get(COUNT).using { if (it.isInteger) it.asInteger().coerceAtLeast(0) else 0 } }
        return count
    }

    /** A new entry under [parent], titled [title], going to the top of page [page]; not yet linked to the others. */
    private fun newItem(parent: PDFObject, title: String, page: Int): PDFObject {
        val item = document.newDictionary()
        try {
            item.put(TITLE, document.newString(title))
            item.put(PARENT, parent)
            document.newArray().using { destination ->
                document.findPage(page).using { pageObject ->
                    destination.append(pageObject)
                    document.newName(XYZ).using(destination::append)
                    document.newNull().using(destination::append)
                    destination.push(pageTop(pageObject))
                    document.newNull().using(destination::append)
                }
                item.put(DEST, destination)
            }
            return document.addOwnObject(item)
        } finally {
            item.destroy()
        }
    }

    /** The top of [pageObject] in its own coordinates: the top of its crop box, or else of its media box. */
    private fun pageTop(pageObject: PDFObject): Float {
        val box = PdfBox.of(pageObject.getInheritable(CROP_BOX).using { it.numbers() })
            ?: PdfBox.of(pageObject.getInheritable(MEDIA_BOX).using { it.numbers() })
        return box?.y1 ?: 0f
    }

    /** Links [item] as the last entry under [parent]. */
    private fun appendChild(parent: PDFObject, item: PDFObject) {
        val last = parent.get(LAST)
        try {
            if (last.isDictionary) {
                last.put(NEXT, item)
                item.put(PREVIOUS, last)
            } else {
                parent.put(FIRST, item)
            }
            parent.put(LAST, item)
        } finally {
            last.destroy()
        }
    }

    private fun pageNumber(page: Int): Int? = document.findPage(page).using { if (it.isIndirect) it.asIndirect() else null }

    private companion object {
        const val ROOT = "Root"
        const val OUTLINES = "Outlines"
        const val TYPE = "Type"
        const val TITLE = "Title"
        const val PARENT = "Parent"
        const val FIRST = "First"
        const val LAST = "Last"
        const val NEXT = "Next"
        const val PREVIOUS = "Prev"
        const val COUNT = "Count"
        const val DEST = "Dest"
        const val ACTION = "A"
        const val KIND = "S"
        const val GO_TO = "GoTo"
        const val DESTINATION = "D"
        const val XYZ = "XYZ"
        const val CROP_BOX = "CropBox"
        const val MEDIA_BOX = "MediaBox"
        const val MAX_ENTRIES = 100_000
    }
}
