// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.DisplayList
import eu.gn33.papricot.core.model.PageSize

/**
 * Display lists of recently rendered pages: MuPDF's recording of a page's drawing, built once by interpreting the
 * page under the document lock, then replayed for every tile and zoom from any thread (ADR 0002, ADR 0008).
 *
 * A list in use by a render is never destroyed under it: [acquire] and [add] count a use, [release] ends it, and a
 * list that was evicted, [retire]d or [retireAll]ed is destroyed when its last use ends. Thread-safe.
 */
internal class DisplayListCache(private val capacity: Int) {
    class Entry internal constructor(val list: DisplayList, val origin: Origin, val size: PageSize) {
        internal var uses = 0
        internal var retired = false
    }

    /** The page's top-left corner in MuPDF's coordinates, which a render's transform moves to (0, 0). */
    data class Origin(val x: Float, val y: Float)

    private val entries = LinkedHashMap<Int, Entry>(capacity, LOAD_FACTOR, true)
    private var usesInProgress = 0

    /** Whether any list is being used by a render right now. */
    val inUse: Boolean get() = synchronized(this) { usesInProgress > 0 }

    /** The cached list of [page], counted as in use, or null if there is none. */
    fun acquire(page: Int): Entry? = synchronized(this) {
        entries[page]?.also { use(it) }
    }

    /** Caches a freshly built list for [page], counted as in use, and evicts the least recently used beyond capacity. */
    fun add(page: Int, entry: Entry): Entry = synchronized(this) {
        entries.remove(page)?.let(::retire)
        entries[page] = entry
        use(entry)
        while (entries.size > capacity) {
            val eldest = entries.entries.first()
            entries.remove(eldest.key)
            retire(eldest.value)
        }
        entry
    }

    fun release(entry: Entry) = synchronized(this) {
        check(entry.uses > 0) { "Display list released more often than acquired" }
        entry.uses--
        usesInProgress--
        if (entry.retired && entry.uses == 0) entry.list.destroy()
    }

    /** Drops the list of [page], which changed; if in use, it is destroyed when its render finishes. */
    fun retire(page: Int) = synchronized(this) {
        entries.remove(page)?.let(::retire)
    }

    /** Drops every list; those in use are destroyed when their render finishes. */
    fun retireAll() = synchronized(this) {
        entries.values.forEach(::retire)
        entries.clear()
    }

    private fun use(entry: Entry) {
        entry.uses++
        usesInProgress++
    }

    private fun retire(entry: Entry) {
        entry.retired = true
        if (entry.uses == 0) entry.list.destroy()
    }

    private companion object {
        const val LOAD_FACTOR = 0.75f
    }
}
