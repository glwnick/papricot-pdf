// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageOrder

/**
 * What an edit, undo or redo did to the pages of the document (docs/adr/0064-page-changes.md): their [order], and those that
 * were [turned], by where they are now. The size and look of a turned page, and of one that is new, are to be read again;
 * every other page is as it was, wherever it is. [copiedIds] are the ids of the annotations and widgets on the copies an edit
 * made, page by page in the order each page lists them, so that making the edit again tells which is which; none if there are
 * more than [MAX_COPIED_IDS].
 */
data class PagesChange(val order: PageOrder, val turned: List<PageIndex> = emptyList(), val copiedIds: List<Int> = emptyList()) {
    companion object {
        /** What one reply of the engine's process has room for besides the pages. */
        const val MAX_COPIED_IDS: Int = 50_000
    }
}

/** How a [DocumentEdit.PagesEdit] changes a document's pages: some are taken out, then others put in at one place. */
class PagesPlan private constructor(
    /** The pages before that are taken out, in their order. */
    val removed: List<Int>,
    /** Where [inserted] go: before the page at this place among those left. */
    val at: Int,
    val inserted: List<Inserted>,
    private val pageCount: Int,
) {
    /** A page put in. */
    sealed interface Inserted {
        /** The page that was at [index], one of [removed]. */
        data class Moved(val index: Int) : Inserted

        /** A copy of the page at [index]. */
        data class Copy(val index: Int) : Inserted

        data object Blank : Inserted

        /** The page at [index] of another document. */
        data class Foreign(val index: Int) : Inserted
    }

    val order: PageOrder by lazy {
        val gone = removed.toHashSet()
        val left = (0 until pageCount).filter { it !in gone }
        val put = inserted.map { if (it is Inserted.Moved) it.index else PageOrder.NEW }
        PageOrder.of((left.subList(0, at) + put + left.subList(at, left.size)).toIntArray(), pageCount)
    }

    /**
     * Where ranges of pages that start at [firsts], ascending, start now, such as those of page labels, which stay with their
     * place in the document: pages put in join the range they are put into, and a range left without pages goes (null).
     */
    fun shifted(firsts: List<Int>): List<Int?> {
        val left = pageCount - removed.size
        var passed = 0
        val starts = firsts.map { first ->
            while (passed < removed.size && removed[passed] < first) passed++
            first - passed
        }
        return starts.mapIndexed { index, start ->
            val end = starts.getOrNull(index + 1) ?: left
            when {
                start >= end -> null
                start >= at && start > 0 -> start + inserted.size
                else -> start
            }
        }
    }

    companion object {
        /**
         * How [edit] changes a document of [pageCount] pages; null for one that turns pages, or leaves every page where it is.
         * A page outside the document, or taking out every page, throws [IllegalArgumentException].
         */
        fun of(edit: DocumentEdit.PagesEdit, pageCount: Int): PagesPlan? {
            requireInside(edit, pageCount)
            val added = when (edit) {
                is DocumentEdit.DuplicatePages -> edit.pages.size
                is DocumentEdit.InsertPages -> edit.count
                is DocumentEdit.InsertBlankPage -> 1
                else -> 0
            }
            require(pageCount + added <= DocumentEdit.MAX_PAGES) { "A document of too many pages to change them: $pageCount" }
            val plan = when (edit) {
                is DocumentEdit.MovePages -> {
                    val moved = edit.pages.map { it.value }.sorted()
                    PagesPlan(moved, edit.before - moved.count { it < edit.before }, moved.map(Inserted::Moved), pageCount)
                }
                is DocumentEdit.DeletePages -> PagesPlan(edit.pages.map { it.value }.sorted(), 0, emptyList(), pageCount)
                is DocumentEdit.DuplicatePages -> {
                    val copied = edit.pages.map { it.value }.sorted()
                    PagesPlan(emptyList(), copied.last() + 1, copied.map(Inserted::Copy), pageCount)
                }
                is DocumentEdit.InsertBlankPage -> PagesPlan(emptyList(), edit.before, listOf(Inserted.Blank), pageCount)
                is DocumentEdit.InsertPages ->
                    PagesPlan(emptyList(), edit.before, List(edit.count) { Inserted.Foreign(it) }, pageCount)
                is DocumentEdit.RotatePages -> return null
            }
            return plan.takeUnless { it.order.isUnchanged }
        }

        private fun requireInside(edit: DocumentEdit.PagesEdit, pageCount: Int) {
            require(edit.pages.all { it.value < pageCount }) { "A page outside the document ($pageCount pages): $edit" }
            when (edit) {
                is DocumentEdit.DeletePages -> require(edit.pages.size < pageCount) { "A document keeps at least one page" }
                is DocumentEdit.MovePages -> require(edit.before <= pageCount) { "A place outside the document: ${edit.before}" }
                is DocumentEdit.InsertBlankPage -> require(edit.before <= pageCount) { "A place outside the document: ${edit.before}" }
                is DocumentEdit.InsertPages -> require(edit.before <= pageCount) { "A place outside the document: ${edit.before}" }
                is DocumentEdit.DuplicatePages, is DocumentEdit.RotatePages -> Unit
            }
        }
    }
}
