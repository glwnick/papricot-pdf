// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/** An entry of an outline as it is copied: [look] holds its title, style and destination, whose page is a copy already. */
internal class ForeignEntry(val look: PDFObject, val isOpen: Boolean, val below: List<ForeignEntry>) : AutoCloseable {
    override fun close() {
        look.destroy()
        below.forEach(ForeignEntry::close)
    }
}

/**
 * Reads the outline of [source] as far as it leads to pages that are copied, for which [destinationOf] gives a destination
 * on the copy (docs/adr/0067-copying-pages-between-documents.md): an entry whose page stays behind goes, and those below it
 * move up; a heading that leads nowhere stays while there is something below it.
 */
internal class ForeignOutline(
    private val source: PDFDocument,
    private val sink: ObjectSink,
    private val destinationOf: (PDFObject) -> PDFObject?,
) {
    private val seen = HashSet<Int>()

    fun read(): List<ForeignEntry> = source.withForm { catalog, _ ->
        catalog.get("Outlines").using { if (it.isDictionary) below(it, 0) else emptyList() }
    }

    private fun below(parent: PDFObject, depth: Int): List<ForeignEntry> {
        val found = mutableListOf<ForeignEntry>()
        var item = parent.get("First")

        // An entry that is no object of its own cannot be met again.
        fun isNew(entry: PDFObject) = !entry.isIndirect || seen.add(entry.asIndirect())
        while (item.isDictionary && seen.size < MAX_ENTRIES && isNew(item)) {
            val current = item
            found += current.using {
                item = current.get("Next")
                entriesOf(current, if (depth < MAX_DEPTH) below(current, depth + 1) else emptyList())
            }
        }
        item.destroy()
        return found
    }

    /** [item] with those [below] it, or only those if it does not come along. */
    private fun entriesOf(item: PDFObject, below: List<ForeignEntry>): List<ForeignEntry> {
        val destination = Destinations.goingTo(item)?.using(destinationOf)
        val isHeading = item.get("Dest").using { it.isNull } && item.get("A").using { it.isNull }
        if (destination == null && (!isHeading || below.isEmpty())) return below
        val look = sink.values.newDictionary()
        for (key in listOf("Title", "F")) {
            item.get(key).using { value -> if (!value.isDictionary && !value.isArray) value.resolve().using { look.put(key, it) } }
        }
        item.get("C").using { it.numbers(COLOR_PARTS) }?.let { color ->
            sink.values.newArray().using { list ->
                color.forEach(list::push)
                look.put("C", list)
            }
        }
        destination?.using { look.put("Dest", it) }
        return listOf(ForeignEntry(look, isOpen = item.get("Count").using { it.isNumber && it.asInteger() > 0 }, below))
    }

    private companion object {
        const val MAX_ENTRIES = 50_000
        const val MAX_DEPTH = 64
        const val COLOR_PARTS = 3
    }
}

/** Writes entries of an outline into [sink]. */
internal class OutlineWriter(private val sink: ObjectSink) {
    /** What was written: the first and last entry, and how many show. */
    class Written(val first: Int, val last: Int, val shown: Int)

    /** Writes [entries], of which there are some, under the object [parent], between the entries [previous] and [next] there, if any. */
    fun write(entries: List<ForeignEntry>, parent: Int, previous: Int? = null, next: Int? = null): Written {
        val places = entries.map { sink.reserve() }
        var shown = 0
        entries.forEachIndexed { index, entry ->
            val item = entry.look
            put(item, "Parent", parent)
            put(item, "Prev", places.getOrNull(index - 1) ?: previous)
            put(item, "Next", places.getOrNull(index + 1) ?: next)
            if (entry.below.isNotEmpty()) {
                val below = write(entry.below, places[index])
                put(item, "First", below.first)
                put(item, "Last", below.last)
                item.put("Count", if (entry.isOpen) below.shown else -below.shown)
                if (entry.isOpen) shown += below.shown
            }
            shown++
            sink.write(places[index], item)
        }
        return Written(places.first(), places.last(), shown)
    }

    private fun put(item: PDFObject, key: String, number: Int?) {
        if (number != null) sink.reference(number) { item.put(key, it) }
    }
}
