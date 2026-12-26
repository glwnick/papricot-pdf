// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.PagesChange
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.feature.viewer.canvas.PageRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlin.math.min

/**
 * The page sizes of an open document, for its layout: the ones read when it was opened, then the rest ([readRest]).
 * Tells the [renderer] each size before the canvas can lay pages out with it. Once pages move ([pagesMoved]), those that
 * turned or are new are read again. Main thread only.
 */
internal class PageSizeReader(
    private val session: DocumentSession,
    private val renderer: PageRenderer<*>,
    first: FirstSizes,
) {
    /** A page's [size]: as it was read, null for one too damaged to be loaded, or if not [isRead], what it likely is. */
    private class Size(val size: PageSize?, val isRead: Boolean)

    private var pages: List<Size> = List(session.pageCount) { NOT_READ }

    /** How often pages moved. */
    private val moves = MutableStateFlow(0)

    init {
        learn(first.start, first.sizes)
    }

    /** A size for every page: an unknown or unreadable one repeats the one before it, or the first known. */
    fun estimated(): List<PageSize> {
        var last = pages.firstNotNullOfOrNull { it.size } ?: FALLBACK_SIZE
        return pages.map { page -> page.size?.also { last = it } ?: last }
    }

    /** The sizes read so far: null for a page not read yet, or too damaged to be loaded. */
    fun known(): List<PageSize?> = pages.map { if (it.isRead) it.size else null }

    /**
     * Reads the sizes not read yet, telling [onRead] after each part, and then waits for pages to move, to read the sizes that
     * are not known then. Reading a thousand takes a few milliseconds (ADR 0009), so the layout is exact moments later.
     */
    suspend fun readRest(onRead: () -> Unit) {
        while (true) {
            val moved = moves.value
            val start = pages.indexOfFirst { !it.isRead }
            when {
                start < 0 -> moves.first { it != moved }
                readFrom(start) -> onRead()
            }
        }
    }

    /** Reads a part of the sizes from page [start] on; false if the pages moved meanwhile ([SettledSession]). */
    private suspend fun readFrom(start: Int): Boolean {
        val moved = moves.value
        val sizes = try {
            session.pageSizes(PageIndex(start), min(pages.size - start, DocumentSession.MAX_PAGE_SIZES))
        } catch (e: DocumentDamagedException) {
            if (moves.value != moved) return false
            throw e
        }
        learn(start, sizes)
        return true
    }

    /** The pages moved as [change] says: their sizes go with them, turned where they were, and new ones are not known yet. */
    fun pagesMoved(change: PagesChange) {
        val before = pages
        pages = List(change.order.pageCount) { page ->
            val origin = change.order.originOf(PageIndex(page))
            val size = origin?.let { before[it.value] } ?: NOT_READ
            if (PageIndex(page) in change.turned) Size(size.size?.let { PageSize(it.height, it.width) }, isRead = false) else size
        }
        moves.value++
    }

    private fun learn(start: Int, sizes: List<PageSize?>) {
        pages = pages.mapIndexed { page, size -> if (page - start in sizes.indices) Size(sizes[page - start], isRead = true) else size }
        renderer.learnSizes(start, sizes)
    }

    private companion object {
        val NOT_READ = Size(null, isRead = false)

        /** Assumed for a first page too damaged to report its size: A4. */
        val FALLBACK_SIZE = PageSize(595f, 842f)
    }
}
