// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.storage.Bookmark
import eu.gn33.papricot.core.storage.BookmarkChange
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.StoredBookmarks
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What is known of a document's bookmarks. */
internal sealed interface BookmarksState {
    /** Not read yet, for a moment after the document opens. */
    data object Reading : BookmarksState

    /** The history does not keep the document (history off), so it can have no bookmarks. */
    data object NotKept : BookmarksState

    /** The app is incognito, which keeps no bookmarks (ADR 0031). */
    data object Incognito : BookmarksState

    /** The database cannot be read now. */
    data object Unreadable : BookmarksState

    /** By page. */
    data class Kept(val bookmarks: List<Bookmark>) : BookmarksState
}

/** What came of [DocumentBookmarks.toggle]: the [removed] bookmark, if it took one away, and the [change]. */
internal data class Toggled(val removed: Bookmark?, val change: BookmarkChange)

/**
 * The bookmarks of the shown document, at [uri] (null for one the history never keeps), as the [history] keeps them
 * (ADR 0026). They are followed from the database, read on [io]; changes run in [writes], which outlives the screen, so
 * one the reader made just before leaving is still made.
 *
 * Changes are made one at a time, and each shows in [state] as soon as it is made, before the database reports it: a
 * second tap acts on what the first one did.
 */
@Stable
class DocumentBookmarks internal constructor(
    private val uri: String?,
    private val history: DocumentHistory,
    private val writes: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private val reading = CoroutineScope(writes.coroutineContext + Job(writes.coroutineContext[Job]))

    internal var state: BookmarksState by mutableStateOf(if (uri == null) BookmarksState.NotKept else BookmarksState.Reading)
        private set

    /** The bookmark last removed in the bookmarks panel, which it offers to bring back until it closes. */
    internal var removed: Bookmark? by mutableStateOf(null)

    /** Completed once the bookmarks are first known. */
    private val read = CompletableDeferred<Unit>()

    private val changes = Mutex()

    init {
        if (uri == null) {
            read.complete(Unit)
        } else {
            reading.launch {
                history.bookmarks(uri).flowOn(io).collect { stored ->
                    state = when (stored) {
                        StoredBookmarks.NotKept -> BookmarksState.NotKept
                        StoredBookmarks.Incognito -> BookmarksState.Incognito
                        StoredBookmarks.Unreadable -> BookmarksState.Unreadable
                        is StoredBookmarks.Kept -> BookmarksState.Kept(stored.bookmarks)
                    }
                    read.complete(Unit)
                }
            }
        }
    }

    /** By page; none while they are not known. */
    internal val all: List<Bookmark> get() = (state as? BookmarksState.Kept)?.bookmarks.orEmpty()

    /** The bookmark on [page], if it has one. */
    internal fun on(page: Int): Bookmark? = all.binarySearchBy(page) { it.page }.let { if (it >= 0) all[it] else null }

    /** Bookmarks [page], or removes its bookmark, as the bookmarks are once read and once earlier changes are made. */
    internal suspend fun toggle(page: Int): Toggled = changes.withLock {
        read.await()
        val existing = on(page)
        if (existing == null) {
            // A new bookmark on the page of one removed in the panel takes its place there.
            if (removed?.page == page) removed = null
            Toggled(null, adding(Bookmark(page)))
        } else {
            Toggled(existing, removing(existing))
        }
    }

    internal suspend fun rename(page: Int, name: String?): BookmarkChange = changes.withLock {
        change({ list -> list.map { if (it.page == page) it.copy(name = Bookmark.nameOf(name)) else it } }) {
            renameBookmark(it, page, name)
        }
    }

    internal suspend fun remove(bookmark: Bookmark): BookmarkChange = changes.withLock { removing(bookmark) }

    /** Brings back a [bookmark] removed before, with its name and when it was made. */
    internal suspend fun restore(bookmark: Bookmark): BookmarkChange = changes.withLock { adding(bookmark) }

    /** Stops following the database; changes on their way are still made. */
    internal fun close() = reading.cancel()

    private suspend fun adding(bookmark: Bookmark): BookmarkChange =
        change({ list -> if (list.any { it.page == bookmark.page }) list else (list + bookmark).sortedBy { it.page } }) {
            addBookmark(it, bookmark)
        }

    private suspend fun removing(bookmark: Bookmark): BookmarkChange =
        change({ list -> list.filterNot { it.page == bookmark.page } }) { removeBookmark(it, bookmark.page) }

    /** Makes a change through the history, and once it is made, shows it with [edit] (the database confirms it later). */
    private suspend fun change(
        edit: (List<Bookmark>) -> List<Bookmark>,
        block: suspend DocumentHistory.(uri: String) -> BookmarkChange,
    ): BookmarkChange {
        val uri = uri ?: return BookmarkChange.NotKept
        val change = writes.async(io) { history.block(uri) }.await()
        val shown = state
        if (change == BookmarkChange.Done && shown is BookmarksState.Kept) state = BookmarksState.Kept(edit(shown.bookmarks))
        return change
    }
}
