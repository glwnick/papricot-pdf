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
import eu.gn33.papricot.feature.viewer.canvas.PageIds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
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
 *
 * The history has them by the pages of the reader's file, and here they are by the [pages] shown, which edits move
 * ([pagesMoved]); a bookmark on a page the file does not have yet is kept here until a save brings it there ([saved]).
 */
@Stable
class DocumentBookmarks internal constructor(
    uri: String?,
    private val history: DocumentHistory,
    private val writes: CoroutineScope,
    private val io: CoroutineDispatcher,
    pages: PageIds,
) {
    private var uri: String? = uri
    private var reading: Job? = null

    private val known = KnownBookmarks(pages)

    internal var state: BookmarksState by mutableStateOf(if (uri == null) BookmarksState.NotKept else BookmarksState.Reading)
        private set

    /** The bookmark last removed in the bookmarks panel, which it offers to bring back until it closes. */
    internal var removed: Bookmark? by mutableStateOf(null)

    /** Completed once the bookmarks are first known. */
    private val read = CompletableDeferred<Unit>()

    private val changes = Mutex()

    init {
        if (uri == null) read.complete(Unit) else follow(uri)
    }

    private fun follow(uri: String) {
        reading = writes.launch {
            history.bookmarks(uri).flowOn(io).collect { stored ->
                when (stored) {
                    StoredBookmarks.NotKept -> {
                        known.forget()
                        state = BookmarksState.NotKept
                    }
                    StoredBookmarks.Incognito -> {
                        known.forget()
                        state = BookmarksState.Incognito
                    }
                    StoredBookmarks.Unreadable -> state = BookmarksState.Unreadable
                    is StoredBookmarks.Kept -> {
                        known.read(stored.bookmarks)
                        state = BookmarksState.Kept(known.shown())
                    }
                }
                read.complete(Unit)
            }
        }
    }

    /** The pages are the ones [now], where [moved] says each went. */
    internal fun pagesMoved(moved: MovedPages, now: PageIds) {
        known.pages = now
        removed = removed?.let { bookmark -> moved.of(bookmark.page)?.let { bookmark.copy(page = it) } }
        if (state is BookmarksState.Kept) state = BookmarksState.Kept(known.shown())
    }

    /** The document was saved into [target] with the pages [now]: if they moved there, the history has them by the new numbers. */
    internal suspend fun saved(target: String, now: PageIds) {
        if (target == uri && !now.hasSameFileAs(known.filed)) file(target, now)
    }

    /** [copy], saved with the pages [now] and known to the history, is the document now: its bookmarks go with it. */
    internal suspend fun became(copy: String, now: PageIds) {
        if (copy != uri) file(copy, now)
    }

    private suspend fun file(target: String, now: PageIds) = changes.withLock {
        read.await()
        // What the history says from now on is by other numbers.
        reading?.cancelAndJoin()
        val kept = known.inFileOf(now)
        val isKept = state is BookmarksState.Kept && writes.async(io) { history.setBookmarks(target, kept) }.await() == BookmarkChange.Done
        // One the history could not change still has the numbers it had.
        if (isKept || target != uri) known.filed = now
        uri = target
        follow(target)
    }

    /** By page; none while they are not known. */
    internal val all: List<Bookmark> get() = (state as? BookmarksState.Kept)?.bookmarks.orEmpty()

    /** Bookmarks [page], or removes its bookmark, as the bookmarks are once read and once earlier changes are made. */
    internal suspend fun toggle(page: Int): Toggled {
        val asked = known.pages
        return changes.withLock {
            read.await()
            val now = known.pages.follow(page, asked) ?: return@withLock Toggled(null, BookmarkChange.Unchanged)
            val existing = on(now)
            if (existing == null) {
                // A new bookmark on the page of one removed in the panel takes its place there.
                if (removed?.page == now) removed = null
                Toggled(null, adding(Bookmark(now)))
            } else {
                Toggled(existing, removing(existing))
            }
        }
    }

    internal suspend fun rename(page: Int, name: String?): BookmarkChange = making(page) { now ->
        change(now, { it?.copy(name = Bookmark.nameOf(name)) }) { uri, filePage -> renameBookmark(uri, filePage, name) }
    }

    internal suspend fun remove(bookmark: Bookmark): BookmarkChange = making(bookmark.page) { removing(bookmark.copy(page = it)) }

    /** Brings back a [bookmark] removed before, with its name and when it was made. */
    internal suspend fun restore(bookmark: Bookmark): BookmarkChange =
        making(bookmark.page) { adding(bookmark.copy(page = it)) }

    /** Stops following the database; changes on their way are still made. */
    internal fun close() {
        reading?.cancel()
    }

    /** Runs [change] for the page now at [page], once earlier changes are made, wherever it is by then. */
    private suspend fun making(page: Int, change: suspend (page: Int) -> BookmarkChange): BookmarkChange {
        val asked = known.pages
        return changes.withLock { known.pages.follow(page, asked)?.let { change(it) } ?: BookmarkChange.Unchanged }
    }

    private suspend fun adding(bookmark: Bookmark): BookmarkChange =
        change(bookmark.page, { it ?: bookmark }) { uri, page -> addBookmark(uri, bookmark.copy(page = page)) }

    private suspend fun removing(bookmark: Bookmark): BookmarkChange =
        change(bookmark.page, { null }) { uri, page -> removeBookmark(uri, page) }

    /**
     * Makes a change to the bookmark on [page] through the history, by the page's number in the file, and once it is made,
     * shows it with [edit] (the database confirms it later).
     */
    private suspend fun change(
        page: Int,
        edit: (Bookmark?) -> Bookmark?,
        block: suspend DocumentHistory.(uri: String, filePage: Int) -> BookmarkChange,
    ): BookmarkChange {
        val uri = uri ?: return BookmarkChange.NotKept
        val filePage = known.filePageOf(page)
        val made = when {
            filePage != null -> writes.async(io) { history.block(uri, filePage) }.await()
            state is BookmarksState.Kept -> BookmarkChange.Done
            state is BookmarksState.Incognito -> BookmarkChange.Incognito
            state is BookmarksState.Unreadable -> BookmarkChange.NotSaved
            else -> BookmarkChange.NotKept
        }
        if (made == BookmarkChange.Done && state is BookmarksState.Kept) {
            known.change(page, edit)
            state = BookmarksState.Kept(known.shown())
        }
        return made
    }
}

