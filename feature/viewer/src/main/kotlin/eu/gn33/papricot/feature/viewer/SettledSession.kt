// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.PageAreaKind
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.engine.api.SearchHit
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextLayout

/**
 * [session] for whoever shows pages or reads them by number while edits may move them (docs/adr/0065-following-pages.md):
 * what is read comes once it is sure to be of the page that has the number then, with every reader told where pages went.
 *
 * A page that moved while it was read cannot be read, as a damaged one cannot ([DocumentDamagedException]): whoever asked
 * asks again, by the number it has now. [moves] gives the document's moves, null before it is shown, when nothing moves.
 */
internal class SettledSession(private val session: DocumentSession, private val moves: () -> PageMoves?) : DocumentSession by session {
    override suspend fun pageSize(page: PageIndex): PageSize = reading(page) { session.pageSize(page) }

    override suspend fun pageSizes(first: PageIndex, count: Int): List<PageSize?> =
        reading(PageIndex(first.value + maxOf(count, 1) - 1)) { session.pageSizes(first, count) }

    override suspend fun render(request: RenderRequest): RenderedPixels {
        var pixels: RenderedPixels? = null
        var isKept = false
        try {
            return reading(request.page) { session.render(request).also { pixels = it } }.also { isKept = true }
        } finally {
            if (!isKept) pixels?.close()
        }
    }

    override suspend fun text(page: PageIndex): String = reading(page) { session.text(page) }

    override suspend fun areas(page: PageIndex, kind: PageAreaKind): List<Rect> = reading(page) { session.areas(page, kind) }

    override suspend fun textLayout(page: PageIndex): TextLayout = reading(page) { session.textLayout(page) }

    override suspend fun search(page: PageIndex, query: SearchQuery): List<SearchHit> = reading(page) { session.search(page, query) }

    override suspend fun links(page: PageIndex): List<Link> = reading(page) { session.links(page) }

    override suspend fun annotations(page: PageIndex): List<Annotation> = reading(page) { session.annotations(page) }

    override suspend fun formWidgets(page: PageIndex): List<FormWidget> = reading(page) { session.formWidgets(page) }

    /** Runs [read], of pages up to [page], once no edit is on its way that may move them, and gives what it read if none did. */
    private suspend fun <T> reading(page: PageIndex, read: suspend () -> T): T {
        val moves = moves() ?: return read()
        val asked = moves.ids.moves
        moves.awaitStay()
        // Asked for by a number from before the pages moved, there may be no such page any more.
        moves.requireStayed(asked, page)
        val result = try {
            read()
        } finally {
            moves.awaitStay()
        }
        moves.requireStayed(asked, page)
        return result
    }

    /** Throws [DocumentDamagedException] unless [page] is the one it was after [asked] moves. */
    private fun PageMoves.requireStayed(asked: Int, page: PageIndex) {
        if (ids.moves != asked || page.value >= ids.pageCount) throw DocumentDamagedException(page)
    }
}
