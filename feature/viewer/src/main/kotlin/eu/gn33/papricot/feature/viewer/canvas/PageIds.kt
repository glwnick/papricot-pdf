// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Immutable
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageOrder

/**
 * Which page is which in an open document whose pages are moved, deleted and added (docs/adr/0065-following-pages.md). Each
 * page has an id that stays its own wherever it goes: what is kept of a page across such a change is kept by its id, or
 * mapped from the ids before to the ones after. Also knows which page of the reader's file each is, as the history
 * keeps places and bookmarks by those.
 *
 * It never changes: [moved] and [saved] give the next one. Only used on the main thread.
 */
@Immutable
class PageIds private constructor(
    private val ids: IntArray,
    private val file: IntArray,
    /** Every id given so far is below it. */
    private val next: Int,
    /** For each page that is gone, the one shown in its place, which may be gone by now too. */
    private val replaced: Map<Int, Int>,
    /** How many times the pages moved since the document was opened: what was kept of them before a move is of others. */
    val moves: Int,
) {
    private val places: IntArray by lazy(LazyThreadSafetyMode.NONE) { placesIn(ids, next) }
    private val filePlaces: IntArray by lazy(LazyThreadSafetyMode.NONE) { placesIn(file, next) }

    val pageCount: Int get() = ids.size

    fun idOf(page: Int): Int = ids[page]

    /** Whether the same pages are in the same places in [other]. */
    fun hasSamePagesAs(other: PageIds): Boolean = ids.contentEquals(other.ids)

    /** Where the page with [id] is now; null if it is gone. */
    fun pageOf(id: Int): Int? = places.getOrNull(id)?.takeIf { it != NONE }

    /** The page to show for the one with [id]: itself, or if it is gone, the one that took its place. */
    fun nearestTo(id: Int): Int {
        var current = id
        while (true) {
            pageOf(current)?.let { return it }
            current = replaced[current] ?: return 0
        }
    }

    /** Where the page that was at [page] of [before] is now; null if it is gone. */
    fun follow(page: Int, before: PageIds): Int? = before.ids.getOrNull(page)?.let(::pageOf)

    /** The page of the reader's file that [page] is; null for one the file does not have yet. */
    fun inFile(page: Int): Int? = ids.getOrNull(page)?.let(::filePageOf)

    /** The page of the reader's file [page] is, or the one it comes after, for a place to go back to. */
    fun nearestInFile(page: Int): Int = (page.coerceAtMost(ids.lastIndex) downTo 0).firstNotNullOfOrNull(::inFile) ?: 0

    /** Whether the reader's file has the same pages in the same places in [other]. */
    fun hasSameFileAs(other: PageIds): Boolean = file.contentEquals(other.file)

    /** The id of page [filePage] of the reader's file; null if it has no such page. */
    fun idInFile(filePage: Int): Int? = file.getOrNull(filePage)

    /** The page of the reader's file with [id]; null for one the file does not have. */
    fun filePageOf(id: Int): Int? = filePlaces.getOrNull(id)?.takeIf { it != NONE }

    /** Where page [filePage] of the reader's file is now; null if it was deleted since. */
    fun ofFile(filePage: Int): Int? = file.getOrNull(filePage)?.let(::pageOf)

    /** These pages after [order] moved, deleted or added some. */
    fun moved(order: PageOrder): PageIds {
        require(order.previousCount == pageCount) { "$pageCount pages, but a change of ${order.previousCount}" }
        var free = next
        val now = IntArray(order.pageCount) { page -> order.originOf(PageIndex(page))?.let { ids[it.value] } ?: free++ }
        return PageIds(now, file, free, replaced + replacements(order, now), moves + 1)
    }

    /** These pages once the reader's file has them as they are. */
    fun saved(): PageIds = PageIds(ids, ids, next, replaced, moves)

    /** For the pages [order] took away, the one after it that is still there, or else the one before it. */
    private fun replacements(order: PageOrder, now: IntArray): Map<Int, Int> {
        val gone = HashMap<Int, Int>()
        var beside = now.first()
        for (page in ids.indices) order.placeOf(PageIndex(page))?.let { beside = now[it.value] }
        // From the end on, so each one gone finds the next one there, and those at the end the last of all.
        for (page in ids.indices.reversed()) {
            val place = order.placeOf(PageIndex(page))
            if (place == null) gone[ids[page]] = beside else beside = now[place.value]
        }
        return gone
    }

    companion object {
        /** The pages of a document of [count] as it was opened. */
        fun opened(count: Int): PageIds = IntArray(count) { it }.let { PageIds(it, it, count, emptyMap(), moves = 0) }
    }
}

/** Stands for a page that is not there. */
private const val NONE = -1

/** For each id below [count], its place in [pages], or [NONE]. */
private fun placesIn(pages: IntArray, count: Int): IntArray {
    val places = IntArray(count) { NONE }
    pages.forEachIndexed { page, id -> places[id] = page }
    return places
}
