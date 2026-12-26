// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageOrder
import eu.gn33.papricot.core.storage.Bookmark
import eu.gn33.papricot.core.storage.BookmarkChange
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentPlace
import eu.gn33.papricot.core.storage.StoredBookmarks
import eu.gn33.papricot.feature.viewer.canvas.PageIds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DocumentBookmarksTest {
    private val history = KeptHistory()
    private val opened = PageIds.opened(6)

    /** Like the viewer's: changes run in a scope that outlives the screen, here the test's background. */
    private fun TestScope.bookmarks(uri: String? = URI): DocumentBookmarks =
        DocumentBookmarks(uri, history, backgroundScope, StandardTestDispatcher(testScheduler), opened)

    @Test
    fun theyAreReadThenFollowTheHistory() = runTest {
        history.kept.value = mapOf(URI to listOf(Bookmark(4, "Map")))
        val bookmarks = bookmarks()
        assertThat(bookmarks.state).isEqualTo(BookmarksState.Reading)
        runCurrent()
        assertThat(bookmarks.state).isEqualTo(BookmarksState.Kept(listOf(Bookmark(4, "Map"))))
        assertThat(bookmarks.on(4)?.name).isEqualTo("Map")
        assertThat(bookmarks.on(3)).isNull()

        assertThat(bookmarks.toggle(2)).isEqualTo(Toggled(removed = null, BookmarkChange.Done))
        runCurrent()
        assertThat(bookmarks.all.map { it.page }).containsExactly(2, 4).inOrder()

        // The reader turns history off elsewhere (another window), and the list goes with it.
        history.kept.value = emptyMap()
        runCurrent()
        assertThat(bookmarks.state).isEqualTo(BookmarksState.NotKept)
        assertThat(bookmarks.all).isEmpty()
        bookmarks.close()
    }

    @Test
    fun aDocumentWithoutAddressHasNone() = runTest {
        val bookmarks = bookmarks(uri = null)
        assertThat(bookmarks.state).isEqualTo(BookmarksState.NotKept)
        assertThat(bookmarks.toggle(1)).isEqualTo(Toggled(removed = null, BookmarkChange.NotKept))
        assertThat(history.changes).isEqualTo(0)
    }

    @Test
    fun aRemovedBookmarkComesBackWithItsNameAndTime() = runTest {
        history.kept.value = mapOf(URI to listOf(Bookmark(4, "Map", createdAt = 77)))
        val bookmarks = bookmarks()
        runCurrent()
        val removed = checkNotNull(bookmarks.on(4))
        assertThat(bookmarks.remove(removed)).isEqualTo(BookmarkChange.Done)
        runCurrent()
        assertThat(bookmarks.on(4)).isNull()
        assertThat(bookmarks.restore(removed)).isEqualTo(BookmarkChange.Done)
        runCurrent()
        assertThat(bookmarks.on(4)).isEqualTo(Bookmark(4, "Map", createdAt = 77))
        bookmarks.close()
    }

    @Test
    fun aChangeIsMadeEvenIfTheScreenThatAskedIsGone() = runTest {
        history.kept.value = mapOf(URI to emptyList())
        history.hold = CompletableDeferred()
        val bookmarks = bookmarks()
        runCurrent()
        val screen = launch { val _ = bookmarks.toggle(5) }
        runCurrent()
        // The reader leaves the viewer while the database is busy.
        screen.cancel()
        history.hold?.complete(Unit)
        runCurrent()
        assertThat(history.kept.value[URI]?.map { it.page }).containsExactly(5)
        bookmarks.close()
    }

    @Test
    fun aToggleWaitsUntilTheBookmarksAreRead() = runTest {
        history.kept.value = mapOf(URI to listOf(Bookmark(4, "Map")))
        history.read = CompletableDeferred()
        val bookmarks = bookmarks()
        // The reader taps the button as the document opens.
        val toggled = async { bookmarks.toggle(4) }
        runCurrent()
        assertThat(toggled.isCompleted).isFalse()
        history.read?.complete(Unit)
        runCurrent()
        assertThat(toggled.await()).isEqualTo(Toggled(Bookmark(4, "Map"), BookmarkChange.Done))
        assertThat(history.kept.value[URI]).isEmpty()
        bookmarks.close()
    }

    @Test
    fun aSecondToggleUndoesTheFirstBeforeTheDatabaseReportsIt() = runTest {
        history.kept.value = mapOf(URI to emptyList())
        val bookmarks = bookmarks()
        runCurrent()
        history.quiet = true
        // Two quick taps: the second comes before the database reports the first.
        val first = async { bookmarks.toggle(5) }
        val second = async { bookmarks.toggle(5) }
        runCurrent()
        assertThat(first.await()).isEqualTo(Toggled(removed = null, BookmarkChange.Done))
        assertThat(second.await().removed?.page).isEqualTo(5)
        assertThat(history.kept.value[URI]).isEmpty()
        bookmarks.close()
    }

    @Test
    fun aDatabaseThatCannotBeReadIsNotTakenForHistoryOff() = runTest {
        history.unreadable = true
        val bookmarks = bookmarks()
        runCurrent()
        assertThat(bookmarks.state).isEqualTo(BookmarksState.Unreadable)
        bookmarks.close()
    }

    @Test
    fun closedTheyNoLongerFollowTheHistory() = runTest {
        history.kept.value = mapOf(URI to emptyList())
        val bookmarks = bookmarks()
        runCurrent()
        bookmarks.close()
        history.kept.value = mapOf(URI to listOf(Bookmark(1)))
        runCurrent()
        assertThat(bookmarks.all).isEmpty()
        assertThat(history.followers).isEqualTo(0)
    }

    @Test
    fun theyGoWithTheirPagesAndComeBackWithThem() = runTest {
        history.kept.value = mapOf(URI to listOf(Bookmark(1, "Map"), Bookmark(4, "Index")))
        val bookmarks = bookmarks()
        runCurrent()
        val fewer = opened.to(4, 0, 2, 3)
        bookmarks.follow(opened, fewer)
        assertThat(bookmarks.all).containsExactly(Bookmark(0, "Index"))
        // The file has its pages as they were, so the history does too.
        assertThat(history.kept.value[URI]).containsExactly(Bookmark(1, "Map"), Bookmark(4, "Index"))
        assertThat(bookmarks.rename(0, "Words")).isEqualTo(BookmarkChange.Done)
        runCurrent()
        assertThat(history.kept.value[URI]).containsExactly(Bookmark(1, "Map"), Bookmark(4, "Words"))

        bookmarks.follow(fewer, opened)
        assertThat(bookmarks.all).containsExactly(Bookmark(1, "Map"), Bookmark(4, "Words")).inOrder()
        bookmarks.close()
    }

    @Test
    fun aSaveBringsThemToTheHistoryByTheNewNumbers() = runTest {
        history.kept.value = mapOf(URI to listOf(Bookmark(1, "Map"), Bookmark(4, "Index")))
        val bookmarks = bookmarks()
        runCurrent()
        val moved = opened.to(4, PageOrder.NEW, 0, 2, 3)
        bookmarks.follow(opened, moved)
        // One on a page the file does not have yet is only kept here.
        assertThat(bookmarks.toggle(1).change).isEqualTo(BookmarkChange.Done)
        runCurrent()
        assertThat(history.kept.value[URI]).hasSize(2)
        assertThat(bookmarks.all.map { it.page }).containsExactly(0, 1).inOrder()

        bookmarks.saved(URI, moved.saved())
        runCurrent()
        assertThat(history.kept.value[URI]?.map { it.page to it.name }).containsExactly(0 to "Index", 1 to null).inOrder()
        assertThat(bookmarks.all).isEqualTo(history.kept.value[URI])
        assertThat(bookmarks.toggle(3)).isEqualTo(Toggled(null, BookmarkChange.Done))
        runCurrent()
        assertThat(history.kept.value[URI]?.map { it.page }).containsExactly(0, 1, 3).inOrder()
        assertThat(history.followers).isEqualTo(1)
        bookmarks.close()
    }

    @Test
    fun aCopyTakesThemAlongAndLeavesTheOriginalsAsTheyWere() = runTest {
        history.kept.value = mapOf(URI to listOf(Bookmark(1, "Map")), COPY to emptyList())
        val bookmarks = bookmarks()
        runCurrent()
        val moved = opened.to(1, 0, 2, 3, 4)
        bookmarks.follow(opened, moved)
        // Another move after the copy was saved, which the copy does not have.
        val saved = moved.saved()
        val later = saved.to(2, 0, 1, 3, 4)
        bookmarks.follow(moved, later)
        bookmarks.became(COPY, later)
        runCurrent()
        assertThat(history.kept.value).containsExactly(URI, listOf(Bookmark(1, "Map")), COPY, listOf(Bookmark(0, "Map")))
        assertThat(bookmarks.all).containsExactly(Bookmark(1, "Map"))
        bookmarks.close()
    }

    @Test
    fun aToggleThatWaitedGoesToThePageItWasMeantFor() = runTest {
        history.kept.value = mapOf(URI to emptyList())
        history.read = CompletableDeferred()
        val bookmarks = bookmarks()
        val toggled = async { bookmarks.toggle(4) }
        runCurrent()
        bookmarks.follow(opened, opened.to(4, 0, 1, 2, 3))
        history.read?.complete(Unit)
        runCurrent()
        assertThat(toggled.await().change).isEqualTo(BookmarkChange.Done)
        assertThat(bookmarks.all.map { it.page }).containsExactly(0)
        assertThat(history.kept.value[URI]?.map { it.page }).containsExactly(4)
        bookmarks.close()
    }

    private fun PageIds.to(vararg origins: Int) = moved(PageOrder.of(origins, pageCount))

    private fun DocumentBookmarks.follow(before: PageIds, now: PageIds) = pagesMoved(MovedPages(before, now), now)

    /** Keeps bookmarks of the documents in [kept], by page, like the real history; others have none. */
    private class KeptHistory : DocumentHistory {
        val kept = MutableStateFlow(emptyMap<String, List<Bookmark>>())
        var changes = 0
        var followers = 0

        /** Each change waits for it, if set: a slow database. */
        var hold: CompletableDeferred<Unit>? = null

        /** The bookmarks are read once it completes, if set. */
        var read: CompletableDeferred<Unit>? = null

        /** While set, changes are made but not reported, as by a database that reports them a moment later. */
        var quiet = false

        /** The database cannot be read. */
        var unreadable = false

        override val thumbnailSize: Int = 1

        override suspend fun record(uri: String, displayName: String): Boolean = true

        override suspend fun storeThumbnail(uri: String, jpeg: ByteArray?) = Unit

        override suspend fun place(uri: String): DocumentPlace? = null

        override fun keepPlace(uri: String, place: DocumentPlace) = Unit

        override fun bookmarks(uri: String): Flow<StoredBookmarks> = flow {
            followers++
            try {
                read?.await()
                if (unreadable) {
                    emit(StoredBookmarks.Unreadable)
                } else {
                    kept.filter { !quiet }.map { it[uri] }.collect { list ->
                        emit(if (list == null) StoredBookmarks.NotKept else StoredBookmarks.Kept(list))
                    }
                }
            } finally {
                followers--
            }
        }

        override suspend fun addBookmark(uri: String, bookmark: Bookmark) =
            change(uri) { list -> if (list.any { it.page == bookmark.page }) list else (list + bookmark).sortedBy { it.page } }

        override suspend fun renameBookmark(uri: String, page: Int, name: String?) =
            change(uri) { list -> list.map { if (it.page == page) it.copy(name = Bookmark.nameOf(name)) else it } }

        override suspend fun removeBookmark(uri: String, page: Int) = change(uri) { list -> list.filterNot { it.page == page } }

        override suspend fun setBookmarks(uri: String, bookmarks: List<Bookmark>): BookmarkChange {
            val _ = change(uri) { bookmarks }
            return if (kept.value[uri] == null) BookmarkChange.NotKept else BookmarkChange.Done
        }

        /** Like the real history: a change that changes nothing is [BookmarkChange.Unchanged]. */
        private suspend fun change(uri: String, edit: (List<Bookmark>) -> List<Bookmark>): BookmarkChange {
            changes++
            hold?.await()
            val list = kept.value[uri] ?: return BookmarkChange.NotKept
            val edited = edit(list)
            if (edited == list) return BookmarkChange.Unchanged
            kept.value += uri to edited
            return BookmarkChange.Done
        }
    }

    private companion object {
        const val URI = "content://a"
        const val COPY = "content://b"
    }
}
