// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.feature.viewer.canvas.PageRenderer
import kotlin.math.min

/**
 * The page sizes of an open document, for its layout: the ones read when it was opened, then the rest ([readRest]).
 * Tells the [renderer] each size before the canvas can lay pages out with it. Main thread only.
 */
internal class PageSizeReader(private val session: DocumentSession, private val renderer: PageRenderer<*>, first: FirstSizes) {
    private val known = arrayOfNulls<PageSize>(session.info.pageCount)

    /** The sizes read first are the document's first ones, unless it opened further on. */
    private val unreadFrom = if (first.start == 0) first.sizes.size else 0

    init {
        learn(first.start, first.sizes)
    }

    /** A size for every page: an unknown or unreadable one repeats the one before it, or the first known. */
    fun estimated(): List<PageSize> {
        var last = known.firstOrNull { it != null } ?: FALLBACK_SIZE
        return known.map { size -> size?.also { last = it } ?: last }
    }

    /** The sizes read so far: null for a page not read yet, or too damaged to be loaded. */
    fun known(): List<PageSize?> = known.toList()

    /**
     * Reads the sizes not read yet, telling [onRead] the [estimated] ones after each part. Reading a thousand takes a
     * few milliseconds (ADR 0009), so the layout is exact moments later.
     */
    suspend fun readRest(onRead: (List<PageSize>) -> Unit) {
        for (start in unreadFrom until known.size step DocumentSession.MAX_PAGE_SIZES) {
            learn(start, session.pageSizes(PageIndex(start), min(known.size - start, DocumentSession.MAX_PAGE_SIZES)))
            onRead(estimated())
        }
    }

    private fun learn(start: Int, sizes: List<PageSize?>) {
        sizes.forEachIndexed { index, size -> known[start + index] = size }
        renderer.learnSizes(start, sizes)
    }

    private companion object {
        /** Assumed for a first page too damaged to report its size: A4. */
        val FALLBACK_SIZE = PageSize(595f, 842f)
    }
}
