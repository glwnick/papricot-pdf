// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Bookmarks belong to their document's entry on the recent documents (ADR 0026), in the real database. */
@RunWith(AndroidJUnit4::class)
class BookmarksTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = Room.inMemoryDatabaseBuilder(context, PapricotDatabase::class.java).build()
    private val directory = File(context.cacheDir, "bookmarks-test").also { it.deleteRecursively() }
    private val mode = MutableStateFlow(HistoryMode.Recording)
    private var now = 1_000L
    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> uncaught += e })
    private val recents = RecentDocuments(
        database,
        NoPermissions,
        HistoryFiles.inFolder(directory),
        mode,
        scope,
        clock = { now },
    )

    @After
    fun close() {
        scope.cancel()
        database.close()
        directory.deleteRecursively()
    }

    /** The bookmarks of [uri], or null if the history does not keep it. */
    private suspend fun bookmarks(uri: String = A): List<Bookmark>? = when (val stored = recents.bookmarks(uri).first()) {
        StoredBookmarks.NotKept -> null
        StoredBookmarks.Incognito -> error("Incognito")
        StoredBookmarks.Unreadable -> error("Unreadable")
        is StoredBookmarks.Kept -> stored.bookmarks
    }

    /** The bookmarks of a document the history keeps. */
    private suspend fun kept(uri: String = A) = checkNotNull(bookmarks(uri))

    @Test
    fun bookmarksAreListedByPageWithTheirNamesAndWhenTheyWereMade() = runTest {
        recents.record(A, "a.pdf")
        assertThat(bookmarks()).isEmpty()
        assertThat(recents.addBookmark(A, Bookmark(page = 9))).isEqualTo(BookmarkChange.Done)
        now++
        recents.addBookmark(A, Bookmark(page = 2, name = "Results"))
        assertThat(bookmarks()).containsExactly(Bookmark(2, "Results", now), Bookmark(9, null, now - 1)).inOrder()
        // Another document's are its own.
        recents.record(B, "b.pdf")
        recents.addBookmark(B, Bookmark(page = 2))
        assertThat(bookmarks()).hasSize(2)
        assertThat(bookmarks(B)).containsExactly(Bookmark(2, null, now))
    }

    @Test
    fun aSaveThatMovedPagesSetsThemAnew() = runTest {
        recents.record(A, "a.pdf")
        recents.record(B, "b.pdf")
        recents.addBookmark(A, Bookmark(page = 1, name = "Map"))
        recents.addBookmark(A, Bookmark(page = 2))
        recents.addBookmark(B, Bookmark(page = 2))
        val made = now
        now++
        // The two change places, which would clash one at a time.
        val moved = listOf(Bookmark(1, null, made), Bookmark(2, "Map", made))
        assertThat(recents.setBookmarks(A, moved)).isEqualTo(BookmarkChange.Done)
        assertThat(bookmarks()).isEqualTo(moved)
        assertThat(bookmarks(B)).hasSize(1)
        assertThat(recents.setBookmarks("content://unknown", moved)).isEqualTo(BookmarkChange.NotKept)
    }

    @Test
    fun aPageHasOneBookmarkAndKeepsTheOneItHas() = runTest {
        recents.record(A, "a.pdf")
        recents.addBookmark(A, Bookmark(page = 4, name = "First"))
        now++
        assertThat(recents.addBookmark(A, Bookmark(page = 4, name = "Second"))).isEqualTo(BookmarkChange.Unchanged)
        assertThat(bookmarks()).containsExactly(Bookmark(4, "First", now - 1))
    }

    @Test
    fun aChangeToABookmarkThatIsGoneChangesNothing() = runTest {
        recents.record(A, "a.pdf")
        // As when another window removed it meanwhile.
        assertThat(recents.renameBookmark(A, 1, "Name")).isEqualTo(BookmarkChange.Unchanged)
        assertThat(recents.removeBookmark(A, 1)).isEqualTo(BookmarkChange.Unchanged)
        assertThat(bookmarks()).isEmpty()
    }

    @Test
    fun aNameIsCutBetweenCharacters() = runTest {
        recents.record(A, "a.pdf")
        recents.addBookmark(A, Bookmark(page = 1))
        // A character outside the Basic Multilingual Plane takes two UTF-16 units; the limit falls between them.
        val emoji = "\uD83D\uDCD6"
        recents.renameBookmark(A, 1, "x".repeat(Bookmark.MAX_NAME_LENGTH - 1) + emoji)
        assertThat(kept().single().name).isEqualTo("x".repeat(Bookmark.MAX_NAME_LENGTH - 1))
        recents.renameBookmark(A, 1, "x".repeat(Bookmark.MAX_NAME_LENGTH - 2) + emoji)
        assertThat(kept().single().name).isEqualTo("x".repeat(Bookmark.MAX_NAME_LENGTH - 2) + emoji)
    }

    @Test
    fun renamingAndRemovingChangeOnlyThatBookmark() = runTest {
        recents.record(A, "a.pdf")
        recents.addBookmark(A, Bookmark(page = 1))
        recents.addBookmark(A, Bookmark(page = 3))
        assertThat(recents.renameBookmark(A, 1, "  Introduction \n")).isEqualTo(BookmarkChange.Done)
        assertThat(kept().map { it.name }).containsExactly("Introduction", null).inOrder()
        recents.renameBookmark(A, 1, "   ")
        assertThat(kept().map { it.name }).containsExactly(null, null)
        recents.renameBookmark(A, 1, "x".repeat(Bookmark.MAX_NAME_LENGTH + 50))
        assertThat(kept().first().name).hasLength(Bookmark.MAX_NAME_LENGTH)

        assertThat(recents.removeBookmark(A, 1)).isEqualTo(BookmarkChange.Done)
        assertThat(kept().map { it.page }).containsExactly(3)
    }

    @Test
    fun aRemovedBookmarkComesBackAsItWas() = runTest {
        recents.record(A, "a.pdf")
        recents.addBookmark(A, Bookmark(page = 6, name = "Map"))
        val removed = kept().single()
        recents.removeBookmark(A, 6)
        now += 1_000
        recents.addBookmark(A, removed)
        assertThat(bookmarks()).containsExactly(removed)
    }

    @Test
    fun aDocumentTheHistoryDoesNotKeepHasNoBookmarks() = runTest {
        assertThat(bookmarks()).isNull()
        assertThat(recents.addBookmark(A, Bookmark(page = 1))).isEqualTo(BookmarkChange.NotKept)
        assertThat(recents.renameBookmark(A, 1, "Name")).isEqualTo(BookmarkChange.NotKept)
        assertThat(recents.removeBookmark(A, 1)).isEqualTo(BookmarkChange.NotKept)

        mode.value = HistoryMode.Off
        recents.record(A, "a.pdf")
        assertThat(recents.addBookmark(A, Bookmark(page = 1))).isEqualTo(BookmarkChange.NotKept)
        assertThat(bookmarks()).isNull()
    }

    @Test
    fun bookmarksGoWithTheirDocument() = runTest {
        recents.record(A, "a.pdf")
        recents.addBookmark(A, Bookmark(page = 1))
        recents.remove(A)
        assertThat(bookmarks()).isNull()
        // Recorded again, it starts over.
        recents.record(A, "a.pdf")
        assertThat(bookmarks()).isEmpty()

        recents.addBookmark(A, Bookmark(page = 1))
        recents.record(B, "b.pdf")
        recents.addBookmark(B, Bookmark(page = 1))
        recents.clear()
        assertThat(bookmarks()).isNull()
        assertThat(bookmarks(B)).isNull()
        assertThat(
            database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM bookmarks").use {
                it.moveToFirst()
                it.getInt(0)
            }
        )
            .isEqualTo(0)
    }

    @Test
    fun aBookmarkedDocumentStaysOnTheList() = runTest {
        recents.record(A, "a.pdf")
        recents.addBookmark(A, Bookmark(page = 1))
        repeat(RecentDocuments.MAX_RECENTS) { index ->
            now++
            recents.record("content://$index", "$index.pdf")
        }
        val uris = recents.all.first().map { it.uri }
        assertThat(uris).contains(A)
        assertThat(uris).doesNotContain("content://0")
        assertThat(bookmarks()).hasSize(1)
    }

    @Test
    fun theListFollowsChanges() = runTest {
        recents.record(A, "a.pdf")
        val seen = recents.bookmarks(A)
        assertThat(seen.first()).isEqualTo(StoredBookmarks.Kept(emptyList()))
        recents.addBookmark(A, Bookmark(page = 2))
        assertThat(seen.first()).isEqualTo(StoredBookmarks.Kept(listOf(Bookmark(2, null, now))))
    }

    @Test
    fun aDatabaseThatCannotBeReadIsReportedAsSuch() = runTest {
        recents.record(A, "a.pdf")
        database.openHelper.writableDatabase.execSQL("DROP TABLE bookmarks")
        // Not "history off": the history keeps the document, its bookmarks cannot be read.
        assertThat(recents.bookmarks(A).first()).isEqualTo(StoredBookmarks.Unreadable)
        assertThat(uncaught).isEmpty()
    }

    @Test
    fun favoritesAndBookmarkedDocumentsStayOnlyWithinTheLimit() = runTest {
        recents.record(A, "a.pdf")
        recents.addBookmark(A, Bookmark(page = 1))
        repeat(RecentDocuments.MAX_KEPT) { index ->
            now++
            val uri = "content://$index"
            recents.record(uri, "$index.pdf")
            if (index % 2 == 0) recents.addBookmark(uri, Bookmark(page = 1)) else recents.setFavorite(uri, true)
        }
        // Each document opened past the 200 stays on the list, to be bookmarked or made a favorite.
        val uris = recents.all.first().map { it.uri }
        assertThat(uris).hasSize(RecentDocuments.MAX_KEPT)
        // The least recently opened went, bookmarks and all.
        assertThat(uris).doesNotContain(A)
        assertThat(bookmarks()).isNull()
        assertThat(uris).contains("content://0")
    }

    @Test
    fun aFullStorageIsReportedAndNeverStopsTheApp() = runTest {
        recents.record(A, "a.pdf")
        val writable = database.openHelper.writableDatabase
        val pages = writable.query("PRAGMA page_count").use { it.moveToFirst().let { _ -> it.getLong(0) } }
        writable.query("PRAGMA max_page_count = $pages").use { it.moveToFirst() }

        // The free room left in the database's last pages takes a few bookmarks; then one cannot be written.
        val changes = (1..FILLING_BOOKMARKS).map {
            recents.addBookmark(
                A,
                Bookmark(page = it, name = "n".repeat(Bookmark.MAX_NAME_LENGTH))
            )
        }
        assertThat(changes).contains(BookmarkChange.NotSaved)
        assertThat(changes.dropWhile { it == BookmarkChange.Done }.toSet()).containsExactly(BookmarkChange.NotSaved)
        assertThat(uncaught).isEmpty()
    }

    private object NoPermissions : UriPermissions {
        override fun take(uri: String): Boolean = true

        override fun release(uri: String) = Unit

        override fun held(): Set<String> = emptySet()
    }

    private companion object {
        const val A = "content://a"
        const val B = "content://b"

        /** Far more than fits the free space of the database's last pages. */
        const val FILLING_BOOKMARKS = 500
    }
}