/** The bookmark on [page], if it has one. */
internal fun DocumentBookmarks.on(page: Int): Bookmark? = all.binarySearchBy(page) { it.page }.let { if (it >= 0) all[it] else null }

/** The bookmarks known of a document whose [pages] edits move. */
private class KnownBookmarks(var pages: PageIds) {
    /** The pages as the history has them by number: those of the reader's file. */
    var filed = pages

    /** Every bookmark, by the id of its page, those of pages that are gone included: undoing brings them back. */
    private var byId: Map<Int, Bookmark> = emptyMap()

    /** The history has these [bookmarks], by the pages of the file; those of pages the file does not have stay. */
    fun read(bookmarks: List<Bookmark>) {
        val fromFile = bookmarks.mapNotNull { bookmark -> filed.idInFile(bookmark.page)?.let { it to bookmark } }
        byId = byId.filterKeys { filed.filePageOf(it) == null } + fromFile
    }

    fun forget() {
        byId = emptyMap()
    }

    /** The bookmarks of the pages there are now, by where they are. */
    fun shown(): List<Bookmark> = numbered(pages::pageOf)

    /** The bookmarks of the pages in the file of [now], by where they are there. */
    fun inFileOf(now: PageIds): List<Bookmark> = numbered(now::filePageOf)

    private fun numbered(numberOf: (id: Int) -> Int?): List<Bookmark> =
        byId.mapNotNull { (id, bookmark) -> numberOf(id)?.let { bookmark.copy(page = it) } }.sortedBy { it.page }

    /** The number [page] has in the file; null if the file does not have it. */
    fun filePageOf(page: Int): Int? = filed.filePageOf(pages.idOf(page))

    /** Has the bookmark on [page] be what [edit] makes of it, null for none. */
    fun change(page: Int, edit: (Bookmark?) -> Bookmark?) {
        val id = pages.idOf(page)
        val changed = edit(byId[id])
        byId = if (changed == null) byId - id else byId + (id to changed)
    }
}
