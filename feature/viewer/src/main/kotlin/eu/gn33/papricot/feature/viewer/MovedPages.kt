// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.PagesChange
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.PageIds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** Pages that were moved, deleted or added: the ones [before] are the ones [now] (docs/adr/0065-following-pages.md). */
internal class MovedPages(private val before: PageIds, private val now: PageIds) {
    /** Where the page that was at [page] is; null if it is gone. */
    fun of(page: Int): Int? = now.follow(page, before)

    /** Where the page that was at [page] is, or the one shown in its place if it is gone. */
    fun nearest(page: Int): Int = if (page in 0 until before.pageCount) now.nearestTo(before.idOf(page)) else 0
}

/**
 * The pages of an open document of [pageCount] as edits move them, telling what [shows] them: which page is which ([ids]),
 * and whether that may be changing ([awaitStay]). Only used on the main thread.
 */
@Stable
internal class PageMoves(pageCount: Int, private val shows: ShowsChanges) {
    var ids: PageIds by mutableStateOf(PageIds.opened(pageCount))
        private set

    /** How many edits are on their way that may move pages, as every undo and redo may: what is read of a page may be another's. */
    private val moving = MutableStateFlow(0)

    /**
     * Returns once no edit that may move pages is on its way. What was read of a page is kept under its number only after
     * this: if pages moved meanwhile, whoever read it was told of it, through [ShowsChanges.pagesMoved], before this returns.
     */
    suspend fun awaitStay() {
        if (moving.value > 0) moving.first { it == 0 }
    }

    /** Runs [step], which may move pages. */
    suspend fun <T> during(step: suspend () -> T): T {
        moving.value++
        try {
            return step()
        } finally {
            moving.value--
        }
    }

    /** An edit moved pages as [change] says. */
    fun moved(change: PagesChange) {
        val before = ids
        ids = before.moved(change.order)
        shows.pagesMoved(change, before, ids)
    }

    /** The file [target] has the pages as they are here. */
    suspend fun saved(target: String) {
        ids = ids.saved()
        shows.saved(target, ids)
    }
}

/** What keeps something by a page's number, told as pages move: at once, before anything is drawn or taps are taken. */
internal fun interface PagesFollower {
    fun pagesMoved(pages: MovedPages)
}

/** Has the [canvas] and the [others] on screen follow the pages of [document] that move, for as long as this is on screen. */
@Composable
internal fun FollowPages(document: ShownDocument, canvas: DocumentCanvasState, others: List<(MovedPages) -> Unit>) {
    val current by rememberUpdatedState(others)
    DisposableEffect(document, canvas) {
        val follower = PagesFollower { pages ->
            canvas.follow(document.pageSizes, pages::of, pages::nearest)
            for (other in current) other(pages)
        }
        document.followers += follower
        onDispose { document.followers -= follower }
    }
}

/**
 * This saver for something kept by page numbers of [document], which is not restored once pages moved since it was saved, as
 * nothing told it where they went while it was off screen. As a `stateSaver`, it gives the state null then, which only a
 * state that may be null takes: save the state itself otherwise.
 */
internal fun <T, S : Any> Saver<T, S>.whilePagesStay(document: ShownDocument): Saver<T, List<Any>> {
    val saver = this
    return Saver(
        save = { value -> with(saver) { save(value) }?.let { listOf(document.changes.pageIds.moves, it) } },
        restore = { kept ->
            @Suppress("UNCHECKED_CAST")
            if (kept[0] == document.changes.pageIds.moves) saver.restore(kept[1] as S) else null
        },
    )
}
